package com.MCP.playwright.controllers;

import com.MCP.playwright.dtos.CreateSessionRequest;
import com.MCP.playwright.dtos.ExecuteStepRequest;
import com.MCP.playwright.dtos.ExecuteStepsRequest;
import com.MCP.playwright.dtos.ScreenshotResponse;
import com.MCP.playwright.dtos.Step;
import com.MCP.playwright.dtos.StepsEnvelope;
import com.MCP.playwright.dtos.Viewport;
import com.MCP.playwright.services.SessionService;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequestMapping("/api/remote")
public class RemoteController {

    private final SessionService svc;

    public RemoteController(SessionService svc) {
        this.svc = svc;
    }

    // -------------------- Session lifecycle --------------------

    // Alias endpoints so old FE calling `/session` still works, and new can use `/create`
    @PostMapping({"/create", "/session"})
    public SessionService.CreateResult create(@RequestBody CreateSessionRequest req) {
        return svc.createAndOpen(req);
    }

    @GetMapping("/{sessionId}/screenshot")
    public ScreenshotResponse screenshot(@PathVariable String sessionId) {
        return svc.screenshot(sessionId);
    }

    @GetMapping("/{sessionId}/screenshot.png")
    public ResponseEntity<byte[]> screenshotPng(@PathVariable String sessionId,
                                                @RequestParam(name = "quality", required = false, defaultValue = "80") int quality) {
        byte[] png = svc.screenshotBytes(sessionId, quality);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_TYPE, MediaType.IMAGE_PNG_VALUE)
                .body(png);
    }

    // -------------------- Actions / Steps --------------------

    @PostMapping("/{sessionId}/step")
    public ScreenshotResponse step(@PathVariable String sessionId, @RequestBody ExecuteStepRequest req) {
        return svc.executeStep(sessionId, req.step());
    }

    @PostMapping("/{sessionId}/steps/replay")
    public ScreenshotResponse replaySteps(@PathVariable String sessionId, @RequestBody ExecuteStepsRequest req) {
        return svc.replay(sessionId, req.steps());
    }

    // -------------------- Replay from file (robust) --------------------

    /**
     * Robust file replay:
     * - If {sessionId} is valid -> use it.
     * - If {sessionId} is "undefined"/"null"/empty OR you call /replay/file (no path var),
     *   we auto-create a session using first NAVIGATE.url (or about:blank) and the first step's viewport if present.
     *   We set X-Session-Id header so the caller can capture the new session id.
     *
     * Request body: { "nameOrPath": "recording_YYYYMMDD_HHmmss.json" }
     */
    @PostMapping({"/{sessionId}/replay/file", "/replay/file"})
    public ResponseEntity<ScreenshotResponse> replayFromFile(
            @PathVariable(value = "sessionId", required = false) String sessionId,
            @RequestBody Map<String, String> body
    ) {
        String nameOrPath = body.get("nameOrPath");
        if (nameOrPath == null || nameOrPath.isBlank()) {
            return ResponseEntity.badRequest().build();
        }

        StepsEnvelope env = svc.loadStepsFromFile(nameOrPath);

        boolean needsSession =
                sessionId == null ||
                        sessionId.isBlank() ||
                        "undefined".equalsIgnoreCase(sessionId) ||
                        "null".equalsIgnoreCase(sessionId);

        String sid = sessionId;

        if (needsSession) {
            // Infer URL and viewport from the steps file
            String startUrl = inferFirstNavigateUrl(env);
            Viewport vp = inferViewport(env);

            // Create session
            SessionService.CreateResult created = svc.createAndOpen(
                    new CreateSessionRequest(startUrl, vp.width(), vp.height(), vp.deviceScaleFactor())
            );
            sid = created.sessionId();
        }

        ScreenshotResponse shot = svc.replay(sid, env);

        // Always set the header; if caller used a real sid they'll just ignore it
        return ResponseEntity.ok()
                .header("X-Session-Id", sid)
                .body(shot);
    }

    private static String inferFirstNavigateUrl(StepsEnvelope env) {
        if (env == null || env.steps() == null) return "about:blank";
        for (Step s : env.steps()) {
            if (s != null && "NAVIGATE".equals(s.type().name()) && s.url() != null && !s.url().isBlank()) {
                return s.url();
            }
        }
        return "about:blank";
    }

    private static Viewport inferViewport(StepsEnvelope env) {
        int w = 1280, h = 800; double dpr = 1.0;
        if (env != null && env.steps() != null && !env.steps().isEmpty()) {
            Step first = env.steps().get(0);
            if (first != null && first.viewport() != null) {
                w = Optional.ofNullable(first.viewport().width()).orElse(1280);
                h = Optional.ofNullable(first.viewport().height()).orElse(800);
                dpr = Optional.ofNullable(first.viewport().deviceScaleFactor()).orElse(1.0);
            }
        }
        return new Viewport(w, h, dpr);
    }

    // -------------------- History & Recordings --------------------

    @GetMapping("/{sessionId}/history")
    public StepsEnvelope history(@PathVariable String sessionId) {
        return svc.history(sessionId);
    }

    @GetMapping("/recordings")
    public List<String> listRecordings() {
        return svc.listRecordings();
    }

    /**
     * Save current session’s history to a timestamped JSON file.
     * Returns { "path": "/abs/path/recording_YYYYMMDD_HHmmss.json" }
     */
    @PostMapping("/{sessionId}/save")
    public Map<String, String> save(@PathVariable String sessionId) {
        String path = svc.saveHistoryToFile(sessionId);
        return Map.of("path", path);
    }

    /**
     * Convenience: fetch the StepsEnvelope content of a saved file by name.
     * Your FE calls this during "Load From File".
     * Example: GET /api/remote/recordings/get?name=recording_20250926_120301.json
     */
    @GetMapping("/recordings/get")
    public StepsEnvelope getRecording(@RequestParam("name") String nameOrPath) {
        return svc.loadStepsFromFile(nameOrPath);
    }

    // -------------------- Probe --------------------

    @PostMapping("/{sessionId}/probe")
    public Object probe(@PathVariable String sessionId, @RequestBody Map<String, Integer> body) {
        int x = body.getOrDefault("x", 0);
        int y = body.getOrDefault("y", 0);
        return svc.probeElementAt(sessionId, x, y);
    }

    // -------------------- (Optional) Basic review hooks --------------------
    // Kept minimal; add more if you need the full wizard behavior again.

    @PostMapping("/{sessionId}/review/start")
    public Object reviewStart(@PathVariable String sessionId) {
        return svc.reviewStart(sessionId);
    }

    @PostMapping("/{sessionId}/review/apply/{index}")
    public ScreenshotResponse reviewApply(@PathVariable String sessionId, @PathVariable int index) {
        return svc.reviewApplyAt(sessionId, index);
    }

    @GetMapping("/{sessionId}/review/screenshot")
    public ScreenshotResponse reviewPeekShot(@PathVariable String sessionId) {
        return svc.reviewPeekShot(sessionId);
    }
}
