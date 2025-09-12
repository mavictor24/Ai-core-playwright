// src/components/RemoteRunner.tsx
import React, { useEffect, useState } from "react";

/** ---------- Types shared with backend ---------- */
type SelectionResult = {
  label?: string | null;
  text: string;
  word: string;
  selector: string;
  tag: string;
  href?: string | null;
  timestamp: number;
};
type SelectionsResponse = { items: SelectionResult[] };

type ScreenshotResponse = {
  base64Png: string;
  width: number;
  height: number;
  deviceScaleFactor: number;
};

type Coords = { x: number; y: number };
type Viewport = { width: number; height: number; deviceScaleFactor: number };

type Step =
  | { type: "NAVIGATE"; url: string; waitUntil?: "networkidle" | "domcontentloaded" | "load"; viewport: Viewport; waitAfterMs?: number; timestamp: number; label?: string | null }
  | { type: "CLICK"; coords: Coords; viewport: Viewport; waitAfterMs?: number; timestamp: number; label?: string | null }
  | { type: "TYPE"; coords: Coords; text: string; label?: string | null; pressEnter?: boolean; viewport: Viewport; waitAfterMs?: number; timestamp: number }
  | { type: "SCROLL"; coords: Coords; deltaY?: number; viewport: Viewport; waitAfterMs?: number; timestamp: number; label?: string | null }
  | { type: "WAIT"; waitAfterMs: number; viewport: Viewport; timestamp: number; label?: string | null }
  | { type: "SELECT_TEXT"; coords: Coords; text?: string | null; viewport: Viewport; waitAfterMs?: number; timestamp: number; label?: string | null };

type RecordingMeta = {
  id?: string;
  title?: string | null;
  description?: string | null;
  createdAt?: number | null; // appears when loaded/saved from file
  updatedAt?: number | null;
};

type StepsEnvelope = { version: "1.0"; meta?: RecordingMeta | null; steps: Step[] };
type ReplayStatus = { running: boolean; index: number; total: number; current?: string | null; error?: string | null };

// Review peek payload (mirror of backend suggestion)
type ReviewPeekResponse = {
  index: number;
  total: number;
  current: Step;
  pageChunk: Step[];           // steps from index until next checkpoint; includes TYPEs to edit
  screenshot: ScreenshotResponse;
  url: string;
};

/** ---------- UI helper types ---------- */
type EditableInput = { index: number; label: string; value: string }; // absolute step index + editable value

/** ---------- Config ---------- */
const API = "http://localhost:8080/api/remote"; // adjust if needed

export default function RemoteRunner() {
  /** Session + runtime */
  const [sessionId, setSessionId] = useState<string>();
  const [shot, setShot] = useState<ScreenshotResponse>();
  const [url, setUrl] = useState("https://example.com");

  /** Steps & envelopes */
  const [steps, setSteps] = useState<Step[]>([]);
  const [meta, setMeta] = useState<RecordingMeta | null>(null);
  const [editingTitle, setEditingTitle] = useState("");
  const [editingDesc, setEditingDesc] = useState("");

  /** Selection storage */
  const [selections, setSelections] = useState<SelectionResult[]>([]);
  const [mode, setMode] = useState<"click" | "select">("click"); // click vs SELECT_TEXT when clicking screenshot

  /** Review mode state */
  const [review, setReview] = useState<ReviewPeekResponse | null>(null);
  const [inputs, setInputs] = useState<EditableInput[]>([]); // TYPE inputs for current review page
  const [recordingMode, setRecordingMode] = useState<"RECORD" | "REVIEW">("RECORD");

  /** Toolbar + saving */
  const [scriptName, setScriptName] = useState("script-1");

  /** Live screenshot polling (optional for RECORD mode) */
  const [live, setLive] = useState(false);
  const [intervalMs, setIntervalMs] = useState(1000);

  /** Viewport derived from last shot */
  const viewport: Viewport = {
    width: shot?.width ?? 1280,
    height: shot?.height ?? 800,
    deviceScaleFactor: shot?.deviceScaleFactor ?? 1,
  };

  /** ---------- Helpers ---------- */
  function normalizeShot(raw: any | undefined | null): ScreenshotResponse | undefined {
    if (!raw) return undefined;
    const base64 =
      raw.base64Png ?? raw.base64 ?? raw.imageBase64 ?? raw.pngBase64 ?? raw.data ?? "";
    const width = raw.width ?? raw.w ?? 1280;
    const height = raw.height ?? raw.h ?? 800;
    const dpr = raw.deviceScaleFactor ?? raw.dpr ?? 1;
    if (!base64 || typeof base64 !== "string") return undefined;
    return { base64Png: base64, width, height, deviceScaleFactor: dpr };
  }

  function imageToPageCoords(
    e: React.MouseEvent<HTMLImageElement, MouseEvent>,
    targetShot: ScreenshotResponse | undefined = shot
  ): Coords {
    if (!targetShot) return { x: 0, y: 0 };
    const img = e.currentTarget;
    const rect = img.getBoundingClientRect();
    const scaleX = targetShot.width / rect.width;
    const scaleY = targetShot.height / rect.height;
    const x = (e.clientX - rect.left) * scaleX;
    const y = (e.clientY - rect.top) * scaleY;
    return { x: Math.round(x), y: Math.round(y) };
  }

  function buildInputsFrom(chunk: Step[], baseIndex: number): EditableInput[] {
    return chunk
      .map((st, i) =>
        st.type === "TYPE"
          ? { index: baseIndex + i, label: st.label ?? `input-${baseIndex + i}`, value: st.text }
          : null
      )
      .filter((x): x is EditableInput => !!x);
  }

  function applyInputsTo(stepsArr: Step[], edits: EditableInput[]): Step[] {
    const map = new Map(edits.map((e) => [e.index, e]));
    return stepsArr.map((st, i) => {
      const e = map.get(i);
      if (!e || st.type !== "TYPE") return st;
      return { ...st, label: e.label, text: e.value } as Step;
    });
  }

  /** ---------- Session ---------- */
  async function createSession() {
    const res = await fetch(`${API}/session`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ url, width: 1280, height: 800, deviceScaleFactor: 1 }),
    });
    if (!res.ok) {
      alert("Failed to create session");
      return;
    }
    const data = await res.json();

    setSessionId(data.sessionId);
    // meta for fresh session (no createdAt yet)
    setMeta({ id: data.sessionId, title: "", description: "", createdAt: null, updatedAt: null });
    setEditingTitle("");
    setEditingDesc("");

    const snap = normalizeShot(data.firstShot) ?? undefined;
    if (snap) setShot(snap);

    // seed first NAVIGATE so replay/record history aligns
    setSteps([
      {
        type: "NAVIGATE",
        url,
        waitUntil: "networkidle",
        viewport,
        timestamp: Date.now(),
      } as Step,
    ]);
    setRecordingMode("RECORD");
    setReview(null);
  }

  async function fetchScreenshot() {
    if (!sessionId) return;
    const res = await fetch(`${API}/${sessionId}/screenshot`);
    if (!res.ok) return;
    const data = await res.json();
    const snap = normalizeShot(data);
    if (snap) setShot(snap);
  }

  /** Live polling for RECORD mode only (optional). */
  useEffect(() => {
    if (!sessionId || !live || recordingMode !== "RECORD") return;
    let cancelled = false;
    const tick = async () => {
      if (cancelled) return;
      try {
        await fetchScreenshot();
      } finally {
        if (!cancelled && live) setTimeout(tick, intervalMs);
      }
    };
    tick();
    return () => {
      cancelled = true;
    };
  }, [sessionId, live, intervalMs, recordingMode]);

  /** ---------- Recording actions (old flow) ---------- */
  async function sendStep(step: Step) {
    if (!sessionId) return;
    const res = await fetch(`${API}/${sessionId}/step`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ step }),
    });
    if (!res.ok) {
      alert("Step failed");
      return;
    }
    const data = await res.json();
    const snap = normalizeShot(data);
    if (snap) setShot(snap);
    setSteps((prev) => [...prev, step]);
  }

  async function waitAndShot() {
    if (!sessionId) return;
    const ms = Number(window.prompt("Wait how many ms?", "800")) || 800;
    const step: Step = { type: "WAIT", waitAfterMs: ms, viewport, timestamp: Date.now() };
    await sendStep(step);
  }

  async function handleRecordClick(e: React.MouseEvent<HTMLImageElement>) {
    if (!shot) return;
    const coords = imageToPageCoords(e);
    const modifierSelecting = e.altKey || e.shiftKey;
    const isSelect = mode === "select" || modifierSelecting;

    if (isSelect) {
      const label = window.prompt("Label for this selection? (optional)", "") || null;
      const step: Step = {
        type: "SELECT_TEXT",
        coords,
        text: label,
        viewport,
        waitAfterMs: 0,
        timestamp: Date.now(),
      };
      await sendStep(step);
      await getSelections();
      return;
    }

    const action = window.prompt("Action? (click/type/scroll)", "click");
    if (!action) return;

    if (action === "click") {
      await sendStep({ type: "CLICK", coords, viewport, waitAfterMs: 300, timestamp: Date.now() });
    } else if (action === "type") {
      const text = window.prompt("Text to type:", "") ?? "";
      const label = window.prompt("Optional label for this input (e.g., username, orderId):", "") || null;
      const pressEnter = window.confirm("Press Enter after typing?");
      await sendStep({
        type: "TYPE",
        coords,
        text,
        label,
        pressEnter,
        viewport,
        waitAfterMs: 300,
        timestamp: Date.now(),
      } as Step);
    } else if (action === "scroll") {
      await sendStep({
        type: "SCROLL",
        coords,
        deltaY: 400,
        viewport,
        waitAfterMs: 300,
        timestamp: Date.now(),
      });
    }
  }

  /** ---------- Save / Load (all-in-one) ---------- */
  // Save: update session meta → save steps to file → patch file meta (so createdAt/updatedAt live in file)
  async function saveAllToFile() {
    if (!sessionId) return;
    const name =
      window.prompt("Save as (name or filename.json):", scriptName)?.trim() || scriptName;
    setScriptName(name);

    // 1) Update session meta
    await fetch(`${API}/${sessionId}/meta`, {
      method: "PATCH",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ title: editingTitle, description: editingDesc }),
    });

    // 2) Save current server-side history (env) to file
    const res = await fetch(`${API}/${sessionId}/save?name=${encodeURIComponent(name)}`, {
      method: "POST",
    });
    if (!res.ok) {
      alert("Save failed");
      return;
    }

    // 3) Stamp title/desc into the saved file and let server set createdAt/updatedAt
    const r2 = await fetch(`${API}/recordings/meta?name=${encodeURIComponent(name)}`, {
      method: "PATCH",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ title: editingTitle, description: editingDesc }),
    });
    if (!r2.ok) {
      alert("Saved steps, but failed to update file meta");
      return;
    }
    const m = await r2.json();
    setMeta(m);
    alert("Saved all (steps + meta).");
  }

  async function openSessionAt(urlToOpen: string) {
    const res = await fetch(`${API}/session`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ url: urlToOpen || "about:blank", width: 1280, height: 800, deviceScaleFactor: 1 }),
    });
    if (!res.ok) {
      alert("Failed to open session for loaded file");
      return;
    }
    const data = await res.json();
    setSessionId(data.sessionId);

    // normalize and show first screenshot right away
    const snap = normalizeShot(data.firstShot);
    if (snap) setShot(snap);
  }

  // Load: read file → populate steps + meta → show meta box (createdAt appears)
  async function loadRecordingFromFile() {
    const name = window.prompt("Recording name (or filename.json) in 'recordings':", scriptName)?.trim() || scriptName;
    const res = await fetch(`${API}/recordings/get?name=${encodeURIComponent(name)}`);
    if (!res.ok) { alert("Failed to load recording"); return; }

    const env: StepsEnvelope = await res.json();

    // 2.1 Put steps + meta into state
    const loadedSteps = env.steps || [];
    setSteps(loadedSteps);

    const m = env.meta ?? ({ title: "", description: "", createdAt: null, updatedAt: null } as RecordingMeta);
    setMeta(m);
    setEditingTitle(m.title ?? "");
    setEditingDesc(m.description ?? "");
    setScriptName(name);

    // 2.2 Figure out which URL to open
    const firstNav = loadedSteps.find(s => s.type === "NAVIGATE") as Extract<Step, { type: "NAVIGATE" }> | undefined;
    const urlToOpen = firstNav?.url || url;      // fall back to current url box if no NAVIGATE
    setUrl(urlToOpen || "about:blank");

    // 2.3 Ensure a session exists and is showing something
    if (!sessionId) {
      await openSessionAt(urlToOpen || "about:blank");
    } else {
      // If a session exists already, you can optionally navigate it to the file URL:
      // (doing it via review init/reset is enough—so this is optional)
      // await sendStep({ type: "NAVIGATE", url: urlToOpen || "about:blank", waitUntil: "networkidle", viewport, timestamp: Date.now() } as Step);
    }

    // 2.4 Switch to REVIEW and initialize the wizard with these steps
    setRecordingMode("REVIEW");
    // Use the exact steps you just loaded; send them to backend review plan
    const payload: StepsEnvelope = { version: "1.0", meta: m, steps: loadedSteps };
    const init = await fetch(`${API}/${sessionId ?? ""}/review/init?resetContext=true`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ steps: payload }),
    });

    // If sessionId was just created in openSessionAt(), ensure it's available before calling review APIs
    if (!init.ok) {
      // If sessionId wasn’t set in time due to React state batching, wait a tick and retry
      await new Promise(r => setTimeout(r, 50));
      await fetch(`${API}/${sessionId!}/review/init?resetContext=true`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ steps: payload }),
      });
    }

    // 2.5 Get the first peek (this returns a screenshot)
    await reviewPeek(); // sets `review`, `shot`, and page inputs
  }


  /** ---------- Selections ---------- */
  async function getSelections() {
    if (!sessionId) return;
    const res = await fetch(`${API}/${sessionId}/selections`);
    if (!res.ok) return;
    const data: SelectionsResponse = await res.json();
    setSelections(data.items || []);
  }
  async function clearSelections() {
    if (!sessionId) return;
    const ok = confirm("Clear all selections for this session?");
    if (!ok) return;
    await fetch(`${API}/${sessionId}/selections`, { method: "DELETE" });
    setSelections([]);
  }

  /** ---------- Review mode (wizard) ---------- */
  async function startReview(resetContext = true) {
    if (!sessionId) return;
    // Make sure the plan = current steps
    const envelope: StepsEnvelope = { version: "1.0", meta, steps };
    const r = await fetch(
      `${API}/${sessionId}/review/init?resetContext=${resetContext ? "true" : "false"}`,
      {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ steps: envelope }),
      }
    );
    if (!r.ok) {
      alert("Failed to start review");
      return;
    }
    await reviewPeek();
    setRecordingMode("REVIEW");
  }

  async function reviewPeek() {
    if (!sessionId) return;
    const r = await fetch(`${API}/${sessionId}/review/peek`);
    if (!r.ok) return;
    const data: ReviewPeekResponse = await r.json();
    setReview(data);
    setShot(data.screenshot);
    setInputs(buildInputsFrom(data.pageChunk, data.index));
  }

  async function reviewApply(mode: "SINGLE" | "UNTIL_NAV") {
    if (!sessionId || !review) return;

    // Build edits map: absoluteIndex -> new value
    const edits: Record<number, string> = {};
    for (const e of inputs) edits[e.index] = e.value;

    const r = await fetch(`${API}/${sessionId}/review/apply?mode=${mode}`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(edits),
    });
    if (!r.ok) {
      alert("Apply failed");
      return;
    }
    const next: ReviewPeekResponse = await r.json();
    setReview(next);
    setShot(next.screenshot);
    setInputs(buildInputsFrom(next.pageChunk, next.index));
  }

  async function reviewSkip() {
    if (!sessionId) return;
    const r = await fetch(`${API}/${sessionId}/review/skip`, { method: "POST" });
    if (!r.ok) return;
    await reviewPeek();
  }

  // Insert a fresh step at the current index (e.g., user clicked new place)
  async function reviewInsertStep(st: Step, atOffset = 0) {
    if (!sessionId || review == null) return;
    const at = review.index + atOffset; // insert at current or after current
    const r = await fetch(`${API}/${sessionId}/review/insert?at=${at}`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(st),
    });
    if (!r.ok) {
      alert("Insert failed");
      return;
    }
    await reviewPeek();
  }

  // Clicking the screenshot in REVIEW mode → offer INSERT
  async function handleReviewClick(e: React.MouseEvent<HTMLImageElement>) {
    if (!shot) return;
    const coords = imageToPageCoords(e);
    const action = window.prompt("Insert step? (click/type/scroll/select)", "click");
    if (!action) return;

    if (action === "click") {
      await reviewInsertStep({
        type: "CLICK",
        coords,
        viewport,
        waitAfterMs: 300,
        timestamp: Date.now(),
      });
    } else if (action === "type") {
      const text = window.prompt("Text to type:", "") ?? "";
      const label = window.prompt("Optional label:", "") || null;
      const pressEnter = window.confirm("Press Enter after typing?");
      await reviewInsertStep({
        type: "TYPE",
        coords,
        text,
        label,
        pressEnter,
        viewport,
        waitAfterMs: 300,
        timestamp: Date.now(),
      } as Step);
    } else if (action === "scroll") {
      await reviewInsertStep({
        type: "SCROLL",
        coords,
        deltaY: 400,
        viewport,
        waitAfterMs: 300,
        timestamp: Date.now(),
      });
    } else if (action === "select") {
      const label = window.prompt("Label for selection (optional):", "") || null;
      await reviewInsertStep({
        type: "SELECT_TEXT",
        coords,
        text: label,
        viewport,
        waitAfterMs: 0,
        timestamp: Date.now(),
      });
    }
  }

  /** ---------- UI ---------- */
  const shotSrc = shot?.base64Png ? `data:image/png;base64,${shot.base64Png}` : undefined;

  return (
    <div style={{ padding: 16 }}>
      <h2>Remote Playwright Runner</h2>

      {/* Meta box (hidden until session exists or a file is loaded) */}
      {(sessionId || meta) && (
        <div style={{ margin: "12px 0", padding: 12, border: "1px solid #ddd", borderRadius: 8 }}>
          <h4>Recording Details</h4>
          <div style={{ display: "grid", gridTemplateColumns: "120px 1fr", gap: 8, alignItems: "center" }}>
            <div>Title</div>
            <input
              value={editingTitle}
              onChange={(e) => setEditingTitle(e.target.value)}
              placeholder="Short title (optional)"
            />

            <div>Description</div>
            <textarea
              value={editingDesc}
              onChange={(e) => setEditingDesc(e.target.value)}
              rows={3}
              style={{ width: "100%" }}
              placeholder="What is this recording about?"
            />

            {/* Show created/updated only if present (i.e., from file) */}
            {meta?.createdAt ? (
              <>
                <div>Created</div>
                <div>{meta.createdAt ? new Date(meta.createdAt).toLocaleString() : "-"}</div>
                <div>Updated</div>
                <div>{meta.updatedAt ? new Date(meta.updatedAt).toLocaleString() : "-"}</div>
              </>
            ) : null}
          </div>
        </div>
      )}

      {/* Toolbar */}
      <div style={{ display: "flex", gap: 8, marginBottom: 8, flexWrap: "wrap", alignItems: "center" }}>
        <input value={url} onChange={(e) => setUrl(e.target.value)} style={{ width: 420 }} placeholder="https://..." />
        <button onClick={createSession}>Open</button>

        {/* Save / Load all-in-one */}
        <button onClick={saveAllToFile} disabled={!sessionId}>Save All (steps + meta)</button>
        <button onClick={loadRecordingFromFile}>Load From File</button>

        {/* Mode switch */}
        <span style={{ marginLeft: 12 }}>Mode:</span>
        <select
          value={recordingMode}
          onChange={(e) => setRecordingMode(e.target.value as any)}
          disabled={!sessionId && !shot}
        >
          <option value="RECORD">Record</option>
          <option value="REVIEW">Review</option>
        </select>

        {/* Record actions */}
        {recordingMode === "RECORD" && (
          <>
            <button onClick={waitAndShot} disabled={!sessionId}>Wait (ms) + Shot</button>
            <button onClick={() => setMode((m) => (m === "click" ? "select" : "click"))} disabled={!sessionId}>
              {mode === "select" ? "Selecting… (click image)" : "Select Text Mode"}
            </button>
            <button onClick={getSelections} disabled={!sessionId}>Get Selections</button>
            <button onClick={clearSelections} disabled={!sessionId || selections.length === 0}>
              Clear Selections
            </button>
            <label style={{ marginLeft: 8 }}>
              Live:&nbsp;
              <input
                type="checkbox"
                checked={live}
                onChange={(e) => setLive(e.target.checked)}
                disabled={!sessionId}
              />
            </label>
            <input
              type="number"
              min={250}
              step={250}
              value={intervalMs}
              onChange={(e) => setIntervalMs(Math.max(250, Number(e.target.value) || 1000))}
              style={{ width: 90 }}
            />
            <span>ms</span>
          </>
        )}

        {/* Review actions */}
        {recordingMode === "REVIEW" && (
          <>
            <button onClick={() => startReview(true)} disabled={!sessionId}>Start Review (reset)</button>
            <button onClick={() => startReview(false)} disabled={!sessionId}>Start Review (keep page)</button>
            <button onClick={() => reviewApply("SINGLE")} disabled={!review}>Run This Step</button>
            <button onClick={() => reviewApply("UNTIL_NAV")} disabled={!review}>Run Until Next Page</button>
            <button onClick={reviewSkip} disabled={!review}>Skip</button>
          </>
        )}

        <span style={{ marginLeft: "auto" }}>Steps: {steps.length}</span>
      </div>

      {/* Screenshot & click handler changes with mode */}
      {shot && (
        <>
          <img
            onClick={recordingMode === "RECORD" ? handleRecordClick : handleReviewClick}
            src={shotSrc}
            alt="remote"
            style={{
              border: "1px solid #ccc",
              maxWidth: "100%",
              cursor: recordingMode === "RECORD" ? (mode === "select" ? "text" : "crosshair") : "copy",
            }}
          />

          {/* In REVIEW, show the form for inputs of the current pageChunk */}
          {recordingMode === "REVIEW" && review && (
            <div style={{ marginTop: 12, padding: 12, border: "1px solid #ddd", borderRadius: 8 }}>
              <div style={{ marginBottom: 8 }}>
                <strong>Step {review.index + 1} / {review.total}</strong> &nbsp;
                <span style={{ opacity: 0.7 }}>{review.url}</span>
              </div>
              <h4>Upcoming Inputs on this page</h4>
              {inputs.length === 0 ? (
                <div style={{ opacity: 0.7 }}>No TYPE steps in this chunk.</div>
              ) : (
                <div style={{ display: "grid", gridTemplateColumns: "120px 1fr 1fr", gap: 8, alignItems: "center" }}>
                  <div style={{ fontWeight: 600 }}>Idx</div>
                  <div style={{ fontWeight: 600 }}>Label</div>
                  <div style={{ fontWeight: 600 }}>Value</div>
                  {inputs.map((it) => (
                    <React.Fragment key={it.index}>
                      <div>#{it.index}</div>
                      <input
                        value={it.label}
                        onChange={(e) =>
                          setInputs((cur) =>
                            cur.map((c) => (c.index === it.index ? { ...c, label: e.target.value } : c))
                          )
                        }
                      />
                      <input
                        value={it.value}
                        onChange={(e) =>
                          setInputs((cur) =>
                            cur.map((c) => (c.index === it.index ? { ...c, value: e.target.value } : c))
                          )
                        }
                      />
                    </React.Fragment>
                  ))}
                </div>
              )}
              <div style={{ marginTop: 10, display: "flex", gap: 8 }}>
                <button onClick={() => reviewApply("SINGLE")}>Run This Step</button>
                <button onClick={() => reviewApply("UNTIL_NAV")}>Run Until Next Page</button>
                <button onClick={reviewSkip}>Skip</button>
              </div>
            </div>
          )}

          {/* Selections view (RECORD mode) */}
          {recordingMode === "RECORD" && selections.length > 0 && (
            <div style={{ marginTop: 12 }}>
              <h4>Selections ({selections.length})</h4>
              <div style={{ maxHeight: 220, overflow: "auto", border: "1px solid #ddd", padding: 8 }}>
                {selections.map((s, i) => (
                  <div key={i} style={{ padding: "6px 0", borderBottom: "1px dashed #eee" }}>
                    <div><strong>Label:</strong> {s.label ?? "-"}</div>
                    <div><strong>Word:</strong> {s.word || "-"}</div>
                    <div><strong>Text:</strong> {s.text || "-"}</div>
                    <div>
                      <strong>Tag:</strong> {s.tag}{" "}
                      {s.href ? (
                        <a href={s.href} target="_blank" rel="noreferrer">
                          ({s.href})
                        </a>
                      ) : null}
                    </div>
                    <div>
                      <strong>Selector:</strong> <code>{s.selector}</code>
                    </div>
                    <div style={{ opacity: 0.7, fontSize: 12 }}>
                      {new Date(s.timestamp).toLocaleString()}
                    </div>
                  </div>
                ))}
              </div>
            </div>
          )}
        </>
      )}
    </div>
  );
}
