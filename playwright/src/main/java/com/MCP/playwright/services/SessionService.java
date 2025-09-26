package com.MCP.playwright.services;

import com.MCP.playwright.dtos.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.microsoft.playwright.*;
import com.microsoft.playwright.options.LoadState;
import com.microsoft.playwright.options.WaitUntilState;
import org.springframework.stereotype.Service;

import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

@Service
public class SessionService {
    private final Playwright pw = Playwright.create();
    private final Browser browser = pw.chromium().launch(
            new BrowserType.LaunchOptions().setHeadless(true)
    );
    private final ObjectMapper json = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    private final Path recordingsDir = initRecordingsDir();
    private final ExecutorService replayExec = Executors.newCachedThreadPool();

    // ===== Session model =====
    static class Session {
        final BrowserContext ctx;
        final Page page;
        StepsEnvelope history = new StepsEnvelope("1.0", newMeta(null), new ArrayList<>());
        final List<SelectionResult> selections = new ArrayList<>();
        final ReplayState replay = new ReplayState();
        Session(BrowserContext ctx, Page page) { this.ctx = ctx; this.page = page; }
    }
    static class ReplayState {
        volatile boolean running = false;
        volatile int index = 0;
        volatile int total = 0;
        volatile String current = null;
        volatile String error = null;
        final AtomicBoolean cancel = new AtomicBoolean(false);
    }

    private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    private final Map<String, ReviewState> reviews = new ConcurrentHashMap<>();

    public record CreateResult(String sessionId, ScreenshotResponse firstShot) {}
    public record ReplayStatus(boolean running, int index, int total, String current, String error) {}

    // ===== Public API =====

    public CreateResult createAndOpen(CreateSessionRequest req) {
        int width  = req.width()  != null ? req.width()  : 1280;
        int height = req.height() != null ? req.height() : 800;
        double dpr = req.deviceScaleFactor() != null ? req.deviceScaleFactor() : 1.0;

        Browser.NewContextOptions ctxOps = new Browser.NewContextOptions()
                .setViewportSize(width, height)
                .setDeviceScaleFactor(dpr);

        BrowserContext ctx = browser.newContext(ctxOps);
        ctx.setDefaultTimeout(60_000);
        ctx.setDefaultNavigationTimeout(60_000);
        Page page = ctx.newPage();

        if (req.url() != null && !req.url().isBlank()) {
            page.navigate(req.url(), new Page.NavigateOptions().setWaitUntil(WaitUntilState.NETWORKIDLE));
        }

        Session s = new Session(ctx, page);
        s.history = new StepsEnvelope("1.0", newMeta(req.url()), s.history.steps());
        String id = UUID.randomUUID().toString();
        sessions.put(id, s);
        return new CreateResult(id, screenshot(id));
    }

    public ScreenshotResponse screenshot(String sessionId) {
        Session s = get(sessionId);
        byte[] png = s.page.screenshot(new Page.ScreenshotOptions().setFullPage(false));
        String b64 = Base64.getEncoder().encodeToString(png);

        int vpW = s.page.viewportSize().width;
        int vpH = s.page.viewportSize().height;

        Object raw = s.page.evaluate("() => Number.isFinite(window.devicePixelRatio) ? window.devicePixelRatio : 1");
        double dpr = (raw instanceof Number) ? ((Number) raw).doubleValue() : 1.0;

        return new ScreenshotResponse(b64, vpW, vpH, dpr);
    }

    public ScreenshotResponse executeStep(String sessionId, Step step) {
        Session s = get(sessionId);
        Step enriched = attachFingerprintIfMissing(sessionId, step);
        applyStep(s, enriched);
        s.history.steps().add(enriched);
        return screenshot(sessionId);
    }

    public ScreenshotResponse replay(String sessionId, StepsEnvelope steps) {
        // Re-create context for deterministic replay
        Session old = get(sessionId);
        try { old.ctx.close(); } catch (Throwable ignore) {}

        Viewport vp = steps.steps().isEmpty() ? new Viewport(1280, 800, 1.0) : steps.steps().get(0).viewport();
        BrowserContext ctx = browser.newContext(
                new Browser.NewContextOptions()
                        .setViewportSize(vp.width(), vp.height())
                        .setDeviceScaleFactor(vp.deviceScaleFactor())
        );
        Page page = ctx.newPage();
        Session s = new Session(ctx, page);
        sessions.put(sessionId, s);

        for (Step st : steps.steps()) applyStep(s, st);
        s.history = steps;
        return screenshot(sessionId);
    }

    public StepsEnvelope history(String sessionId) {
        return get(sessionId).history;
    }

    public List<String> listRecordings() {
        try {
            if (!Files.exists(recordingsDir)) return List.of();
            try (var stream = Files.list(recordingsDir)) {
                return stream.filter(p -> p.toString().endsWith(".json"))
                        .map(p -> p.getFileName().toString())
                        .sorted()
                        .toList();
            }
        } catch (Exception e) {
            throw new RuntimeException("Failed to list recordings", e);
        }
    }

    public String saveHistoryToFile(String sessionId) {
        Session s = get(sessionId);
        try {
            String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"));
            String base = (s.history.meta() != null && s.history.meta().title() != null && !s.history.meta().title().isBlank())
                    ? sanitize(s.history.meta().title()) : "recording";
            String name = base + "_" + stamp + ".json";
            Path out = recordingsDir.resolve(name);
            Files.createDirectories(out.getParent());
            json.writeValue(out.toFile(), s.history);
            return out.toAbsolutePath().toString();
        } catch (Exception e) {
            throw new RuntimeException("Failed saving history", e);
        }
    }

    public StepsEnvelope loadStepsFromFile(String nameOrPath) {
        try {
            Path in = nameOrPath.contains(FileSystems.getDefault().getSeparator())
                    ? Paths.get(nameOrPath) : recordingsDir.resolve(nameOrPath);
            return json.readValue(in.toFile(), StepsEnvelope.class);
        } catch (Exception e) {
            throw new RuntimeException("Failed loading steps file", e);
        }
    }

    /** Always returns PNG to avoid enum/version differences in Playwright. */
    public byte[] screenshotBytes(String sessionId, int ignoredQuality) {
        Session s = get(sessionId);
        return s.page.screenshot(new Page.ScreenshotOptions().setFullPage(false));
    }

    // ===== Review helpers (match your controller names) =====

    public ReviewState reviewStart(String sessionId) {
        Session s = get(sessionId);
        ReviewState st = new ReviewState();
        st.plan = s.history; // public field on your class
        st.index = 0;
        st.running = false;
        st.currentUrl = s.page.url();
        reviews.put(sessionId, st);
        return st;
    }

    public ReviewState reviewInsert(String sessionId, int at, Step newStep) {
        ReviewState rs = getReview(sessionId);
        Step enriched = attachFingerprintIfMissing(sessionId, newStep);
        rs.plan.steps().add(Math.max(0, Math.min(at, rs.plan.steps().size())), enriched);
        return rs;
    }

    public ReviewState reviewPatchStep(String sessionId, int index, Step patched) {
        ReviewState rs = getReview(sessionId);
        if (index < 0 || index >= rs.plan.steps().size()) throw new IndexOutOfBoundsException("index " + index);
        Step enriched = attachFingerprintIfMissing(sessionId, patched);
        rs.plan.steps().set(index, enriched);
        return rs;
    }

    public ReviewState reviewDelete(String sessionId, int index) {
        ReviewState rs = getReview(sessionId);
        if (index < 0 || index >= rs.plan.steps().size()) throw new IndexOutOfBoundsException("index " + index);
        rs.plan.steps().remove(index);
        return rs;
    }

    public ScreenshotResponse reviewApplyAt(String sessionId, int index) {
        ReviewState rs = getReview(sessionId);
        if (index < 0 || index >= rs.plan.steps().size()) throw new IndexOutOfBoundsException("index " + index);
        applyStep(get(sessionId), rs.plan.steps().get(index));
        return screenshot(sessionId);
    }

    public ScreenshotResponse reviewPeekShot(String sessionId) { return screenshot(sessionId); }

    // ===== Probing & selection =====

    @SuppressWarnings("unchecked")
    public ElementProbeResponse probeElementAt(String sessionId, int x, int y) {
        Session s = get(sessionId);
        Page page = s.page;

        Map<String, Object> data = (Map<String, Object>) page.evaluate("""
      ([x,y]) => {
        const el = document.elementFromPoint(x,y);
        if (!el) return null;

        const r = el.getBoundingClientRect();
        const styles = window.getComputedStyle(el);
        const placeholderStyle = el.placeholder ? window.getComputedStyle(el, '::placeholder') : null;

        const attrs = {};
        for (const a of el.attributes ?? []) attrs[a.name] = a.value;

        const roleAttr = el.getAttribute('role');
        const role = roleAttr || (el.role || undefined);

        const labelText = (() => {
          const aria = el.getAttribute('aria-label');
          if (aria) return aria;
          const id = el.getAttribute('id');
          if (id) {
            const l = document.querySelector(`label[for="${id}"]`);
            if (l) return l.innerText.trim();
          }
          const wl = el.closest('label');
          if (wl) return wl.innerText.trim();
          return undefined;
        })();

        const buildCss = (node) => {
          if (!node || node.nodeType !== 1) return '';
          if (node.id) return `#${CSS.escape(node.id)}`;
          const tag = node.tagName.toLowerCase();
          const cls = [...node.classList].map(c => '.' + CSS.escape(c)).join('');
          let base = tag + cls;
          const parent = node.parentElement;
          if (!parent) return base;
          const sameType = [...parent.children].filter(c => c.tagName === node.tagName);
          if (sameType.length > 1) {
            const idx = sameType.indexOf(node) + 1;
            base += `:nth-of-type(${idx})`;
          }
          return base;
        };

        return {
          tag: el.tagName.toLowerCase(),
          type: el.type || undefined,
          role,
          selector: buildCss(el),
          placeholder: el.placeholder || undefined,
          labelText,
          value: (el.tagName.toLowerCase() === 'input' || el.tagName.toLowerCase() === 'textarea') ? (el.value ?? undefined) : undefined,
          href: (el.tagName.toLowerCase() === 'a') ? (el.getAttribute('href') || undefined) : undefined,
          contentEditable: el.isContentEditable === true,
          rect: { x: r.left, y: r.top, width: r.width, height: r.height },

          // Your ElementMetrics record: offsetWidth/offsetHeight/clientWidth/clientHeight/scrollWidth/scrollHeight
          metrics: {
            offsetWidth: el.offsetWidth, offsetHeight: el.offsetHeight,
            clientWidth: el.clientWidth, clientHeight: el.clientHeight,
            scrollWidth: el.scrollWidth, scrollHeight: el.scrollHeight
          },

          styles: Object.fromEntries([...styles].map(k => [k, styles.getPropertyValue(k)])),
          placeholderStyle: placeholderStyle ? Object.fromEntries([...placeholderStyle].map(k => [k, placeholderStyle.getPropertyValue(k)])) : undefined,
          attrs,
          isTextControl: ['input','textarea'].includes(el.tagName.toLowerCase())
        };
      }
    """, Arrays.asList(x, y));

        if (data == null) return null;

        // Robust to exact record signature (constructor arity)
        return json.convertValue(data, ElementProbeResponse.class);
    }

    // ===== Internals =====

    private Session get(String id) {
        Session s = sessions.get(id);
        if (s == null) throw new RuntimeException("Unknown session: " + id);
        return s;
    }

    private static RecordingMeta newMeta(String url) {
        long now = System.currentTimeMillis();
        String title = (url == null || url.isBlank()) ? "Untitled" : url;
        return new RecordingMeta(UUID.randomUUID().toString(), title, null, now, now);
    }

    private Path initRecordingsDir() {
        try {
            Path jarDir = Paths.get(SessionService.class.getProtectionDomain().getCodeSource().getLocation().toURI()).getParent();
            Path dir = jarDir.resolve("recordings");
            Files.createDirectories(dir);
            return dir;
        } catch (Exception ignore) {
            try {
                Path dir = Paths.get("recordings");
                Files.createDirectories(dir);
                return dir;
            } catch (Exception e2) {
                throw new RuntimeException("Cannot create recordings dir", e2);
            }
        }
    }

    private String sanitize(String s) {
        return s.replaceAll("[^a-zA-Z0-9._-]", "_");
    }

    private ReviewState getReview(String sessionId) {
        ReviewState rs = reviews.get(sessionId);
        if (rs == null) throw new IllegalStateException("No active review for " + sessionId);
        return rs;
    }

    // ----- Fingerprint support (selector-first replay, coords fallback) -----

    private Step attachFingerprintIfMissing(String sessionId, Step step) {
        if (step == null || step.fingerprint() != null || step.coords() == null) return step;
        try {
            ElementProbeResponse probe = probeElementAt(sessionId, step.coords().x(), step.coords().y());
            ElementFingerprint fp = ElementFingerprintMapper.fromProbe(probe);
            return new Step(
                    step.type(), step.url(), step.coords(), step.text(), step.pressEnter(), step.deltaY(),
                    step.waitUntil(), step.waitAfterMs(), step.viewport(), step.timestamp(), step.label(), fp
            );
        } catch (Exception e) {
            return step; // still fine as coords-only
        }
    }

    private Locator locatorFromStep(Page page, Step step) {
        if (step == null || step.fingerprint() == null) return null;
        return ElementLocatorResolver.resolve(page, step.fingerprint());
    }

    private void applyStep(Session s, Step step) {
        Page page = s.page;
        try {
            switch (step.type()) {
                case NAVIGATE -> {
                    page.navigate(step.url(), new Page.NavigateOptions().setWaitUntil(WaitUntilState.LOAD).setTimeout(60_000));
                    try { page.waitForLoadState(LoadState.NETWORKIDLE, new Page.WaitForLoadStateOptions().setTimeout(4_000)); } catch (PlaywrightException ignored) {}
                }
                case CLICK -> {
                    String before = page.url();
                    boolean clicked = false;
                    Locator loc = locatorFromStep(page, step);
                    if (loc != null) {
                        try { loc.click(new Locator.ClickOptions().setTimeout(10_000)); clicked = true; } catch (PlaywrightException ignored) {}
                    }
                    if (!clicked && step.coords() != null) {
                        page.mouse().move(step.coords().x(), step.coords().y());
                        page.mouse().click(step.coords().x(), step.coords().y());
                    }
                    try { page.waitForURL(u -> !u.equals(before), new Page.WaitForURLOptions().setTimeout(6_000)); } catch (PlaywrightException ignored) {}
                    try { page.waitForLoadState(LoadState.LOAD, new Page.WaitForLoadStateOptions().setTimeout(3_000)); } catch (PlaywrightException ignored) {}
                }
                case TYPE -> {
                    Locator loc = locatorFromStep(page, step);
                    if (loc != null) {
                        loc.click(new Locator.ClickOptions().setTimeout(10_000));
                        if (step.text() != null) loc.type(step.text());
                    } else if (step.coords() != null) {
                        page.mouse().click(step.coords().x(), step.coords().y());
                        if (step.text() != null) page.keyboard().type(step.text());
                    }
                    if (Boolean.TRUE.equals(step.pressEnter())) page.keyboard().press("Enter");
                }
                case SCROLL -> {
                    int dy = step.deltaY() != null ? step.deltaY() : 300;
                    page.mouse().wheel(0, dy);
                }
                case WAIT -> {
                    int ms = step.waitAfterMs() != null ? step.waitAfterMs() : 300;
                    page.waitForTimeout(ms);
                }
                case SELECT_TEXT -> {
                    SelectionResult sel = selectTextAt(page, step.coords(), step.text());
                    s.selections.add(sel);
                }
            }
            if (step.waitAfterMs() != null && step.waitAfterMs() > 0) page.waitForTimeout(step.waitAfterMs());
        } catch (Exception e) {
            throw new RuntimeException("Failed to apply step: " + step.type(), e);
        }
    }

    private SelectionResult selectTextAt(Page page, Coords coords, String label) {
        try {
            int x = coords.x(), y = coords.y();
            page.mouse().move(x, y);
            page.mouse().click(x, y, new Mouse.ClickOptions().setClickCount(3));
            String fullText = (String) page.evaluate("() => window.getSelection()?.toString() ?? ''");
            // Try to get the word under cursor (best effort)
            Map<String, Object> info = (Map<String, Object>) page.evaluate("""
        ([x,y]) => {
          const el = document.elementFromPoint(x,y);
          if (!el) return { word: null, tag: null, href: null, selector: null };
          const r  = el.getBoundingClientRect();
          const tag = el.tagName.toLowerCase();
          let word = null;
          if (el.innerText) {
            const text = el.innerText.trim();
            const parts = text.split(/\\s+/);
            word = parts.find(w => w && w.length > 0) || null;
          }
          const buildCss = (node) => {
            if (!node || node.nodeType !== 1) return '';
            if (node.id) return `#${CSS.escape(node.id)}`;
            const tag = node.tagName.toLowerCase();
            const cls = [...node.classList].map(c => '.' + CSS.escape(c)).join('');
            let base = tag + cls;
            const parent = node.parentElement;
            if (!parent) return base;
            const sameType = [...parent.children].filter(c => c.tagName === node.tagName);
            if (sameType.length > 1) {
              const idx = sameType.indexOf(node) + 1;
              base += `:nth-of-type(${idx})`;
            }
            return base;
          };
          const selector = buildCss(el);
          const href = (tag === 'a') ? (el.getAttribute('href') || null) : null;
          return { word, tag, href, selector };
        }
      """, Arrays.asList(x, y));

            String word = info != null ? (String) info.get("word") : null;
            String tag  = info != null ? (String) info.get("tag")  : null;
            String href = info != null ? (String) info.get("href") : null;
            String selector = info != null ? (String) info.get("selector") : null;

            return new SelectionResult(
                    label,
                    fullText,
                    word,
                    selector,
                    tag,
                    href,
                    System.currentTimeMillis()
            );
        } catch (Exception e) {
            throw new RuntimeException("Failed SELECT_TEXT", e);
        }
    }
}
