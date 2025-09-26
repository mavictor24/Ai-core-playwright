package com.MCP.playwright.dtos;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Extended Step that remains coords-first while optionally carrying an ElementFingerprint
 * for robust replays. Additive & nullable -> backward compatible.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record Step(
        StepType type,
        String url,                 // NAVIGATE
        Coords coords,              // CLICK/TYPE/SCROLL (CSS pixels)
        String text,                // TYPE
        Boolean pressEnter,         // TYPE
        Integer deltaY,             // SCROLL
        String waitUntil,           // NAVIGATE
        Integer waitAfterMs,        // generic wait after action
        Viewport viewport,          // viewport used to compute coords
        Long timestamp,
        String label,               // optional label (TYPE)

        // NEW (optional): stable identifier of the target element
        ElementFingerprint fingerprint
) {}
