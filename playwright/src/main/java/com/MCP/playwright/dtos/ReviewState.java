package com.MCP.playwright.dtos;

public class ReviewState {
    public StepsEnvelope plan; // immutable source of truth
    public int index;          // 0-based
    public boolean running;    // not necessary, but handy
    public String currentUrl;
    public int total() { return plan.steps().size(); }
}
