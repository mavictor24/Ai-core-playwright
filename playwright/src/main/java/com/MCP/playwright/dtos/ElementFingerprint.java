package com.MCP.playwright.dtos;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * A stable, multi-signal identifier for a DOM element that was interacted with.
 * All fields are optional; during replay we try the most stable first.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ElementFingerprint(
        // High-stability signals
        String dataTestId,     // data-testid / data-test-id / data-qa / ...
        String id,             // element id

        // A11y / semantic signals
        String role,           // e.g. "button", "link", "textbox"
        String label,          // accessible name / label text
        String placeholder,    // inputs
        String text,           // short inner text (if any)

        // Structural selectors
        String css,            // synthesized CSS selector
        String xpath,          // optional XPath

        // Link-ish signals
        String href,           // for anchors

        // Tag + classes (for last-resort nth-of-type)
        String tag,            // e.g. "button"
        String[] classes,      // class list
        Integer nthOfType      // 1-based :nth-of-type index (optional)
) {}