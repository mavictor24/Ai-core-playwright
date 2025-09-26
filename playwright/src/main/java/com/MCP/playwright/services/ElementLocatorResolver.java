package com.MCP.playwright.services;

import com.MCP.playwright.dtos.ElementFingerprint;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.AriaRole;

import java.util.Locale;

public class ElementLocatorResolver {

    public static Locator resolve(Page page, ElementFingerprint fp) {
        if (page == null || fp == null) return null;

        // 1) data-testid
        if (notEmpty(fp.dataTestId())) {
            try {
                Locator l = page.getByTestId(fp.dataTestId());
                if (exists(l)) return l;
            } catch (Throwable ignore) {}
        }

        // 2) id
        if (notEmpty(fp.id())) {
            Locator l = page.locator("#" + cssEscape(fp.id()));
            if (exists(l)) return l;
        }

        // 3) role + label/text (accessible name)
        if (notEmpty(fp.role()) && (notEmpty(fp.label()) || notEmpty(fp.text()))) {
            try {
                var role = safeRole(fp.role());
                var opts = new Page.GetByRoleOptions();
                if (notEmpty(fp.label())) opts.setName(fp.label());
                else if (notEmpty(fp.text())) opts.setName(fp.text());
                Locator l = page.getByRole(role, opts);
                if (exists(l)) return l;
            } catch (Throwable ignore) {}
        }

        // 4) label
        if (notEmpty(fp.label())) {
            try {
                Locator l = page.getByLabel(fp.label());
                if (exists(l)) return l;
            } catch (Throwable ignore) {}
        }

        // 5) placeholder
        if (notEmpty(fp.placeholder())) {
            try {
                Locator l = page.getByPlaceholder(fp.placeholder());
                if (exists(l)) return l;
            } catch (Throwable ignore) {}
        }

        // 6) short visible text
        if (notEmpty(fp.text()) && fp.text().length() <= 60) {
            try {
                Locator l = page.getByText(fp.text());
                if (exists(l)) return l;
            } catch (Throwable ignore) {}
        }

        // 7) css
        if (notEmpty(fp.css())) {
            Locator l = page.locator(fp.css());
            if (exists(l)) return l;
        }

        // 8) xpath
        if (notEmpty(fp.xpath())) {
            Locator l = page.locator("xpath=" + fp.xpath());
            if (exists(l)) return l;
        }

        // 9) tag + classes + nth-of-type (last resort)
        if (notEmpty(fp.tag())) {
            StringBuilder sel = new StringBuilder(fp.tag().toLowerCase(Locale.ROOT));
            if (fp.classes() != null) {
                for (String c : fp.classes()) {
                    if (notEmpty(c)) sel.append('.').append(cssEscape(c));
                }
            }
            if (fp.nthOfType() != null && fp.nthOfType() > 0) {
                sel.append(":nth-of-type(").append(fp.nthOfType()).append(')');
            }
            Locator l = page.locator(sel.toString());
            if (exists(l)) return l;
        }

        return null;
    }

    private static boolean notEmpty(String s) {
        return s != null && !s.isBlank();
    }

    private static boolean exists(Locator l) {
        try { return l != null && l.first().count() > 0; } catch (Throwable t) { return false; }
    }

    private static AriaRole safeRole(String role) {
        try { return AriaRole.valueOf(role.trim().toUpperCase(Locale.ROOT)); }
        catch (IllegalArgumentException iae) {
            return switch (role.trim().toLowerCase(Locale.ROOT)) {
                case "textbox", "input" -> AriaRole.TEXTBOX;
                case "link" -> AriaRole.LINK;
                case "button" -> AriaRole.BUTTON;
                case "checkbox" -> AriaRole.CHECKBOX;
                case "radio" -> AriaRole.RADIO;
                case "combobox" -> AriaRole.COMBOBOX;
                case "option" -> AriaRole.OPTION;
                case "heading" -> AriaRole.HEADING;
                default -> AriaRole.BUTTON;
            };
        }
    }

    /** Simple CSS identifier escape for ids/classes. */
    private static String cssEscape(String ident) {
        if (ident == null) return "";
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < ident.length(); i++) {
            char ch = ident.charAt(i);
            if (Character.isLetterOrDigit(ch) || ch == '-' || ch == '_') out.append(ch);
            else out.append('\\').append(ch);
        }
        return out.toString();
    }
}
