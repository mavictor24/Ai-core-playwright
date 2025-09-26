package com.MCP.playwright.services;

import com.MCP.playwright.dtos.*;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.microsoft.playwright.*;
import com.microsoft.playwright.options.AriaRole;
import com.microsoft.playwright.options.LoadState;
import com.microsoft.playwright.options.WaitUntilState;
import org.springframework.stereotype.Service;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.*;

@Service
public class HybridSessionService {

    private final Playwright playwright;
    private final Browser browser;
    private final ConcurrentHashMap<String, Session> sessions = new ConcurrentHashMap<>();
    private final ScheduledExecutorService janitor = Executors.newSingleThreadScheduledExecutor();
    private final ObjectMapper om = new ObjectMapper().findAndRegisterModules();

    public HybridSessionService() {
        this.playwright = Playwright.create();
        this.browser = playwright.chromium().launch(new BrowserType.LaunchOptions().setHeadless(true));

        // Auto-clean idle sessions
        janitor.scheduleAtFixedRate(() -> {
            long now = System.currentTimeMillis();
            sessions.forEach((id, s) -> {
                if ((now - s.lastUsed) > Duration.ofMinutes(10).toMillis()) {
                    try { s.ctx.close(); } catch (Exception ignore) {}
                    s.single.shutdownNow();
                    sessions.remove(id);
                }
            });
        }, 5, 5, TimeUnit.MINUTES);
    }

    // ---------- Public API ----------

    public StartResult createAndOpen(CreateSessionRequest req) {
        int width  = (req.width()  != null) ? req.width()  : 1280;
        int height = (req.height() != null) ? req.height() : 800;
        double dpr = (req.deviceScaleFactor() != null) ? req.deviceScaleFactor() : 1.0;

        Browser.NewContextOptions ctxOpts = new Browser.NewContextOptions()
                .setViewportSize(width, height)
                .setDeviceScaleFactor(dpr)
                .setJavaScriptEnabled(true)
                .setAcceptDownloads(false);

        BrowserContext ctx = browser.newContext(ctxOpts);
        Page page = ctx.newPage();
        Session s = new Session(ctx, page, width, height, dpr);
        String id = UUID.randomUUID().toString();
        sessions.put(id, s);

        if (req.url() != null && !req.url().isBlank()) {
            try {
                page.navigate(req.url(), new Page.NavigateOptions().setWaitUntil(WaitUntilState.DOMCONTENTLOADED));
            } catch (PlaywrightException ignored) {
                // may still be loading — client can request "fresh" screenshot
            }
        }
        ScreenshotResponse shot = screenshot(id, true); // immediate capture
        return new StartResult(id, shot);
    }

    // fresh=true -> do not wait; snapshot whatever is visible right now
    public ScreenshotResponse screenshot(String sessionId, boolean fresh) {
        Session s = get(sessionId);
        s.lastUsed = System.currentTimeMillis();
        Page page = s.page;
        if (!fresh) {
            try { page.waitForLoadState(LoadState.LOAD, new Page.WaitForLoadStateOptions().setTimeout(3_000)); } catch (Exception ignore) {}
        }
        byte[] png = page.screenshot(new Page.ScreenshotOptions().setFullPage(false));
        String b64 = Base64.getEncoder().encodeToString(png);
        return new ScreenshotResponse(b64, s.viewportWidth, s.viewportHeight, s.deviceScaleFactor);
    }

    // Compute element identity at CSS coords (x,y)
    public ElementProbeResponse probeElementAt(String sessionId, int x, int y) {
        Session s = get(sessionId);
        s.lastUsed = System.currentTimeMillis();
        Page page = s.page;

        // Single-arg evaluate; includes contentEditable
        String script =
                "({x,y})=>{"
                        + "const el=document.elementFromPoint(x,y);"
                        + "function t(e){return e?(e.innerText||e.textContent||'').trim().slice(0,200):null}"
                        + "function lab(e){"
                        + "  if(!e)return null;"
                        + "  const id=e.id;"
                        + "  const l=(id&&document.querySelector(`label[for=\"${id}\"]`))||e.closest('label');"
                        + "  if(l)return l.innerText.trim();"
                        + "  const a=e.getAttribute('aria-label'); if(a) return a.trim();"
                        + "  const ll=e.getAttribute('aria-labelledby');"
                        + "  if(ll){ const n=document.getElementById(ll); if(n) return t(n); }"
                        + "  return null;"
                        + "}"
                        + "function css(e){"
                        + "  if(!e||e===document.body) return 'body';"
                        + "  if(e.id) return `#${CSS.escape(e.id)}`;"
                        + "  const name=e.localName;"
                        + "  const testId=e.getAttribute('data-testid')||e.getAttribute('data-test-id');"
                        + "  if(testId) return `[data-testid=\"${testId}\"]`;"
                        + "  let sel=name;"
                        + "  if(e.classList.length && e.classList.length<=3){"
                        + "    sel+='.'+[...e.classList].map(c=>CSS.escape(c)).join('.')"
                        + "  }"
                        + "  const p=e.parentElement; if(!p) return sel;"
                        + "  const sib=[...p.children].filter(c=>c.localName===e.localName);"
                        + "  const idx=sib.indexOf(e)+1; sel+=`:nth-of-type(${idx})`;"
                        + "  return css(p)+' > '+sel;"
                        + "}"
                        + "if(!el) return null;"
                        + "const attrs={}; for(const a of el.attributes){attrs[a.name]=a.value}"
                        + "const placeholder=el.getAttribute('placeholder');"
                        + "const role=el.getAttribute('role');"
                        + "const selector=css(el);"
                        + "const value=(el.tagName==='INPUT'||el.tagName==='TEXTAREA')?(el.value??''):null;"
                        + "const href=(el.tagName==='A')?el.getAttribute('href'):null;"
                        + "const r=el.getBoundingClientRect();"
                        + "const metrics={offsetWidth:el.offsetWidth,offsetHeight:el.offsetHeight,clientWidth:el.clientWidth,clientHeight:el.clientHeight,scrollWidth:el.scrollWidth,scrollHeight:el.scrollHeight};"
                        + "const styles=getComputedStyle(el);"
                        + "const styleMap={};"
                        + "['display','visibility','opacity','cursor','pointer-events','color','background-color','font-size','font-weight','z-index']"
                        + " .forEach(k=>styleMap[k]=styles.getPropertyValue(k));"
                        + "return {"
                        + "  tag:el.localName,"
                        + "  type:el.type||null,"
                        + "  role, selector, placeholder,"
                        + "  labelText:lab(el),"
                        + "  value, href,"
                        + "  contentEditable: el.isContentEditable===true,"
                        + "  rect: { x: Math.round(r.x), y: Math.round(r.y), width: Math.round(r.width), height: Math.round(r.height) },"
                        + "  metrics, styles: styleMap,"
                        + "  placeholderStyle:{},"
                        + "  attrs,"
                        + "  isTextControl: ['input','textarea'].includes(el.localName)"
                        + "};"
                        + "}";

        Object raw = page.evaluate(script, java.util.Map.of("x", x, "y", y));

        if (raw == null) {
            return new ElementProbeResponse(
                    null, null, null, null, null, null, null, null,
                    false,
                    new ElementRect(0,0,0,0),
                    new ElementMetrics(0,0,0,0,0,0),
                    null, null, null,
                    false
            );
        }

        Map<String,Object> m = om.convertValue(raw, new TypeReference<>() {});
        boolean contentEditable = Boolean.TRUE.equals(m.get("contentEditable"));
        boolean isTextControl = Boolean.TRUE.equals(m.get("isTextControl"));

        @SuppressWarnings("unchecked")
        Map<String,String> styles = (Map<String,String>) m.get("styles");
        @SuppressWarnings("unchecked")
        Map<String,String> placeholderStyle = (Map<String,String>) m.get("placeholderStyle");
        @SuppressWarnings("unchecked")
        Map<String,String> attrs = (Map<String,String>) m.get("attrs");

        Map<?,?> rect = (Map<?,?>) m.get("rect");
        ElementRect er = new ElementRect(
                ((Number) rect.get("x")).doubleValue(),
                ((Number) rect.get("y")).doubleValue(),
                ((Number) rect.get("width")).doubleValue(),
                ((Number) rect.get("height")).doubleValue()
        );

        Map<?,?> metricsMap = (Map<?,?>) m.get("metrics");
        ElementMetrics metrics = new ElementMetrics(
                ((Number) metricsMap.get("offsetWidth")).intValue(),
                ((Number) metricsMap.get("offsetHeight")).intValue(),
                ((Number) metricsMap.get("clientWidth")).intValue(),
                ((Number) metricsMap.get("clientHeight")).intValue(),
                ((Number) metricsMap.get("scrollWidth")).intValue(),
                ((Number) metricsMap.get("scrollHeight")).intValue()
        );

        return new ElementProbeResponse(
                (String) m.get("tag"),
                (String) m.get("type"),
                (String) m.get("role"),
                (String) m.get("selector"),
                (String) m.get("placeholder"),
                (String) m.get("labelText"),
                (String) m.get("value"),
                (String) m.get("href"),
                contentEditable,
                er,
                metrics,
                styles,
                placeholderStyle,
                attrs,
                isTextControl
        );
    }

    public ScreenshotResponse executeStep(String sessionId, HybridStep step) {
        Session s = get(sessionId);
        try {
            return s.single.submit(() -> {
                applyStep(s, step);
                s.history.add(step);
                s.lastUsed = System.currentTimeMillis();
                return screenshot(sessionId, false);
            }).get(45, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public java.util.List<HybridStep> history(String sessionId) {
        return get(sessionId).history;
    }

    // ------ NEW: envelope & save/download support ------

    public HybridStepsEnvelope getEnvelope(String sessionId) {
        Session s = get(sessionId);
        return new HybridStepsEnvelope("hybrid-v1", java.util.List.copyOf(s.history));
    }

    public byte[] getEnvelopeBytes(String sessionId) {
        try {
            return om.writerWithDefaultPrettyPrinter().writeValueAsBytes(getEnvelope(sessionId));
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public String saveHistory(String sessionId, String name) {
        try {
            byte[] bytes = getEnvelopeBytes(sessionId);
            String safe = sanitizeFilename(name);
            if (!safe.endsWith(".json")) safe += ".json";
            Path out = Path.of(safe);
            Files.write(out, bytes);
            return out.toAbsolutePath().toString();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public void destroy(String sessionId) {
        Session s = sessions.remove(sessionId);
        if (s != null) {
            try { s.ctx.close(); } catch (Exception ignore) {}
            s.single.shutdownNow();
        }
    }

    // ---------- Replay ----------

    public ReplayReport replay(String sessionId, HybridStepsEnvelope env,
                               Integer from, Integer to, Integer delayMs, boolean stopOnError) {
        if (env == null || env.steps() == null) throw new IllegalArgumentException("Empty steps envelope");
        Session s = get(sessionId);
        int total = env.steps().size();
        int start = (from == null) ? 0 : Math.max(0, from);
        int end   = (to == null || to < 0) ? (total - 1) : Math.min(total - 1, to);
        int pause = (delayMs == null) ? 0 : Math.max(0, delayMs);

        try {
            return s.single.submit(() -> {
                int executed = 0;
                Integer failedAt = null;
                String errMsg = null;

                for (int i = start; i <= end; i++) {
                    HybridStep step = env.steps().get(i);
                    try {
                        applyStep(s, step);
                        executed++;
                        if (pause > 0) try { Thread.sleep(pause); } catch (InterruptedException ignored) {}
                    } catch (Exception ex) {
                        failedAt = i;
                        errMsg = ex.getMessage();
                        if (stopOnError) break;
                    }
                }
                ScreenshotResponse finalShot = screenshot(sessionId, false);
                return new ReplayReport(total, executed, start, end, failedAt, errMsg, finalShot);
            }).get(10, TimeUnit.MINUTES);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public ReplayReport replayFromFileUpload(String sessionId, InputStream jsonStream,
                                             Integer from, Integer to, Integer delayMs, boolean stopOnError) {
        try {
            HybridStepsEnvelope env = om.readValue(jsonStream, HybridStepsEnvelope.class);
            return replay(sessionId, env, from, to, delayMs, stopOnError);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public ReplayReport replayFromPath(String sessionId, String path,
                                       Integer from, Integer to, Integer delayMs, boolean stopOnError) {
        try (InputStream in = Files.newInputStream(Path.of(path))) {
            return replayFromFileUpload(sessionId, in, from, to, delayMs, stopOnError);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    // ---------- Internals ----------

    private Session get(String sessionId) {
        Session s = sessions.get(sessionId);
        if (s == null) throw new IllegalArgumentException("No session: " + sessionId);
        return s;
    }

    private void applyStep(Session s, HybridStep step) {
        Page page = s.page;
        switch (step.type()) {
            case NAVIGATE -> {
                if (step.url() == null) return;
                Page.NavigateOptions opts = new Page.NavigateOptions();
                if (Objects.equals(step.waitUntil(), "networkidle")) opts.setWaitUntil(WaitUntilState.NETWORKIDLE);
                else if (Objects.equals(step.waitUntil(), "domcontentloaded")) opts.setWaitUntil(WaitUntilState.DOMCONTENTLOADED);
                else if (Objects.equals(step.waitUntil(), "load")) opts.setWaitUntil(WaitUntilState.LOAD);
                page.navigate(step.url(), opts);
            }
            case CLICK -> clickWithFallback(page, step);
            case TYPE  -> typeWithFallback(page, step);
            case SCROLL -> {
                int dy = (step.deltaY() != null) ? step.deltaY() : 400;
                page.mouse().wheel(0, dy);
            }
            case WAIT -> {
                int ms = (step.waitAfterMs() != null) ? step.waitAfterMs() : 500;
                try { Thread.sleep(ms); } catch (InterruptedException ignored) {}
            }
            default -> {}
        }
        if (step.waitAfterMs() != null && step.waitAfterMs() > 0) {
            try { Thread.sleep(step.waitAfterMs()); } catch (InterruptedException ignored) {}
        }
    }

    private void clickWithFallback(Page page, HybridStep step) {
        String before = page.url();
        Locator loc = resolveLocator(page, step.selector());
        boolean ok = false;
        if (loc != null) {
            try { loc.click(new Locator.ClickOptions().setTimeout(10_000)); ok = true; } catch (Exception ignore) {}
        }
        if (!ok && step.coords() != null) {
            page.mouse().move(step.coords().x(), step.coords().y());
            page.mouse().click(step.coords().x(), step.coords().y());
        }
        try { page.waitForURL(u -> !u.equals(before), new Page.WaitForURLOptions().setTimeout(6_000)); } catch (Exception ignore) {}
        try { page.waitForLoadState(LoadState.LOAD, new Page.WaitForLoadStateOptions().setTimeout(3_000)); } catch (Exception ignore) {}
    }

    private void typeWithFallback(Page page, HybridStep step) {
        Locator loc = resolveLocator(page, step.selector());
        if (loc != null) {
            loc.click(new Locator.ClickOptions().setTimeout(10_000));
            if (step.text() != null) loc.type(step.text());
        } else if (step.coords() != null) {
            page.mouse().click(step.coords().x(), step.coords().y());
            if (step.text() != null) page.keyboard().type(step.text());
        }
        if (Boolean.TRUE.equals(step.pressEnter())) page.keyboard().press("Enter");
    }

    private Locator resolveLocator(Page page, Selector sel) {
        if (sel == null || sel.value() == null) return null;
        String strat = sel.strategy();
        String val = sel.value();
        try {
            Locator loc = switch (strat) {
                case "id"          -> page.locator("#" + cssEscapeIdent(val));
                case "testId"      -> page.getByTestId(val);
                case "label"       -> page.getByLabel(val);
                case "placeholder" -> page.getByPlaceholder(val);
                case "text"        -> page.getByText(val);
                case "css"         -> page.locator(val);      // leave as-is for author-supplied CSS
                case "xpath"       -> page.locator("xpath=" + val);
                case "role"        -> {
                    com.microsoft.playwright.options.AriaRole role;
                    try { role = com.microsoft.playwright.options.AriaRole.valueOf(val.toUpperCase()); }
                    catch (Exception e) { role = null; }
                    yield (role != null) ? page.getByRole(role) : null;
                }
                default -> null;
            };

            // Trigger early parse/validation so we can gracefully fallback on parse errors
            if (loc != null) {
                try { loc.first().count(); } catch (Exception e) { return null; }
            }
            return loc;
        } catch (Exception e) {
            return null; // any parse error -> let caller fallback to coords
        }
    }


    // Replace your old cssEscape with this:
    private static String cssEscapeIdent(String s) {
        if (s == null || s.isEmpty()) return "";
        StringBuilder out = new StringBuilder(s.length() * 2);
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            boolean isFirst = (i == 0);
            boolean isIdentChar =
                    (ch >= 'a' && ch <= 'z') ||
                            (ch >= 'A' && ch <= 'Z') ||
                            (ch >= '0' && ch <= '9') ||
                            ch == '-' || ch == '_';
            // If first char is digit, escape. Escape any non ident char (including ':', '.', spaces, etc.)
            if ((isFirst && (ch >= '0' && ch <= '9')) || !isIdentChar) {
                out.append('\\').append(ch);
            } else {
                out.append(ch);
            }
        }
        return out.toString();
    }

    // ---------- DTOs (hybrid flow) ----------

    public record StartResult(String sessionId, ScreenshotResponse screenshot) {}
    public record Selector(String strategy, String value) {}
    public record HybridStep(
            StepType type,
            String url,
            Coords coords,
            String text,
            Boolean pressEnter,
            Integer deltaY,
            String waitUntil,
            Integer waitAfterMs,
            Viewport viewport,
            Long timestamp,
            String label,
            Selector selector
    ) {}
    public record HybridStepsEnvelope(String version, java.util.List<HybridStep> steps) {}
    public record ReplayReport(int total, int executed, int from, int to, Integer failedAt, String error, ScreenshotResponse finalScreenshot) {}

    // ---------- Session holder ----------
    static class Session {
        final BrowserContext ctx;
        final Page page;
        final ExecutorService single;
        final int viewportWidth;
        final int viewportHeight;
        final double deviceScaleFactor;
        final java.util.List<HybridStep> history;
        volatile long lastUsed = System.currentTimeMillis();

        Session(BrowserContext ctx, Page page, int w, int h, double dpr) {
            this.ctx = ctx;
            this.page = page;
            this.viewportWidth = w;
            this.viewportHeight = h;
            this.deviceScaleFactor = dpr;
            this.single = Executors.newSingleThreadExecutor();
            this.history = new java.util.ArrayList<>();
        }
    }

    // ---------- utils ----------
    private static String sanitizeFilename(String name) {
        String n = (name == null || name.isBlank()) ? "recording" : name.trim();
        n = n.replaceAll("[\\\\/:*?\"<>|]", "_");
        return n;
    }


}
