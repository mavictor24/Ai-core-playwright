import React, { useCallback, useMemo, useRef, useState } from "react";

type ScreenshotResponse = { base64Png: string; width: number; height: number; deviceScaleFactor: number };
type Viewport = { width: number; height: number; deviceScaleFactor: number };
type Coords = { x: number; y: number };
type CreateSessionRequest = { url?: string | null; width?: number | null; height?: number | null; deviceScaleFactor?: number | null };
type StartResult = { sessionId: string; screenshot: ScreenshotResponse };

type Selector = { strategy: "id" | "label" | "testId" | "placeholder" | "text" | "css" | "xpath" | "role"; value: string };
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
type StepByStepResult = { index: number; total: number; eof: boolean; success?: boolean | null; error?: string | null; screenshot: ScreenshotResponse };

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
  if (testId)         return { strategy: "testId", value: testId };
  if (p.labelText)    return { strategy: "label", value: p.labelText };
  if (p.placeholder)  return { strategy: "placeholder", value: p.placeholder };
  if (p.role)         return { strategy: "role", value: p.role };
  if (a["id"] && !a["id"].includes("::")) return { strategy: "id", value: a["id"] };
  if (p.selector)     return { strategy: "css", value: p.selector };
}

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

    let step: HybridStep | null = null;
    if (action === "click") {
      const probe = await api.probe(sessionId, coords);
      const selector = preferSelectorFromProbe(probe);
      step = { type: "CLICK", coords, selector, viewport, waitAfterMs: 300, timestamp: Date.now() };
    } else if (action === "type") {
      const text = window.prompt("Text to type:", "") || "";
      const pressEnter = window.confirm("Press Enter after typing?");
      const probe = await api.probe(sessionId, coords);
      const selector = preferSelectorFromProbe(probe);
      step = { type: "TYPE", coords, selector, text, pressEnter, viewport, waitAfterMs: 300, timestamp: Date.now() };
    } else if (action === "scroll") {
      const delta = parseInt(window.prompt("deltaY (px):", "400") || "400", 10);
      step = { type: "SCROLL", coords, deltaY: isNaN(delta) ? 400 : delta, viewport, waitAfterMs: 300, timestamp: Date.now() };
    } else if (action === "wait") {
      const ms = parseInt(window.prompt("Wait (ms):", "1000") || "1000", 10);
      step = { type: "WAIT", viewport, waitAfterMs: isNaN(ms) ? 1000 : ms, timestamp: Date.now() };
    }
    if (!step) return;

    setBusy(true);
    try { setShot(await api.step(sessionId, step)); } finally { setBusy(false); }
  };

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
      if (r.eof) alert("End of steps.");
      if (r.success === false && r.error) alert(`Step error: ${r.error}`);
    } finally { setBusy(false); }
  };

  return (
    <div style={{ fontFamily: "system-ui, sans-serif", padding: 16, maxWidth: 980, margin: "0 auto" }}>
      <h2 style={{ marginBottom: 12 }}>Hybrid Recorder / Replayer</h2>

      <div style={{ display: "flex", gap: 8, alignItems: "center", marginBottom: 12 }}>
        <input value={url} onChange={(e)=>setUrl(e.target.value)} placeholder="Start URL..." style={{ flex: 1, padding: 8 }} />
        <button onClick={start} disabled={busy} style={{ padding: "8px 12px" }}>{busy ? "Starting..." : "Start Session"}</button>
        <button onClick={fresh} disabled={!sessionId || busy} style={{ padding: "8px 12px" }}>Fresh Shot</button>
      </div>

      <div style={{ display: "flex", gap: 8, alignItems: "center", marginBottom: 12 }}>
        <input value={fileName} onChange={(e)=>setFileName(e.target.value)} placeholder="recording file name" style={{ width: 220, padding: 8 }} />
        <button onClick={downloadJson} disabled={!sessionId || busy} style={{ padding: "8px 12px" }}>Download JSON</button>
        <button onClick={saveOnServer} disabled={!sessionId || busy} style={{ padding: "8px 12px" }}>Save on Server</button>
      </div>

      <div style={{ borderTop: "1px solid #eee", paddingTop: 12, marginTop: 12 }}>
        <h3 style={{ margin: 0, marginBottom: 8, fontSize: 16 }}>Batch Replay (automatic)</h3>
        <div style={{ display: "flex", gap: 12, alignItems: "center", marginBottom: 10 }}>
          <input type="file" accept=".json,application/json" onChange={(e)=>setBatchFile(e.target.files?.[0] ?? null)} />
          <label style={{ fontSize: 12 }}>Delay (ms): <input type="number" value={delayMs} onChange={(e)=>setDelayMs(parseInt(e.target.value||"0",10)||0)} style={{ width: 80, marginLeft: 6 }} /></label>
          <label style={{ fontSize: 12, display: "flex", alignItems: "center", gap: 6 }}>
            <input type="checkbox" checked={stopOnError} onChange={(e)=>setStopOnError(e.target.checked)} />
            Stop on error
          </label>
          <button onClick={doReplayBatch} disabled={!sessionId || !batchFile || busy} style={{ padding: "8px 12px" }}>
            {busy ? "Replaying..." : "Replay File"}
          </button>
        </div>
      </div>

      <div style={{ borderTop: "1px solid #eee", paddingTop: 12, marginTop: 12 }}>
        <h3 style={{ margin: 0, marginBottom: 8, fontSize: 16 }}>Step-by-step Replay (manual)</h3>
        <div style={{ display: "flex", gap: 12, alignItems: "center", marginBottom: 10 }}>
          <input type="file" accept=".json,application/json" onChange={(e)=>setStepFile(e.target.files?.[0] ?? null)} />
          <button onClick={loadStepByStep} disabled={!sessionId || !stepFile || busy} style={{ padding: "8px 12px" }}>
            {busy ? "Loading..." : "Load for Step-by-step"}
          </button>
          <button onClick={resetStepByStep} disabled={!sessionId || !sbState || busy} style={{ padding: "8px 12px" }}>Reset</button>
          <button onClick={nextStep} disabled={!sessionId || !sbState || busy} style={{ padding: "8px 12px" }}>Next Step ▶</button>
          <div style={{ fontSize: 12, color: "#444" }}>
            {sbState ? <>Step: <b>{sbState.index < 0 ? 0 : sbState.index + 1}</b> / <b>{sbState.total}</b> {sbState.startUrl ? `| Start URL: ${sbState.startUrl}` : ""}</> : "Not loaded"}
          </div>
        </div>
      </div>

      {shot ? (
        <div>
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
        </div>
      ) : (
        <div style={{ color: "#666", padding: 8 }}>No screenshot yet. Start a session above.</div>
      )}
    </div>
  );
}
