package com.MCP.playwright.controllers;

import com.MCP.playwright.services.HybridSessionService;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.Map;

@RestController
@RequestMapping("/api/hybrid")
public class HybridRemoteController {

    private final HybridSessionService svc;

    public HybridRemoteController(HybridSessionService svc) {
        this.svc = svc;
    }

    // ----- Sessions & basics -----

    @PostMapping(
            value = "/sessions",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public HybridSessionService.StartResult start(@RequestBody com.MCP.playwright.dtos.CreateSessionRequest req) {
        // If you prefer to use the service's record for CreateSessionRequest, map here.
        return svc.createAndOpen(req);
    }

    @GetMapping(value = "/sessions/{sessionId}/screenshot", produces = MediaType.APPLICATION_JSON_VALUE)
    public HybridSessionService.ScreenshotResponse screenshot(
            @PathVariable String sessionId,
            @RequestParam(name = "fresh", required = false, defaultValue = "false") boolean fresh) {
        return svc.screenshot(sessionId, fresh);
    }

    @PostMapping(
            value = "/sessions/{sessionId}/probe",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public HybridSessionService.ElementProbeResponse probe(
            @PathVariable String sessionId,
            @RequestBody HybridSessionService.Coords coords) {
        return svc.probeElementAt(sessionId, coords.x(), coords.y());
    }

    @PostMapping(
            value = "/sessions/{sessionId}/steps",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public HybridSessionService.ScreenshotResponse step(
            @PathVariable String sessionId,
            @RequestBody HybridSessionService.HybridStep step) {
        return svc.executeStep(sessionId, step);
    }

    @GetMapping(value = "/sessions/{sessionId}/steps", produces = MediaType.APPLICATION_JSON_VALUE)
    public java.util.List<HybridSessionService.HybridStep> history(@PathVariable String sessionId) {
        return svc.history(sessionId);
    }

    // ----- Envelope / Save / Download -----

    @GetMapping(value = "/sessions/{sessionId}/steps/envelope", produces = MediaType.APPLICATION_JSON_VALUE)
    public HybridSessionService.HybridStepsEnvelope envelope(@PathVariable String sessionId) {
        return svc.getEnvelope(sessionId);
    }

    @GetMapping(value = "/sessions/{sessionId}/steps/download", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ByteArrayResource> download(
            @PathVariable String sessionId,
            @RequestParam(name = "name", required = false, defaultValue = "recording") String name) {

        byte[] bytes = svc.getEnvelopeBytes(sessionId);
        String filename = (name.endsWith(".json") ? name : name + ".json");
        ByteArrayResource body = new ByteArrayResource(bytes);

        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=UTF-8''" + urlEncode(filename))
                .contentType(MediaType.APPLICATION_JSON)
                .contentLength(bytes.length)
                .body(body);
    }

    @PostMapping(value = "/sessions/{sessionId}/steps/save", produces = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, String> save(
            @PathVariable String sessionId,
            @RequestParam("name") String name) {
        String path = svc.saveHistory(sessionId, name);
        return java.util.Map.of("path", path);
    }

    @DeleteMapping("/sessions/{sessionId}")
    public void stop(@PathVariable String sessionId) {
        svc.destroy(sessionId);
    }

    // ----- Batch Replay (existing) -----

    @PostMapping(
            value = "/sessions/{sessionId}/replay",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public HybridSessionService.ReplayReport replayJson(
            @PathVariable String sessionId,
            @RequestBody HybridSessionService.HybridStepsEnvelope env,
            @RequestParam(name = "from", required = false) Integer from,
            @RequestParam(name = "to", required = false) Integer to,
            @RequestParam(name = "delayMs", required = false) Integer delayMs,
            @RequestParam(name = "stopOnError", defaultValue = "true") boolean stopOnError) {
        return svc.replay(sessionId, env, from, to, delayMs, stopOnError);
    }

    @PostMapping(
            value = "/sessions/{sessionId}/replay/file",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public HybridSessionService.ReplayReport replayFile(
            @PathVariable String sessionId,
            @RequestPart("file") MultipartFile file,
            @RequestParam(name = "from", required = false) Integer from,
            @RequestParam(name = "to", required = false) Integer to,
            @RequestParam(name = "delayMs", required = false) Integer delayMs,
            @RequestParam(name = "stopOnError", defaultValue = "true") boolean stopOnError) throws Exception {
        return svc.replayFromFileUpload(sessionId, file.getInputStream(), from, to, delayMs, stopOnError);
    }

    @PostMapping(value = "/sessions/{sessionId}/replay/path", produces = MediaType.APPLICATION_JSON_VALUE)
    public HybridSessionService.ReplayReport replayPath(
            @PathVariable String sessionId,
            @RequestParam("path") String path,
            @RequestParam(name = "from", required = false) Integer from,
            @RequestParam(name = "to", required = false) Integer to,
            @RequestParam(name = "delayMs", required = false) Integer delayMs,
            @RequestParam(name = "stopOnError", defaultValue = "true") boolean stopOnError) {
        return svc.replayFromPath(sessionId, path, from, to, delayMs, stopOnError);
    }

    // ----- Step-by-step Replay (NEW) -----

    /** Load JSON envelope (raw body) for step-by-step, pointer = -1. */
    @PostMapping(
            value = "/sessions/{sessionId}/replay/load",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public HybridSessionService.StepByStepState loadReplay(
            @PathVariable String sessionId,
            @RequestBody HybridSessionService.HybridStepsEnvelope env) {
        return svc.loadReplay(sessionId, env);
    }

    /** Load from uploaded file for step-by-step. */
    @PostMapping(
            value = "/sessions/{sessionId}/replay/loadFile",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public HybridSessionService.StepByStepState loadReplayFile(
            @PathVariable String sessionId,
            @RequestPart("file") MultipartFile file) throws Exception {
        var env = new com.fasterxml.jackson.databind.ObjectMapper()
                .findAndRegisterModules()
                .readValue(file.getInputStream(), HybridSessionService.HybridStepsEnvelope.class);
        return svc.loadReplay(sessionId, env);
    }

    /** Reset pointer to -1 (before first step). */
    @PostMapping(value = "/sessions/{sessionId}/replay/reset", produces = MediaType.APPLICATION_JSON_VALUE)
    public HybridSessionService.StepByStepState resetReplay(@PathVariable String sessionId) {
        return svc.resetReplay(sessionId);
    }

    /** Status (index, total, startUrl). */
    @GetMapping(value = "/sessions/{sessionId}/replay/status", produces = MediaType.APPLICATION_JSON_VALUE)
    public HybridSessionService.StepByStepState replayStatus(@PathVariable String sessionId) {
        return svc.replayStatus(sessionId);
    }

    /** Execute next step; returns new index, screenshot, and diagnostics. */
    @PostMapping(value = "/sessions/{sessionId}/replay/next", produces = MediaType.APPLICATION_JSON_VALUE)
    public HybridSessionService.StepByStepResult replayNext(@PathVariable String sessionId) {
        return svc.replayNext(sessionId);
    }

    private static String urlEncode(String s) {
        return java.net.URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
    }

    @PostMapping(value = "/sessions/{sessionId}/replay/skip", produces = MediaType.APPLICATION_JSON_VALUE)
    public HybridSessionService.StepByStepResult replaySkip(@PathVariable String sessionId,
                                                            @RequestParam(name = "count", required = false) Integer count) {
        return svc.replaySkip(sessionId, count);
    }
}
