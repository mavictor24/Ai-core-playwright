import React, { useCallback, useMemo, useRef, useState } from "react";

type ScreenshotResponse = { base64Png: string; width: number; height: number; deviceScaleFactor: number };
type Viewport = { width: number; height: number; deviceScaleFactor: number };
type Coords = { x: number; y: number };
type CreateSessionRequest = { url?: string | null; width?: number | null; height?: number | null; deviceScaleFactor?: number | null };
type StartResult = { sessionId: string; screenshot: ScreenshotResponse };

type Selector = { strategy: "id" | "testId" | "text" | "css" | "xpath" | "role"; value: string };
type StepType = "NAVIGATE" | "CLICK" | "TYPE" | "SCROLL" | "WAIT";
type HybridStep = {
    type: StepType; url?: string | null; coords?: Coords | null; text?: string | null; pressEnter?: boolean | null;
    deltaY?: number | null; waitUntil?: "networkidle" | "domcontentloaded" | "load" | null; waitAfterMs?: number | null;
    viewport: Viewport; timestamp: number; label?: string | null; selector?: Selector | null;
};
type Envelope = { version: string; startUrl?: string | null; steps: HybridStep[] };
type ElementRect = { x: number; y: number; width: number; height: number };
type ElementProbeResponse = {
    tag: string | null; type?: string | null; role?: string | null; selector?: string | null;
    placeholder?: string | null; labelText?: string | null; value?: string | null; href?: string | null;
    rect: ElementRect; attrs?: Record<string, string>; isTextControl?: boolean;
};
type ReplayReport = {
    total: number; executed: number; from: number; to: number;
    failedAt?: number | null; error?: string | null; finalScreenshot: ScreenshotResponse;
};
type StepByStepState = { index: number; total: number; startUrl?: string | null };
type StepByStepResult = {
    index: number; total: number; eof: boolean;
    success?: boolean | null; error?: string | null; screenshot: ScreenshotResponse;

    // new, optional
    reason?: "TIMEOUT" | "SELECTOR_NOT_FOUND" | "DETACHED_DURING_NAVIGATION" | "BLOCKED_BY_DIALOG" | "FRAME_OR_IFRAME_ISSUE" | "JS_ERROR" | "NETWORK_ERROR" | "PERMISSION_OR_DOWNLOAD_PROMPT" | "UNKNOWN";
    pageUrl?: string;
    selectorTried?: string;
    x?: number; y?: number;
    callLog?: string;
    exceptionType?: string;
    timeoutMs?: number;
};
async function fetchJSON<T>(url: string, init?: RequestInit): Promise<T> {
    const r = await fetch(url, { headers: { "Content-Type": "application/json" }, ...(init || {}) });
    if (!r.ok) throw new Error(`HTTP ${r.status}: ${await r.text()}`);
    return r.json();
}
const api = {
    start: (body: CreateSessionRequest) => fetchJSON<StartResult>("/api/hybrid/sessions", { method: "POST", body: JSON.stringify(body) }),
    screenshot: (id: string, fresh = false) => fetchJSON<ScreenshotResponse>(`/api/hybrid/sessions/${id}/screenshot?fresh=${fresh}`),
    probe: (id: string, coords: Coords) => fetchJSON<ElementProbeResponse>(`/api/hybrid/sessions/${id}/probe`, { method: "POST", body: JSON.stringify(coords) }),
    step: (id: string, step: HybridStep) => fetchJSON<ScreenshotResponse>(`/api/hybrid/sessions/${id}/steps`, { method: "POST", body: JSON.stringify(step) }),
    envelope: (id: string) => fetchJSON<Envelope>(`/api/hybrid/sessions/${id}/steps/envelope`),
    saveOnServer: (id: string, name: string) => fetchJSON<{ path: string }>(`/api/hybrid/sessions/${id}/steps/save?name=${encodeURIComponent(name)}`),
    skipReplay: (id: string, count?: number) =>
        fetchJSON<StepByStepResult>(`/api/hybrid/sessions/${id}/replay/skip${count ? `?count=${count}` : ""}`, { method: "POST" }),

    // Batch replay (old)
    replayFile: async (id: string, file: File, opts: { from?: number; to?: number; delayMs?: number; stopOnError?: boolean }) => {
        const fd = new FormData();
        fd.append("file", file);
        const params = new URLSearchParams();
        if (opts.from !== undefined) params.set("from", String(opts.from));
        if (opts.to !== undefined) params.set("to", String(opts.to));
        if (opts.delayMs !== undefined) params.set("delayMs", String(opts.delayMs));
        if (opts.stopOnError !== undefined) params.set("stopOnError", String(opts.stopOnError));
        const r = await fetch(`/api/hybrid/sessions/${id}/replay/file?${params}`, { method: "POST", body: fd });
        if (!r.ok) throw new Error(`HTTP ${r.status}: ${await r.text()}`);
        return r.json() as Promise<ReplayReport>;
    },

    // Step-by-step (new)
    loadReplayFile: async (id: string, file: File) => {
        const fd = new FormData(); fd.append("file", file);
        const r = await fetch(`/api/hybrid/sessions/${id}/replay/loadFile`, { method: "POST", body: fd });
        if (!r.ok) throw new Error(`HTTP ${r.status}: ${await r.text()}`);
        return r.json() as Promise<StepByStepState>;
    },
    resetReplay: (id: string) => fetchJSON<StepByStepState>(`/api/hybrid/sessions/${id}/replay/reset`, { method: "POST" }),
    statusReplay: (id: string) => fetchJSON<StepByStepState>(`/api/hybrid/sessions/${id}/replay/status`),
    nextReplay: (id: string) => fetchJSON<StepByStepResult>(`/api/hybrid/sessions/${id}/replay/next`, { method: "POST" }),
};

function preferSelectorFromProbe(p?: ElementProbeResponse | null): Selector | undefined {
    if (!p) return;
    const a = (p as any).attrs || {};
    const testId = a["data-testid"] || a["data-test-id"];
    // Prefer stable selectors; de-prioritize ADF ids with "::"
    if (testId) return { strategy: "testId", value: testId };
    if (p.role) return { strategy: "role", value: p.role };
    if (a["id"] && !a["id"].includes("::")) return { strategy: "id", value: a["id"] };
    if (p.selector) return { strategy: "css", value: p.selector };
}

// --- NEW: local UI state for typing with masking ---
type TypeDraft = { coords: Coords; selector?: Selector; text: string; pressEnter: boolean; mask: boolean } | null;

export default function HybridRemoteRunner() {
    const [url, setUrl] = useState("https://example.com");
    const [sessionId, setSessionId] = useState<string | null>(null);
    const [shot, setShot] = useState<ScreenshotResponse | null>(null);
    const [busy, setBusy] = useState(false);

    const [fileName, setFileName] = useState("recording");
    const [batchFile, setBatchFile] = useState<File | null>(null);

    const [delayMs, setDelayMs] = useState<number>(200);
    const [stopOnError, setStopOnError] = useState(true);

    // step-by-step
    const [stepFile, setStepFile] = useState<File | null>(null);
    const [sbState, setSbState] = useState<StepByStepState | null>(null);

    const imgRef = useRef<HTMLImageElement>(null);

    // --- NEW: typing panel state
    const [typeDraft, setTypeDraft] = useState<TypeDraft>(null);

    const viewport: Viewport | null = useMemo(
        () => shot && ({ width: shot.width, height: shot.height, deviceScaleFactor: shot.deviceScaleFactor }) || null,
        [shot]
    );

    const start = async () => {
        setBusy(true);
        try {
            const res = await api.start({ url, width: 1280, height: 800, deviceScaleFactor: 1 });
            setSessionId(res.sessionId);
            setShot(res.screenshot);
        } finally { setBusy(false); }
    };

    const fresh = async () => {
        if (!sessionId) return;
        setBusy(true);
        try { setShot(await api.screenshot(sessionId, true)); } finally { setBusy(false); }
    };

    const toCssCoords = useCallback((e: React.MouseEvent<HTMLImageElement>): Coords => {
        if (!shot || !imgRef.current) return { x: 0, y: 0 };
        const r = imgRef.current.getBoundingClientRect();
        const xCss = (e.clientX - r.left) * (shot.width / r.width);
        const yCss = (e.clientY - r.top) * (shot.height / r.height);
        return { x: Math.round(xCss), y: Math.round(yCss) };
    }, [shot]);

    const handleClick = async (e: React.MouseEvent<HTMLImageElement>) => {
        if (!sessionId || !shot || !viewport) return;
        const coords = toCssCoords(e);
        const action = window.prompt("Action? (click/type/scroll/wait)", "click");
        if (!action) return;

        if (action === "click") {
            const probe = await api.probe(sessionId, coords);
            const selector = preferSelectorFromProbe(probe);
            const step: HybridStep = { type: "CLICK", coords, selector, viewport, waitAfterMs: 300, timestamp: Date.now() };

            setBusy(true);
            try { setShot(await api.step(sessionId, step)); } finally { setBusy(false); }
            return;
        }

        if (action === "type") {
            const probe = await api.probe(sessionId, coords);
            const selector = preferSelectorFromProbe(probe);

            // open the side panel with mask checkbox (default: masked)
            setTypeDraft({ coords, selector, text: "", pressEnter: false, mask: true });
            return;
        }

        if (action === "scroll") {
            const delta = parseInt(window.prompt("deltaY (px):", "400") || "400", 10);
            const step: HybridStep = { type: "SCROLL", coords, deltaY: isNaN(delta) ? 400 : delta, viewport, waitAfterMs: 300, timestamp: Date.now() };

            setBusy(true);
            try { setShot(await api.step(sessionId, step)); } finally { setBusy(false); }
            return;
        }

        if (action === "wait") {
            const ms = parseInt(window.prompt("Wait (ms):", "1000") || "1000", 10);
            const step: HybridStep = { type: "WAIT", viewport, waitAfterMs: isNaN(ms) ? 1000 : ms, timestamp: Date.now() };

            setBusy(true);
            try { setShot(await api.step(sessionId, step)); } finally { setBusy(false); }
            return;
        }
    };

    // --- NEW: submit/cancel handlers for the typing panel
    const submitTypeDraft = async () => {
        if (!sessionId || !viewport || !typeDraft) return;
        const { coords, selector, text, pressEnter } = typeDraft;

        const step: HybridStep = {
            type: "TYPE",
            coords,
            selector,
            text,
            pressEnter,
            viewport,
            waitAfterMs: 300,
            timestamp: Date.now(),
        };

        setBusy(true);
        try {
            setShot(await api.step(sessionId, step));
            setTypeDraft(null);
        } finally {
            setBusy(false);
        }
    };

    const skipStep = async (count = 1) => {
        if (!sessionId || !sbState) return;
        setBusy(true);
        try {
            const r = await api.skipReplay(sessionId, count);
            setShot(r.screenshot);
            setSbState({ index: r.index, total: r.total, startUrl: sbState.startUrl });
            // Optional toast:
            if (r.error === "SKIPPED") console.log(`Skipped to step ${r.index + 1}/${r.total}`);
            if (r.eof) alert("You are at the last step.");
        } finally {
            setBusy(false);
        }
    };

    const cancelTypeDraft = () => setTypeDraft(null);

    // Download JSON
    const downloadJson = async () => {
        if (!sessionId) return;
        const env = await api.envelope(sessionId);
        const blob = new Blob([JSON.stringify(env, null, 2)], { type: "application/json" });
        const a = document.createElement("a");
        a.href = URL.createObjectURL(blob);
        a.download = (fileName?.trim() || "recording") + ".json";
        document.body.appendChild(a);
        a.click();
        a.remove();
    };

    const saveOnServer = async () => {
        if (!sessionId) return;
        const name = fileName?.trim() || "recording";
        const res = await api.saveOnServer(sessionId, name);
        alert(`Saved: ${res.path}`);
    };

    // Batch replay
    const doReplayBatch = async () => {
        if (!sessionId || !batchFile) return;
        setBusy(true);
        try {
            const r = await api.replayFile(sessionId, batchFile, { delayMs, stopOnError });
            setShot(r.finalScreenshot);
            alert(`Replayed ${r.executed}/${r.total}` + (r.failedAt != null ? `, failed at #${r.failedAt}` : ""));
        } finally { setBusy(false); }
    };

    // Step-by-step
    const loadStepByStep = async () => {
        if (!sessionId || !stepFile) return;
        setBusy(true);
        try {
            const st = await api.loadReplayFile(sessionId, stepFile);
            setSbState(st);
            // Tips: first "Next" will typically be the NAVIGATE step if the file starts with it
            alert(`Loaded. Steps: ${st.total}. Start URL: ${st.startUrl ?? "(in first NAVIGATE)"}.\nClick "Next Step" to begin.`);
        } finally { setBusy(false); }
    };

    const resetStepByStep = async () => {
        if (!sessionId) return;
        setBusy(true);
        try { setSbState(await api.resetReplay(sessionId)); } finally { setBusy(false); }
    };

    const nextStep = async () => {
        if (!sessionId) return;
        setBusy(true);
        try {
            const r = await api.nextReplay(sessionId);
            setShot(r.screenshot);
            setSbState({ index: r.index, total: r.total, startUrl: sbState?.startUrl });

            if (r.eof) {
                alert("End of steps.");
                return;
            }

            if (r.success === false) {
                const lines = [
                    `Step #${r.index + 1} failed`,
                    r.error ? `• ${r.error}` : undefined,
                    r.reason ? `• Reason: ${r.reason}` : undefined,
                    r.selectorTried ? `• Selector: ${r.selectorTried}` : undefined,
                    (r.x != null && r.y != null) ? `• Coords: (${r.x}, ${r.y})` : undefined,
                    r.pageUrl ? `• URL: ${r.pageUrl}` : undefined,
                    r.timeoutMs ? `• Timeout: ${r.timeoutMs}ms` : undefined,
                    r.exceptionType ? `• Exception: ${r.exceptionType}` : undefined,
                ].filter(Boolean);
                // Keep it simple; you can replace with a modal
                alert(lines.join("\n") + (r.callLog ? `\n\nCall log:\n${r.callLog}` : ""));

                // Suggestions (optional): Let user manually interact, then click Next again
                // You can also add buttons to "Retry" or "Skip" if you add endpoints:
                // - POST /replay/retry (same index), /replay/skip (index + 1)
            }
        } finally { setBusy(false); }
    };


    return (
        <div style={{ fontFamily: "system-ui, sans-serif", padding: 16, maxWidth: 980, margin: "0 auto" }}>
            <h2 style={{ marginBottom: 12 }}>Hybrid Recorder / Replayer</h2>

            <div style={{ display: "flex", gap: 8, alignItems: "center", marginBottom: 12 }}>
                <input value={url} onChange={(e) => setUrl(e.target.value)} placeholder="Start URL..." style={{ flex: 1, padding: 8 }} />
                <button onClick={start} disabled={busy} style={{ padding: "8px 12px" }}>{busy ? "Starting..." : "Start Session"}</button>
                <button onClick={fresh} disabled={!sessionId || busy} style={{ padding: "8px 12px" }}>Fresh Shot</button>
            </div>

            <div style={{ display: "flex", gap: 8, alignItems: "center", marginBottom: 12 }}>
                <input value={fileName} onChange={(e) => setFileName(e.target.value)} placeholder="recording file name" style={{ width: 220, padding: 8 }} />
                <button onClick={downloadJson} disabled={!sessionId || busy} style={{ padding: "8px 12px" }}>Download JSON</button>
                <button onClick={saveOnServer} disabled={!sessionId || busy} style={{ padding: "8px 12px" }}>Save on Server</button>
            </div>

            <div style={{ borderTop: "1px solid #eee", paddingTop: 12, marginTop: 12 }}>
                <h3 style={{ margin: 0, marginBottom: 8, fontSize: 16 }}>Step-by-step Replay (manual)</h3>
                <div style={{ display: "flex", gap: 12, alignItems: "center", marginBottom: 10 }}>
                    <input type="file" accept=".json,application/json" onChange={(e) => setStepFile(e.target.files?.[0] ?? null)} />
                    <button onClick={loadStepByStep} disabled={!sessionId || !stepFile || busy} style={{ padding: "8px 12px" }}>
                        {busy ? "Loading..." : "Load for Step-by-step"}
                    </button>
                    <button onClick={resetStepByStep} disabled={!sessionId || !sbState || busy} style={{ padding: "8px 12px" }}>Reset</button>
                    <button onClick={nextStep} disabled={!sessionId || !sbState || busy} style={{ padding: "8px 12px" }}>Next Step ▶</button>
                    <button onClick={() => skipStep(1)} disabled={!sessionId || !sbState || busy} style={{ padding: "8px 12px" }}>
                        Skip Step ⏭
                    </button>
                    <div style={{ fontSize: 12, color: "#444" }}>
                        {sbState ? <>Step: <b>{sbState.index < 0 ? 0 : sbState.index + 1}</b> / <b>{sbState.total}</b> {sbState.startUrl ? `| Start URL: ${sbState.startUrl}` : ""}</> : "Not loaded"}
                    </div>
                </div>
            </div>

            {shot ? (
                <div style={{ position: "relative" }}>
                    <div style={{ position: "relative", border: "1px solid #ddd", borderRadius: 8, overflow: "hidden" }}>
                        <img
                            ref={imgRef}
                            src={`data:image/png;base64,${shot.base64Png}`}
                            alt="remote"
                            style={{ width: "100%", display: "block", cursor: "crosshair" }}
                            onClick={handleClick}
                        />
                    </div>
                    <div style={{ marginTop: 8, fontSize: 12, color: "#555" }}>
                        Viewport: {shot.width}×{shot.height} @ dpr {shot.deviceScaleFactor}
                    </div>

                    {/* --- TYPE PANEL (with “Mask as password”) --- */}
                    {typeDraft && (
                        <div style={{
                            position: "fixed", right: 20, bottom: 20, width: 360,
                            background: "#fff", border: "1px solid #e5e7eb", borderRadius: 10, boxShadow: "0 10px 30px rgba(0,0,0,.12)",
                            padding: 14, zIndex: 50
                        }}>
                            <div style={{ fontWeight: 600, marginBottom: 8 }}>Type into element</div>

                            <div style={{ display: "flex", flexDirection: "column", gap: 8 }}>
                                <label style={{ fontSize: 12, color: "#444" }}>Text</label>
                                <input
                                    type={typeDraft.mask ? "password" : "text"}
                                    value={typeDraft.text}
                                    onChange={(e) => setTypeDraft({ ...typeDraft, text: e.target.value })}
                                    placeholder={typeDraft.mask ? "••••••••" : "Type here"}
                                    style={{ padding: "8px 10px", border: "1px solid #d1d5db", borderRadius: 8, outline: "none" }}
                                />

                                <label style={{ display: "flex", alignItems: "center", gap: 8, fontSize: 12, color: "#333" }}>
                                    <input
                                        type="checkbox"
                                        checked={typeDraft.mask}
                                        onChange={(e) => setTypeDraft({ ...typeDraft, mask: e.target.checked })}
                                    />
                                    Mask as password
                                </label>

                                <label style={{ display: "flex", alignItems: "center", gap: 8, fontSize: 12, color: "#333" }}>
                                    <input
                                        type="checkbox"
                                        checked={typeDraft.pressEnter}
                                        onChange={(e) => setTypeDraft({ ...typeDraft, pressEnter: e.target.checked })}
                                    />
                                    Press Enter after typing
                                </label>
                            </div>

                            <div style={{ display: "flex", gap: 8, justifyContent: "flex-end", marginTop: 12 }}>
                                <button onClick={cancelTypeDraft} style={{ padding: "8px 12px", border: "1px solid #e5e7eb", background: "#fff", borderRadius: 8 }}>
                                    Cancel
                                </button>
                                <button
                                    onClick={submitTypeDraft}
                                    disabled={busy || !typeDraft.text}
                                    style={{ padding: "8px 12px", background: "#2563eb", color: "#fff", borderRadius: 8, border: "none" }}
                                >
                                    {busy ? "Typing..." : "Type"}
                                </button>
                            </div>

                            <div style={{ marginTop: 8, fontSize: 11, color: "#6b7280" }}>
                                Masking hides the text in this UI only. The actual value is sent to the backend and recorded for replay.
                            </div>
                        </div>
                    )}
                </div>
            ) : (
                <div style={{ color: "#666", padding: 8 }}>No screenshot yet. Start a session above.</div>
            )}
        </div>
    );
}
