public record SerializableCookie(
    String name,
    String value,
    String domain,
    String path,
    Double expires,
    Boolean httpOnly,
    Boolean secure,
    String sameSite
) {
    public static SerializableCookie from(com.microsoft.playwright.options.Cookie playwrightCookie) {
        return new SerializableCookie(
            playwrightCookie.name,
            playwrightCookie.value,
            playwrightCookie.domain,
            playwrightCookie.path,
            playwrightCookie.expires,
            playwrightCookie.httpOnly,
            playwrightCookie.secure,
            playwrightCookie.sameSite != null ? playwrightCookie.sameSite.toString() : null
        );
    }
    
    public com.microsoft.playwright.options.Cookie toPlaywrightCookie() {
        com.microsoft.playwright.options.Cookie cookie = new com.microsoft.playwright.options.Cookie(this.name, this.value);
        if (this.domain != null) cookie.setDomain(this.domain);
        if (this.path != null) cookie.setPath(this.path);
        if (this.expires != null) cookie.setExpires(this.expires);
        if (this.httpOnly != null) cookie.setHttpOnly(this.httpOnly);
        if (this.secure != null) cookie.setSecure(this.secure);
        if (this.sameSite != null) {
            try {
                cookie.setSameSite(com.microsoft.playwright.options.SameSiteAttribute.valueOf(this.sameSite.toUpperCase()));
            } catch (IllegalArgumentException e) {
                // Ignore invalid sameSite values
            }
        }
        return cookie;
    }
}