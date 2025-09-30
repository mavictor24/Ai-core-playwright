// StepByStepResult.java
package com.MCP.playwright.dtos;


public class StepByStepResult {
    private int index;

    public int getTotal() {
        return total;
    }

    public StepByStepResult(int index, int total, boolean eof, Boolean success, String error, ScreenshotResponse screenshot, StepFailureReason reason, String pageUrl, String selectorTried, Integer x, Integer y, String callLog, String exceptionType, Long timeoutMs) {
        this.index = index;
        this.total = total;
        this.eof = eof;
        this.success = success;
        this.error = error;
        this.screenshot = screenshot;
        this.reason = reason;
        this.pageUrl = pageUrl;
        this.selectorTried = selectorTried;
        this.x = x;
        this.y = y;
        this.callLog = callLog;
        this.exceptionType = exceptionType;
        this.timeoutMs = timeoutMs;
    }

    public void setTotal(int total) {
        this.total = total;
    }

    public int getIndex() {
        return index;
    }

    public void setIndex(int index) {
        this.index = index;
    }

    public boolean isEof() {
        return eof;
    }

    public void setEof(boolean eof) {
        this.eof = eof;
    }

    public Boolean getSuccess() {
        return success;
    }

    public void setSuccess(Boolean success) {
        this.success = success;
    }

    public String getError() {
        return error;
    }

    public void setError(String error) {
        this.error = error;
    }

    public ScreenshotResponse getScreenshot() {
        return screenshot;
    }

    public void setScreenshot(ScreenshotResponse screenshot) {
        this.screenshot = screenshot;
    }

    public StepFailureReason getReason() {
        return reason;
    }

    public void setReason(StepFailureReason reason) {
        this.reason = reason;
    }

    public String getPageUrl() {
        return pageUrl;
    }

    public void setPageUrl(String pageUrl) {
        this.pageUrl = pageUrl;
    }

    public String getSelectorTried() {
        return selectorTried;
    }

    public void setSelectorTried(String selectorTried) {
        this.selectorTried = selectorTried;
    }

    public Integer getX() {
        return x;
    }

    public void setX(Integer x) {
        this.x = x;
    }

    public Integer getY() {
        return y;
    }

    public void setY(Integer y) {
        this.y = y;
    }

    public String getCallLog() {
        return callLog;
    }

    public void setCallLog(String callLog) {
        this.callLog = callLog;
    }

    public String getExceptionType() {
        return exceptionType;
    }

    public void setExceptionType(String exceptionType) {
        this.exceptionType = exceptionType;
    }

    public Long getTimeoutMs() {
        return timeoutMs;
    }

    public void setTimeoutMs(Long timeoutMs) {
        this.timeoutMs = timeoutMs;
    }

    private int total;
    private boolean eof;

    // Existing
    private Boolean success;    // null for eof
    private String error;       // human-friendly summary
    private ScreenshotResponse screenshot;

    // New (optional)
    private StepFailureReason reason;
    private String pageUrl;
    private String selectorTried;   // selector string (if any)
    private Integer x;              // coords fallback
    private Integer y;
    private String callLog;         // from Playwright error
    private String exceptionType;   // PlaywrightException / TimeoutError etc.
    private Long timeoutMs;         // if applicable
}
