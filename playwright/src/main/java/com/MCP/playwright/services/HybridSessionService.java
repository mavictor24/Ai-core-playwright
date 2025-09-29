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
import java.util.regex.Pattern;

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

    /** Create a session and, if url is provided, navigate there and store a NAVIGATE step as step #0. */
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
                // may still be loading — client can get a fresh screenshot
            }
            // Record the starting NAVIGATE step as step #0 (so the file can navigate automatically later)
            HybridStep nav = new HybridStep(
                    StepType.NAVIGATE,
                    req.url(),
                    null, null, null,
                    null,
                    "domcontentloaded",
                    300,
                    new Viewport(width, height, dpr),
                    System.currentTimeMillis(),
                    "Start",
                    null
            );
            s.history.add(nav);
            s.startUrl = req.url();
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

        Object raw = s.page.evaluate(script, java.util.Map.of("x", x, "y", y));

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

    // ------ Envelope & save/download ------

    public HybridStepsEnvelope getEnvelope(String sessionId) {
        Session s = get(sessionId);
        return new HybridStepsEnvelope("hybrid-v1", s.startUrl, java.util.List.copyOf(s.history));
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

    // ---------- Batch Replay (existing) ----------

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

    // ---------- Step-by-step Replay (NEW) ----------

    /** Load an envelope for step-by-step; pointer starts at -1 (before first step). */
    public StepByStepState loadReplay(String sessionId, HybridStepsEnvelope env) {
        Session s = get(sessionId);
        s.replay = new ReplayCursor(env, -1);
        // If no explicit startUrl in envelope, try to pick it from the first NAVIGATE step (if any)
        if ((env.startUrl() == null || env.startUrl().isBlank()) && env.steps() != null && !env.steps().isEmpty()) {
            HybridStep first = env.steps().get(0);
            if (first.type() == StepType.NAVIGATE && first.url() != null) {
                s.replay.startUrl = first.url();
            }
        } else {
            s.replay.startUrl = env.startUrl();
        }
        return new StepByStepState(s.replay.index, env.steps() != null ? env.steps().size() : 0, s.replay.startUrl);
    }

    /** Reset pointer to -1 (before first step). */
    public StepByStepState resetReplay(String sessionId) {
        Session s = get(sessionId);
        if (s.replay == null) throw new IllegalStateException("No replay loaded.");
        s.replay.index = -1;
        return new StepByStepState(s.replay.index, s.replay.total(), s.replay.startUrl);
    }

    /** Current pointer & metadata. */
    public StepByStepState replayStatus(String sessionId) {
        Session s = get(sessionId);
        if (s.replay == null) throw new IllegalStateException("No replay loaded.");
        return new StepByStepState(s.replay.index, s.replay.total(), s.replay.startUrl);
    }

    /** Execute the next step (index + 1); returns the new index and a screenshot. */
    public StepByStepResult replayNext(String sessionId) {
        Session s = get(sessionId);
        if (s.replay == null) throw new IllegalStateException("No replay loaded.");
        HybridStepsEnvelope env = s.replay.env;
        int next = s.replay.index + 1;
        if (env.steps() == null || next >= env.steps().size()) {
            return new StepByStepResult(s.replay.index, env.steps() != null ? env.steps().size() : 0, true, null, "EOF", screenshot(sessionId, false));
        }

        HybridStep step = env.steps().get(next);
        String err = null;
        try {
            applyStep(s, step);
            s.replay.index = next;
        } catch (Exception ex) {
            err = ex.getMessage();
            // do not advance pointer on failure
        }
        ScreenshotResponse shot = screenshot(sessionId, false);
        return new StepByStepResult(s.replay.index, env.steps().size(), false, (err == null), err, shot);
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

    // ---- Robust locator pipeline (fast preflight + heal + coords fallback) ----

    private static String cssEscapeIdent(String s) {
        if (s == null || s.isEmpty()) return "";
        StringBuilder out = new StringBuilder(s.length() * 2);
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            boolean first = (i == 0);
            boolean ident =
                    (ch >= 'a' && ch <= 'z') ||
                            (ch >= 'A' && ch <= 'Z') ||
                            (ch >= '0' && ch <= '9') ||
                            ch == '-' || ch == '_';
            if ((first && Character.isDigit(ch)) || !ident) out.append('\\').append(ch);
            else out.append(ch);
        }
        return out.toString();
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
                case "css"         -> page.locator(val);
                case "xpath"       -> page.locator("xpath=" + val);
                case "role"        -> {
                    AriaRole role; try { role = AriaRole.valueOf(val.toUpperCase()); } catch (Exception e) { role = null; }
                    yield (role != null) ? page.getByRole(role) : null;
                }
                default -> null;
            };
            if (loc == null) return null;
            try { if (loc.first().count() == 0) return null; } catch (Exception e) { return null; }
            return loc.first();
        } catch (Exception e) {
            return null;
        }
    }

    private Locator healSelector(Page page, int x, int y) {
        String script =
                "({x,y})=>{ const el=document.elementFromPoint(x,y); if(!el) return null;"
                        + " const id=el.id; if(id) return {strategy:'id',value:id};"
                        + " const testId=el.getAttribute('data-testid')||el.getAttribute('data-test-id'); if(testId) return {strategy:'testId',value:testId};"
                        + " const label=(el.labels&&el.labels[0]&&el.labels[0].innerText)||el.getAttribute('aria-label'); if(label) return {strategy:'label',value:label.trim()};"
                        + " const ph=el.getAttribute('placeholder'); if(ph) return {strategy:'placeholder',value:ph};"
                        + " const role=el.getAttribute('role'); if(role) return {strategy:'role',value:role};"
                        + " function css(e){ if(!e||e===document.body) return 'body'; if(e.id) return '#'+CSS.escape(e.id);"
                        + "   let s=e.localName; if(e.classList.length && e.classList.length<=3) s+='.'+[...e.classList].map(c=>CSS.escape(c)).join('.');"
                        + "   const p=e.parentElement; if(!p) return s; const sib=[...p.children].filter(c=>c.localName===e.localName);"
                        + "   const idx=sib.indexOf(e)+1; return css(p)+' > '+s+`:nth-of-type(${idx})`; }"
                        + " return {strategy:'css', value: css(el)}; }";

        Map<String, String> sel = evaluateSelectorProbeSafely(
                page, script, java.util.Map.of("x", x, "y", y));

        if (sel == null) return null;
        return resolveLocator(page, new Selector(sel.get("strategy"), sel.get("value")));
    }


    private boolean tryClickFast(Locator loc) {
        if (loc == null) return false;
        try {
            loc.click(new Locator.ClickOptions().setTimeout(300));
            return true;
        } catch (Exception ignore) { return false; }
    }

    private boolean tryFocusAndTypeFast(Locator loc, String text) {
        if (loc == null) return false;
        try {
            loc.click(new Locator.ClickOptions().setTimeout(300));
            if (text != null) {
                try { loc.fill(text, new Locator.FillOptions().setTimeout(300)); }
                catch (Exception e) { loc.type(text, new Locator.TypeOptions().setTimeout(300)); }
            }
            return true;
        } catch (Exception ignore) { return false; }
    }

    private void clickWithFallback(Page page, HybridStep step) {
        String before = page.url();
        boolean ok = tryClickFast(resolveLocator(page, step.selector()));

        if (!ok && step.coords() != null) {
            Locator healed = null;
            try { healed = healSelector(page, step.coords().x(), step.coords().y()); } catch (Exception ignore) {}
            ok = tryClickFast(healed);
        }
        if (!ok && step.coords() != null) {
            page.mouse().move(step.coords().x(), step.coords().y());
            page.mouse().click(step.coords().x(), step.coords().y());
        }

        // After click (login etc.), the page likely navigates. Keep waits short but tolerant.
        try { page.waitForURL(u -> !u.equals(before), new Page.WaitForURLOptions().setTimeout(5000)); } catch (Exception ignore) {}
        try { page.waitForLoadState(com.microsoft.playwright.options.LoadState.DOMCONTENTLOADED,
                new Page.WaitForLoadStateOptions().setTimeout(5000)); } catch (Exception ignore) {}
    }

    private void typeWithFallback(Page page, HybridStep step) {
        boolean ok = tryFocusAndTypeFast(resolveLocator(page, step.selector()), step.text());
        if (!ok && step.coords() != null) {
            Locator healed = null;
            try { healed = healSelector(page, step.coords().x(), step.coords().y()); } catch (Exception ignore) {}
            ok = tryFocusAndTypeFast(healed, step.text());
        }
        if (!ok && step.coords() != null) {
            page.mouse().click(step.coords().x(), step.coords().y());
            if (step.text() != null) page.keyboard().type(step.text());
        }
        if (Boolean.TRUE.equals(step.pressEnter())) page.keyboard().press("Enter");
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
    public record HybridStepsEnvelope(String version, String startUrl, java.util.List<HybridStep> steps) {}
    public record ReplayReport(int total, int executed, int from, int to, Integer failedAt, String error, ScreenshotResponse finalScreenshot) {}

    // Step-by-step DTOs
    public record StepByStepState(int index, int total, String startUrl) {}
    public record StepByStepResult(int index, int total, boolean eof, Boolean success, String error, ScreenshotResponse screenshot) {}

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
        String startUrl; // set at create if any
        ReplayCursor replay;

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

    static class ReplayCursor {
        final HybridStepsEnvelope env;
        volatile int index; // -1 before first
        String startUrl;
        ReplayCursor(HybridStepsEnvelope env, int index) { this.env = env; this.index = index; }
        int total() { return env.steps() == null ? 0 : env.steps().size(); }
    }

    // ---------- utils ----------
    private static String sanitizeFilename(String name) {
        String n = (name == null || name.isBlank()) ? "recording" : name.trim();
        // broader sanitize to keep Windows happy
        n = Pattern.compile("[\\\\/:*?\"<>|]").matcher(n).replaceAll("_");
        return n;
    }

    // --- add this helper ---
    @SuppressWarnings("unchecked")
    private Map<String, String> evaluateSelectorProbeSafely(Page page, String script, Map<String, Object> args) {
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                Object raw = page.evaluate(script, args);
                return (Map<String, String>) raw; // may be null
            } catch (PlaywrightException ex) {
                String msg = ex.getMessage();
                boolean ctxDestroyed = msg != null && msg.toLowerCase().contains("execution context was destroyed");
                if (!ctxDestroyed || attempt == 1) {
                    // Not a navigation race OR already retried -> give up
                    return null;
                }
                // We likely hit a navigation; wait briefly for DOM to be ready, then retry once
                try { page.waitForLoadState(com.microsoft.playwright.options.LoadState.DOMCONTENTLOADED,
                        new Page.WaitForLoadStateOptions().setTimeout(3000)); } catch (Exception ignore) {}
            } catch (Exception e) {
                return null;
            }
        }
        return null;
    }

}
