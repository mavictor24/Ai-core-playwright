package com.MCP.playwright.dtos;

public record ElementMetrics(
        int offsetWidth,  int offsetHeight,
        int clientWidth,  int clientHeight,
        int scrollWidth,  int scrollHeight
) {}