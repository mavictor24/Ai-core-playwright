package com.MCP.playwright.services;

import com.MCP.playwright.dtos.ElementFingerprint;
import com.MCP.playwright.dtos.ElementProbeResponse;

import java.util.*;

public class ElementFingerprintMapper {

    public static ElementFingerprint fromProbe(ElementProbeResponse p) {
        if (p == null) return null;
        Map<String, String> attrs = Optional.ofNullable(p.attrs()).orElse(Map.of());

        String dataTestId = firstNonBlank(
                attrs.get("data-testid"),
                attrs.get("data-test-id"),
                attrs.get("data-test"),
                attrs.get("data-qa"),
                attrs.get("data-cy"),
                attrs.get("data-automation-id")
        );

        String id          = blankToNull(attrs.get("id"));
        String role        = blankToNull(p.role());
        String label       = blankToNull(p.labelText());
        String placeholder = blankToNull(p.placeholder());

        // If you include visible text in your probe, map it here.
        // Fallback to aria-label/title from attrs if no labelText given.
        String text = blankToNull(attrs.get("aria-label"));
        if (text == null) text = blankToNull(attrs.get("title"));

        String css  = blankToNull(p.selector());
        String xpath = null;               // optional (not in probe today)
        String href = blankToNull(p.href());
        String tag  = blankToNull(p.tag());

        String classesAttr = attrs.getOrDefault("class", null);
        String[] classes = classesAttr == null ? null
                : Arrays.stream(classesAttr.split("\\s+"))
                .filter(s -> !s.isBlank())
                .toArray(String[]::new);

        Integer nth = null; // you can compute & fill this if you like

        return new ElementFingerprint(
                dataTestId, id, role, label, placeholder, text,
                css, xpath, href, tag, classes, nth
        );
    }

    private static String firstNonBlank(String... vals) {
        if (vals == null) return null;
        for (String v : vals) if (v != null && !v.isBlank()) return v;
        return null;
    }

    private static String blankToNull(String s) {
        return (s == null || s.isBlank()) ? null : s;
    }
}
