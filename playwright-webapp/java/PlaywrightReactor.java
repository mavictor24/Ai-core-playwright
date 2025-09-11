import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.time.ZoneId;
import java.util.concurrent.ConcurrentHashMap;
import prerna.util.AssetUtility;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.PlaywrightException;
import com.microsoft.playwright.options.WaitUntilState;
import com.microsoft.playwright.options.Cookie;

import prerna.auth.AccessToken;
import prerna.auth.User;
import prerna.reactor.AbstractReactor;
import prerna.sablecc2.om.GenRowStruct;
import prerna.sablecc2.om.PixelDataType;
import prerna.sablecc2.om.ReactorKeysEnum;
import prerna.sablecc2.om.nounmeta.NounMetadata;


public class PlaywrightReactor extends AbstractReactor {
	
	private static final Logger classLogger = LogManager.getLogger(PlaywrightReactor.class);

	private final Playwright pw = Playwright.create();
    private Browser browser;
    Path recordingsDir;
    Path sessionsDir;
    private final ObjectMapper json = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    private final static Map<String, Session> sessions = new ConcurrentHashMap<>();

    
	public PlaywrightReactor() {
		this.keysToGet = new String[] {
				"endpoint", 
				"sessionId", 
				ReactorKeysEnum.PARAM_VALUES_MAP.getKey()};
		this.keyRequired = new int[] { 1 , 0 , 0 };
	}

	@Override
	public NounMetadata execute() {
		organizeKeys();
		
		browser = pw.chromium().launch(
	            new BrowserType.LaunchOptions().setHeadless(true));
	                    
		recordingsDir = initRecordingsDir();
        sessionsDir = initSessionsDir(); 

		String endpoint = this.keyValue.get(this.keysToGet[0]);
		String sessionId = this.keyValue.get(this.keysToGet[1]);
    	Map<String, Object> paramValues = getMap();

		switch (endpoint) {
		case "history":
			return new NounMetadata(history(sessionId), PixelDataType.MAP);
		case "save":
			boolean overwrite = paramValues.get("overwrite") != null ? (boolean) paramValues.get("overwrite"):false;
			return new NounMetadata(saveHistoryToFile(sessionId,
					paramValues.get("name").toString(), overwrite), PixelDataType.MAP);

        case "listrecordings":
            return new NounMetadata(listRecordings(), PixelDataType.MAP);

        case "replay":
        	ExecuteStepsRequest executeStepsRequest = json.convertValue(paramValues, ExecuteStepsRequest.class);
            replay(sessionId, executeStepsRequest.steps());
            return new NounMetadata(listRecordings(), PixelDataType.MAP);

        case "replayFile":
            return new NounMetadata(replayFromFile(sessionId, paramValues.get("name").toString()), PixelDataType.MAP);
		case "session": 
			CreateSessionRequest createSessionRequest = json.convertValue(paramValues, CreateSessionRequest.class);
            return new NounMetadata(createAndOpen(createSessionRequest), PixelDataType.MAP);
		case "screenshot":
			return new NounMetadata(screenshot(sessionId), PixelDataType.MAP);
		case "step":
			Step step = json.convertValue(paramValues, Step.class);
            return new NounMetadata(executeStep(sessionId, step), PixelDataType.MAP);
		case "metadata":
			return new NounMetadata(getMetadata(), PixelDataType.MAP);
        case "extractSession":
            SessionDataResponse sessionData = extractSessionData(sessionId);
            Path savedFile = saveSessionToFile(sessionData);
            
            Map<String, Object> response = new HashMap<>();
            response.put("sessionData", sessionData);
            response.put("savedFile", savedFile.getFileName().toString());
            response.put("filePath", savedFile.toString());
            return new NounMetadata(response, PixelDataType.MAP);
        case "createSessionFromFile":
            try {
                String fileName = paramValues.get("fileName").toString();
                String targetUrl = paramValues.containsKey("url") ? paramValues.get("url").toString() : null;
                
                SessionDataResponse savedSession = loadSessionFromFile(fileName);
                
                if (!"SUCCESS".equals(savedSession.status())) {
                    return new NounMetadata(new CreateResult(null, null), PixelDataType.MAP);
                }
                
                ExtendedCreateSessionRequest createRequest = new ExtendedCreateSessionRequest(
                    targetUrl != null ? targetUrl : savedSession.url(),
                    savedSession.viewportInfo() != null ? savedSession.viewportInfo().width() : null,
                    savedSession.viewportInfo() != null ? savedSession.viewportInfo().height() : null,
                    savedSession.viewportInfo() != null ? savedSession.viewportInfo().devicePixelRatio() : null,
                    savedSession.cookies(),
                    savedSession.localStorageData(),
                    savedSession.sessionStorageData(),
                    savedSession.userAgent()
                );
                
                return new NounMetadata(createAndOpenWithData(createRequest, savedSession.sessionId()), PixelDataType.MAP);
                
            } catch (Exception e) {
                classLogger.error("Failed to create session from file", e);
                throw new RuntimeException("Session creation from file failed", e);
            }    
		default:
            return new NounMetadata(true, PixelDataType.BOOLEAN);    
		}

	}

	private Path initRecordingsDir() {
        try {
            Path dir = Path.of(AssetUtility.getProjectAssetsFolder(this.insight.getContextProjectName(), this.insight.getContextProjectId()), "recordings");

            Files.createDirectories(dir); // creates recordings folder
            return dir;
        } catch (Exception ignore) {
            throw new RuntimeException("Cannot create recordings dir", ignore);
        }
    }

	private Path initSessionsDir() {
        try {
            Path dir = Path.of(AssetUtility.getProjectAssetsFolder(this.insight.getContextProjectName(), this.insight.getContextProjectId()), "sessions");
            Files.createDirectories(dir); // creates sessions folder
            return dir;
        } catch (Exception ignore) {
            throw new RuntimeException("Cannot create sessions dir", ignore);
        }
    }
	public record ExecuteStepsRequest(StepsEnvelope steps) {}
	
    private Session get(String id) {
        Session s = SessionReactor.sessions.get(id);  // Look in SessionReactor's map
        if (s == null) throw new RuntimeException("Unknown session: " + id);
        return s;
    }
    public record CreateResult(String sessionId, ScreenshotResponse firstShot) {}
    public record CreateSessionRequest(String url, Integer width, Integer height, Double deviceScaleFactor) {}
    public record ViewportInfo(int width, int height, double devicePixelRatio) {}
    public record SessionDataResponse(
        String sessionId, String url, String title, List<SerializableCookie> cookies,
        Object localStorageData, Object sessionStorageData, ViewportInfo viewportInfo,
        String userAgent, StepsEnvelope history, long timestamp, String status, String error
    ) {} 
    
    public record SessionInjectionRequest(
        String url, List<SerializableCookie> cookies, Object localStorageData, Object sessionStorageData,
        ViewportInfo viewportInfo, String userAgent
    ) {}
    public record SessionInjectionResponse(
        String sessionId, String currentUrl, String status, String error, long timestamp
    ) {}
    public record ExtendedCreateSessionRequest(
        String url, Integer width, Integer height, Double deviceScaleFactor,
        List<SerializableCookie> cookies, Object localStorageData, Object sessionStorageData, String userAgent
    ) {}
    
    
    private CreateResult createAndOpen(CreateSessionRequest req) {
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
        String id = UUID.randomUUID().toString();
        sessions.put(id, s);

        if (req.url() != null && !req.url().isBlank()) {
            s.history.steps().add(new Step(
                    StepType.NAVIGATE, req.url(), null, null, null, null, "networkidle", 0,
                    new Viewport(width, height, dpr), System.currentTimeMillis(), null
            ));
        }

        return new CreateResult(id, screenshot(id));
    }
  
	private ScreenshotResponse screenshot(String sessionId) {
        Session s = get(sessionId);
        byte[] buf = s.page.screenshot(new Page.ScreenshotOptions().setFullPage(false));
        String b64 = java.util.Base64.getEncoder().encodeToString(buf);

        int vpW = s.page.viewportSize().width;
        int vpH = s.page.viewportSize().height;

        // devicePixelRatio can come back as Integer or Double — always treat as Number
        Object raw = s.page.evaluate("() => Number.isFinite(window.devicePixelRatio) ? window.devicePixelRatio : 1");
        double dpr = (raw instanceof Number) ? ((Number) raw).doubleValue() : 1.0;

        return new ScreenshotResponse(b64, vpW, vpH, dpr);
    }
	
	public ScreenshotResponse executeStep(String sessionId, Step step) {
        Session s = get(sessionId);
        applyStep(s, step);
        s.history.steps().add(step);
        return screenshot(sessionId);
    }

    public ScreenshotResponse replay(String sessionId, StepsEnvelope steps) {
        // Reset context to a fresh page so replay is deterministic
        Session sOld = get(sessionId);
        sOld.ctx.close();

        BrowserContext ctx = browser.newContext(new Browser.NewContextOptions()
                .setViewportSize(steps.steps().get(0).viewport().width(),
                        steps.steps().get(0).viewport().height())
                .setDeviceScaleFactor(steps.steps().get(0).viewport().deviceScaleFactor())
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
    
    private void applyStep(Session s, Step step) {
        Page page = s.page;

        try {
            switch (step.type()) {
                case NAVIGATE -> {
                    var opts = new Page.NavigateOptions()
                            .setWaitUntil(com.microsoft.playwright.options.WaitUntilState.LOAD)
                            .setTimeout(60_000);
                    page.navigate(step.url(), opts);

                    // Optional short polish: try network idle without blocking forever
                    try {
                        page.waitForLoadState(com.microsoft.playwright.options.LoadState.NETWORKIDLE,
                                new Page.WaitForLoadStateOptions().setTimeout(4_000));
                    } catch (PlaywrightException ignored) {}
                }
                case CLICK -> {
                    String before = page.url();

                    // Perform the click
                    page.mouse().move(step.coords().x(), step.coords().y());
                    page.mouse().click(step.coords().x(), step.coords().y());

                    // If navigation happens, wait for it (URL changed)
                    try {
                        page.waitForURL(u -> !u.equals(before),
                                new Page.WaitForURLOptions().setTimeout(6_000)); // waits if it navigates
                    } catch (PlaywrightException ignored) {
                        // No URL change -> stay on same page; that's fine
                    }

                    // Then wait for DOM content to be ready and visible
                    try {
                        page.waitForLoadState(com.microsoft.playwright.options.LoadState.LOAD,
                                new Page.WaitForLoadStateOptions().setTimeout(3_000));
                    } catch (PlaywrightException ignored) {
                        // LOAD didn't come in time; continue (we'll still screenshot)
                    }
                }
                case TYPE -> {
                    page.mouse().click(step.coords().x(), step.coords().y());
                    if (step.text() != null) page.keyboard().type(step.text());
                    // if (step.label() != null) page.keyboard().type(step.label());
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
            }
            if (step.waitAfterMs() != null && step.waitAfterMs() > 0) {
                page.waitForTimeout(step.waitAfterMs());
            }
        } catch (Exception e) {
            throw new RuntimeException("Failed to apply step: " + step.type(), e);
        }
    }
    
    private static String sanitize(String name) {
        return name.replaceAll("[^a-zA-Z0-9._-]", "_");
    }

    private static String timestamp() {
        return DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").format(LocalDateTime.now());
    }

    public Path saveHistoryToFile(String sessionId, String name, boolean overwrite) {
        Path recordingsDir = initRecordingsDir(); // ensure dir exists

        StepsEnvelope env = history(sessionId);
        String base = sanitize(name == null || name.isBlank() ? ("script-" + timestamp()) : name);
        Path file = recordingsDir.resolve(base.endsWith(".json") ? base : (base + ".json"));
        
        try {
            if (!overwrite && Files.exists(file)) {
                // add suffix if exists
                file = recordingsDir.resolve(base + ".json");
                System.out.print(file);
            }
            json.writeValue(file.toFile(), env);
            return file;
        } catch (Exception e) {
            throw new RuntimeException("Failed to save script to: " + file, e);
        }
    }

    public java.util.List<String> listRecordings() {
        try (var stream = Files.list(recordingsDir)) {
            return stream.filter(p -> p.getFileName().toString().endsWith(".json"))
                    .map(p -> p.getFileName().toString())
                    .sorted()
                    .toList();
        } catch (Exception e) {
            throw new RuntimeException("Failed to list recordings", e);
        }
    }

    public StepsEnvelope loadStepsFromFile(String nameOrPath){
        Path file = nameOrPath.contains(FileSystems.getDefault().getSeparator())
                ? Paths.get(nameOrPath)
                : recordingsDir.resolve(nameOrPath.endsWith(".json") ? nameOrPath : nameOrPath + ".json");

        try {
            return json.readValue(file.toFile(), StepsEnvelope.class);
        } catch (Exception e) {
            throw new RuntimeException("Failed to read: " + file, e);
        }
    }

    public ScreenshotResponse replayFromFile(String sessionId, String nameOrPath) {
        StepsEnvelope env = loadStepsFromFile(nameOrPath);
        return replay(sessionId, env); // your existing deterministic replay
    }
    private void injectStorage(Page page, Object storageData, String storageType) {
        try {
            String dataJson = json.writeValueAsString(storageData);
            String script = String.format(
                "(function() {" +
                "  const data = %s;" +
                "  let count = 0;" +
                "  for (const [key, value] of Object.entries(data)) {" +
                "    %s.setItem(key, value);" +
                "    count++;" +
                "  }" +
                "  return count;" +
                "})()",
                dataJson, storageType
            );
            Object result = page.evaluate(script);
            classLogger.info("Injected {} {} items", result, storageType);
        } catch (Exception e) {
            classLogger.error("Failed to inject {} data", storageType, e);
        }
    }	

    private CreateResult createAndOpenWithData(ExtendedCreateSessionRequest req, String originalSessionId) {
        int width = req.width() != null ? req.width() : 1280;
        int height = req.height() != null ? req.height() : 800;
        double dpr = req.deviceScaleFactor() != null ? req.deviceScaleFactor() : 1.0;

        // Create context
        Browser.NewContextOptions ctxOps = new Browser.NewContextOptions()
                .setViewportSize(width, height)
                .setDeviceScaleFactor(dpr);
        
        if (req.userAgent() != null) {
            ctxOps.setUserAgent(req.userAgent());
        }

        BrowserContext ctx = browser.newContext(ctxOps);
        ctx.setDefaultTimeout(60_000);
        ctx.setDefaultNavigationTimeout(60_000);
        
        // Add cookies before page creation
        if (req.cookies() != null && !req.cookies().isEmpty()) {
            List<com.microsoft.playwright.options.Cookie> playwrightCookies = req.cookies().stream()
                .map(SerializableCookie::toPlaywrightCookie)
                .toList();
            ctx.addCookies(playwrightCookies);
        }
        
        Page page = ctx.newPage();

        // Navigate
        if (req.url() != null && !req.url().isBlank()) {
            page.navigate(req.url(), new Page.NavigateOptions().setWaitUntil(WaitUntilState.NETWORKIDLE));
            
            // Inject storage data after navigation
            if (req.localStorageData() != null) {
                injectStorage(page, req.localStorageData(), "localStorage");
            }
            
            if (req.sessionStorageData() != null) {
                injectStorage(page, req.sessionStorageData(), "sessionStorage");
            }
            
            // Reload if we injected data
            if (req.localStorageData() != null || req.sessionStorageData() != null) {
                page.reload();
                page.waitForLoadState();
            }
        } else {
            throw new IllegalArgumentException("URL is blank, please enter a valid url to start the session");
        }

        // Create session with session ID from the file
        Session s = new Session(ctx, page);
        String sessionId = originalSessionId; // Use the original session ID from the file
        
        // Store the session with its ID
        sessions.put(sessionId, s);
        SessionReactor.sessions.put(sessionId, s);

        // Record NAVIGATE step
        if (req.url() != null && !req.url().isBlank()) {
            s.history.steps().add(new Step(
                    StepType.NAVIGATE, req.url(), null, null, null, null, "networkidle", 0,
                    new Viewport(width, height, dpr), System.currentTimeMillis(), null
            ));
        }
        
        classLogger.info("Restored session from file with original ID: {}", sessionId);
        
        return new CreateResult(sessionId, screenshot(sessionId));
    }
    
    	
    public SessionDataResponse extractSessionData(String sessionId) {
        try {
            Session session = get(sessionId);
            
            // Extract cookies
            List<Cookie> playwrightCookies = session.page.context().cookies();
            List<SerializableCookie> serializableCookies = playwrightCookies.stream()
                .map(SerializableCookie::from)
                .toList();

            // Extract localStorage data
            Object localStorageData = session.page.evaluate(
                "() => { return Object.fromEntries(Object.entries(localStorage)); }"
            );
            
            // Extract sessionStorage data  
            Object sessionStorageData = session.page.evaluate(
                "() => { return Object.fromEntries(Object.entries(sessionStorage)); }"
            );
            
            // Get current state
            String currentUrl = session.page.url();
            String title = session.page.title();
            var viewport = session.page.viewportSize();
            
            // Get user agent
            String userAgent = (String) session.page.evaluate("() => navigator.userAgent");
            
            return new SessionDataResponse(
                sessionId,
                currentUrl,
                title,
                serializableCookies,
                localStorageData,
                sessionStorageData,
                new ViewportInfo(viewport.width, viewport.height, 
                    ((Number) session.page.evaluate("() => window.devicePixelRatio || 1.0")).doubleValue()),
                userAgent,
                session.history, 
                System.currentTimeMillis(),
                "SUCCESS",
                null
            );
            
        } catch (Exception e) {
            classLogger.error("Failed to extract session data for session: " + sessionId, e);
            return new SessionDataResponse(
                sessionId, null, null, null, null, null, null, null, null,
                System.currentTimeMillis(), "ERROR", e.getMessage()
            );
        }
    }
    
    public SessionInjectionResponse injectSessionIntoExisting(String sessionId, SessionInjectionRequest request) {
        try {
            Session session = get(sessionId);
            Page page = session.page;
            
            // Navigate to target URL if different
            if (request.url() != null && !request.url().equals(page.url())) {
                page.navigate(request.url());
            }
            
            if (request.cookies() != null && !request.cookies().isEmpty()) {
                List<Cookie> playwrightCookies = request.cookies().stream()
                    .map(SerializableCookie::toPlaywrightCookie)
                    .toList();
                session.page.context().addCookies(playwrightCookies);
            }

            // Inject storage data
            if (request.localStorageData() != null) {
                injectStorage(page, request.localStorageData(), "localStorage");
            }
            
            if (request.sessionStorageData() != null) {
                injectStorage(page, request.sessionStorageData(), "sessionStorage");
            }
            
            // Set viewport if provided
            if (request.viewportInfo() != null) {
                page.setViewportSize(request.viewportInfo().width(), request.viewportInfo().height());
            }
            
            // Reload to ensure data takes effect
            page.reload();
            page.waitForLoadState();
            
            return new SessionInjectionResponse(
                sessionId, page.url(), "SUCCESS", null, System.currentTimeMillis()
            );
            
        } catch (Exception e) {
            classLogger.error("Failed to inject session data for session: " + sessionId, e);
            return new SessionInjectionResponse(
                sessionId, null, "ERROR", e.getMessage(), System.currentTimeMillis()
            );
        }
    }
    
    public Path saveSessionToFile(SessionDataResponse sessionData) {
        String base = "session-" + timestamp();
        Path file = sessionsDir.resolve(base.endsWith(".json") ? base : (base + ".json"));
        boolean overwrite = false;
        try {
            if (!overwrite && Files.exists(file)) {
                String nameWithoutExt = base.endsWith(".json") ? 
                    base.substring(0, base.length() - 5) : base;
                file = sessionsDir.resolve(nameWithoutExt + "-" + timestamp() + ".json");
            }
            json.writeValue(file.toFile(), sessionData);
            classLogger.info("Saved session data to file: " + file);
            return file;
        } catch (Exception e) {
            throw new RuntimeException("Failed to save session to: " + file, e);
        }
    }

    public List<String> listSessions() {
        try (var stream = Files.list(sessionsDir)) {
            return stream.filter(p -> p.getFileName().toString().endsWith(".json"))
                    .map(p -> p.getFileName().toString())
                    .sorted()
                    .toList();
        } catch (Exception e) {
            throw new RuntimeException("Failed to list sessions", e);
        }
    }

    public SessionDataResponse loadSessionFromFile(String nameOrPath) {
        Path file = nameOrPath.contains(FileSystems.getDefault().getSeparator())
                ? Paths.get(nameOrPath)
                : sessionsDir.resolve(nameOrPath.endsWith(".json") ? nameOrPath : nameOrPath + ".json");
    
        try {
            return json.readValue(file.toFile(), SessionDataResponse.class);
        } catch (Exception e) {
            throw new RuntimeException("Failed to read session from: " + file, e);
        }
    }    
 
	@SuppressWarnings("unchecked")
	private Map<String, Object> getMap() {
        GenRowStruct mapGrs = this.store.getNoun(ReactorKeysEnum.PARAM_VALUES_MAP.getKey());
        if(mapGrs != null && !mapGrs.isEmpty()) {
            List<NounMetadata> mapInputs = mapGrs.getNounsOfType(PixelDataType.MAP);
            if(mapInputs != null && !mapInputs.isEmpty()) {
                return (Map<String, Object>) mapInputs.get(0).getValue();
            }
        }
        List<NounMetadata> mapInputs = this.curRow.getNounsOfType(PixelDataType.MAP);
        if(mapInputs != null && !mapInputs.isEmpty()) {
            return (Map<String, Object>) mapInputs.get(0).getValue();
        }
        return null;
    }
	
	private record UserMetadata(String name, String email, String id, String zone){}
	
	private UserMetadata getMetadata() {
		User user = this.insight.getUser();
		AccessToken token = user.getAccessToken(user.getPrimaryLogin());
		UserMetadata userMetadata = new UserMetadata(token.getName(), token.getEmail(), token.getId(), user.getZoneId().toString());
		return userMetadata;
	}
	
    @Override
    protected String getDescriptionForKey(String key) {
        if(key.equals("endpoint")) {
            return "This is the endpoint to be executed, e.g session, history, listRecordings, replay";
        } else if(key.equals(("sessionId"))) {
            return "The session ID to execute the action for, can be created using session endpoint";
        } else if(key.equals(ReactorKeysEnum.PARAM_VALUES_MAP.getKey())) {
            return "Map containing the parameters needed for each endpoint, e.g {'url':'https://www.google.com'}";
        }
        return super.getDescriptionForKey(key);
    }
}
