import React, { useRef, useState, type JSX } from "react";
import { runPixel } from "@semoss/sdk";
import {
  Mouse as MouseIcon,
  ArrowUpward as ArrowUpIcon,
  ArrowDownward as ArrowDownIcon,
  AccessTime as AccessTimeIcon,
  Sync as SyncIcon,
  CropFree as CropIcon, 
} from "@mui/icons-material";
import { CircularProgress, TextField, FormControlLabel, Checkbox, Button } from "@mui/material";
import { IconButton } from "@mui/material";
import { Check, Close } from "@mui/icons-material";
import Draggable from "react-draggable";
import ReactCrop, { type Crop } from 'react-image-crop';
import 'react-image-crop/dist/ReactCrop.css';
import './RemoteRunner.css';
import { StyledButton, StyledPrimaryButton, StyledDangerButton } from './StyledButtons';
import { type Mode, type Coords, type CropArea, type Probe, type ProbeRect, type RemoteRunnerProps, type ScreenshotResponse, type VariableRecord, type Viewport, type Step } from "../types";
export default function RemoteRunner({ sessionId, insightId }: RemoteRunnerProps)  {

  const [loading, setLoading] = useState(false);
  const [title, setTitle] = useState("");
  const [description, setDescription] = useState("");
  const [shot, setShot] = useState<ScreenshotResponse>();
  const [url, setUrl] = useState("https://example.com");
  const [steps, setSteps] = useState<Step[]>([]);
  const imgRef = useRef<HTMLImageElement>(null);
  const [showData, setShowData] = React.useState(false);
  const [editedData, setEditedData] = React.useState<VariableRecord[]>([]);
  const [updatedData, setUpdatedData] = React.useState<VariableRecord[]>([]);
  const [scriptName] = useState("script-1");
  const [overlay, setOverlay] = useState<{
    kind: "input" | "confirm";
    probe: Probe;
    // fields for the inline editor
    draftValue?: string;
    draftLabel?: string | null;
  } | null>(null);
  const [crop, setCrop] = useState<Crop>();
 // const { actions } = useInsight();
 const [visionPopup, setVisionPopup] = useState<{x: number; y: number; query: string; response: string | null; } | null>(null);
 const [currentCropArea, setCurrentCropArea] = useState<CropArea | null>(null);
 const [mode, setMode] = useState<Mode>("click");

  const viewport: Viewport = {
    width: shot?.width ?? 1280,
    height: shot?.height ?? 800,
    deviceScaleFactor: shot?.deviceScaleFactor ?? 1,
  };

  async function sendStep(step: Step) {
    if (!sessionId) return;

    let shouldStore = step.type == "TYPE" && step.storeValue;

    setLoading(true);
    try {
      let pixel = `Step ( sessionId = "${sessionId}", shouldStore = ${shouldStore}, paramValues = [ ${JSON.stringify(step)} ] )`;
      const res = await runPixel(pixel, insightId);

      const { output } = res.pixelReturn[0];

      const data: ScreenshotResponse = output as ScreenshotResponse;
      setShot(data);
      setSteps(prev => [...prev, step]);
    } finally {
      setLoading(false);
    }
  }

  function imageToPageCoords(e: React.MouseEvent<HTMLImageElement, MouseEvent>): Coords {
    const img = imgRef.current!;
    const rect = img.getBoundingClientRect();
    const scaleX = shot!.width / rect.width;
    const scaleY = shot!.height / rect.height;

    const x = (e.clientX - rect.left) * scaleX;
    const y = (e.clientY - rect.top) * scaleY;

    return { x: Math.round(x), y: Math.round(y) };
  }

  async function probeAt(pendingCoords: Coords | null) {
    if (!sessionId) return ;
    if (!pendingCoords) alert("Invalid Coordinates");

    let pixel = `ProbeElement (sessionId = "${sessionId}" , coords = "${pendingCoords?.x}, ${pendingCoords?.y}");`
    const res = await runPixel(pixel, insightId);
    const { output } = res.pixelReturn[0] as { output: Probe };
    console.log(output)
    return output;

  }

  function Overlay({
    ol,
    shot,
    onCancel,
    onSubmit,
    imgRef,
  }: {
    ol: NonNullable<typeof overlay>;
    shot: ScreenshotResponse;
    onCancel: () => void;
    onSubmit: (value?: string, label?: string | null) => void;
    imgRef: React.RefObject<HTMLImageElement | null>; // 👈 fix here
  }) {
    const imgEl = imgRef.current;
    if (!imgEl) return null;
  
    const { probe } = ol;
    const box = pageRectToImageCss(probe.rect, imgEl, shot);
  
    // Wrapper strictly matches the element’s (scaled) rect
    const wrapperStyle: React.CSSProperties = {
      position: "absolute",
      left: box.left,
      top: box.top,
      width: Math.max(box.width, 120),
      height: Math.max(box.height, 16),
      zIndex: 1000,
      // Transparent wrapper; let the inner control carry the visual style
      background: "transparent",
      pointerEvents: "auto"
    };
  
    // Build inner control style from computed CSS
    const controlStyle = buildInputStyleFromProbe(probe);
  
    // Placeholder styling via dynamic class
    const placeholderClass = React.useMemo(
      () => `ph-${Math.random().toString(36).slice(2)}`,
      []
    );
    const ph = probe.placeholderStyle || {};
    const placeholderCss = `
      .${placeholderClass}::placeholder {
        ${ph.color ? `color: ${ph.color} !important;` : ""}
        ${ph.opacity ? `opacity: ${ph.opacity} !important;` : ""}
        ${ph.fontStyle ? `font-style: ${ph.fontStyle} !important;` : ""}
        ${ph.fontWeight ? `font-weight: ${ph.fontWeight} !important;` : ""}
        ${ph.fontSize ? `font-size: ${ph.fontSize} !important;` : ""}
        ${ph.fontFamily ? `font-family: ${ph.fontFamily} !important;` : ""}
        ${ph.letterSpacing ? `letter-spacing: ${ph.letterSpacing} !important;` : ""}
      }
    `;
  
    if (ol.kind === "input") {
      // Decide input vs textarea
      const isTextarea = probe.tag === "textarea";
      const commonProps = {
        autoFocus: true,
        className: placeholderClass,
        placeholder: probe.placeholder ?? "",
        defaultValue: ol.draftValue ?? probe.value ?? "",
        onKeyDown: (e: React.KeyboardEvent<HTMLInputElement | HTMLTextAreaElement>) => {
          if (e.key === "Enter" && !isTextarea) {
            onSubmit((e.target as HTMLInputElement | HTMLTextAreaElement).value, ol.draftLabel ?? null);
          }
          if (e.key === "Escape") onCancel();
        },
        onChange: (e: React.ChangeEvent<HTMLInputElement | HTMLTextAreaElement>) => {
          ol.draftValue = e.target.value;
        },
        style: controlStyle,
      } as const;
  
      return (
        <div style={wrapperStyle}>
          {/* placeholder CSS injector */}
          <style dangerouslySetInnerHTML={{ __html: placeholderCss }} />
          {isTextarea ? (
            <textarea {...commonProps} />
          ) : (
            <input {...commonProps} type={probe.type ?? "text"} />
          )}
           <div className="input-controls-container">
            <input
              className="input-label-field"
              placeholder="Optional label (e.g., username)"
              defaultValue={ol.draftLabel ?? probe.labelText ?? ""}
              onChange={(e) => (ol.draftLabel = e.target.value)}
            />


            {!(probe.type === "password" || probe.type === "email") && (
              <FormControlLabel
                control={
                  <Checkbox
                    defaultChecked
                    onChange={(e) => {
                      (ol as any).draftStoreValue = e.target.checked;
                    }}
                  />
                }
                label="Store Value"
                title="Store Value"
                sx={{
                  "& .MuiFormControlLabel-label": {
                    fontSize: "0.7rem", 
                  },
                }}
              />
            )}

            <IconButton
              size="small"
              onClick={() =>
                handleOverlaySubmit(ol.draftValue ?? probe.value ?? "", ol.draftLabel ?? probe.labelText ?? null)
              }
              color="success"
            >
              <Check fontSize="small" />
            </IconButton>

            <IconButton size="small" onClick={handleOverlayCancel} color="error">
              <Close fontSize="small" />
            </IconButton>
          </div>
        </div>
      );
    }
  
    // Confirm click overlay (unchanged)
    return (
      <div style={{
        position: "absolute",
        left: box.left,
        top: Math.max(0, box.top - 8),
        width: 160,
        zIndex: 1000,
        background: "white",
        border: "1px solid #ddd",
        borderRadius: 8,
        padding: 8,
        boxShadow: "0 6px 16px rgba(0,0,0,0.2)"
      }}>
        <div style={{ marginBottom: 6 }}>Click this?</div>
        <div className="title-overlay">
          <button onClick={() => handleOverlaySubmit(undefined, ol.draftLabel ?? null)}>✔ Yes</button>
          <button onClick={handleOverlayCancel}>✖ No</button>
        </div>
        <input
          className="input-overlay"
          placeholder="Optional label"
          defaultValue={ol.draftLabel ?? ""}
          onChange={(e) => (ol.draftLabel = e.target.value)}
        />

      </div>
    );
  }

  function pageRectToImageCss(rect: ProbeRect, imgEl: HTMLImageElement, shot: ScreenshotResponse) {
    const ib = imgEl.getBoundingClientRect();
    const sx = ib.width / shot.width;
    const sy = ib.height / shot.height;
    return {
      left: rect.x * sx,
      top: rect.y * sy,
      width: rect.width * sx,
      height: rect.height * sy
    };
  }

  function buildInputStyleFromProbe(p: Probe): React.CSSProperties {
    const s = p.styles || {};
    // Keep values as strings (e.g., "12px", "rgb(...)")
    const st: React.CSSProperties = {
      // box model
      boxSizing: (s.boxSizing as any) || "border-box",
      paddingTop: s.paddingTop, paddingRight: s.paddingRight,
      paddingBottom: s.paddingBottom, paddingLeft: s.paddingLeft,
  
      borderTopWidth: s.borderTopWidth, borderRightWidth: s.borderRightWidth,
      borderBottomWidth: s.borderBottomWidth, borderLeftWidth: s.borderLeftWidth,
      borderTopStyle: s.borderTopStyle as any, borderRightStyle: s.borderRightStyle as any,
      borderBottomStyle: s.borderBottomStyle as any, borderLeftStyle: s.borderLeftStyle as any,
      borderTopColor: s.borderTopColor, borderRightColor: s.borderRightColor,
      borderBottomColor: s.borderBottomColor, borderLeftColor: s.borderLeftColor,
  
      borderTopLeftRadius: s.borderTopLeftRadius, borderTopRightRadius: s.borderTopRightRadius,
      borderBottomRightRadius: s.borderBottomRightRadius, borderBottomLeftRadius: s.borderBottomLeftRadius,
  
      // visual
      color: s.color,
      backgroundColor: s.backgroundColor,
      backgroundImage: s.backgroundImage,      // often 'none'
      backgroundClip: s.backgroundClip as any, // e.g., 'padding-box'
      outlineWidth: s.outlineWidth,
      outlineStyle: s.outlineStyle as any,
      outlineColor: s.outlineColor,
      outlineOffset: s.outlineOffset,
      boxShadow: s.boxShadow,
      textShadow: s.textShadow,
  
      // typography
      fontFamily: s.fontFamily,
      fontSize: s.fontSize,
      fontWeight: s.fontWeight as any,
      fontStyle: s.fontStyle as any,
      fontStretch: s.fontStretch as any,
      fontVariant: s.fontVariant as any,
      lineHeight: s.lineHeight,
      letterSpacing: s.letterSpacing,
      textAlign: s.textAlign as any,
      textTransform: s.textTransform as any,
      textDecorationLine: s.textDecorationLine as any,
      textDecorationStyle: s.textDecorationStyle as any,
      textDecorationColor: s.textDecorationColor,
  
      // caret & overflow
      // (caretColor works on inputs/textareas)
      caretColor: s.caretColor as any,
      overflow: s.overflow as any,
      overflowX: s.overflowX as any,
      overflowY: s.overflowY as any,
  
      // ensure it fills the overlay box
      width: "100%",
      height: "100%",
    };
  
    // Safety defaults for tiny targets
    if (!st.paddingTop) st.paddingTop = "6px";
    if (!st.paddingBottom) st.paddingBottom = "6px";
    if (!st.paddingLeft) st.paddingLeft = "8px";
    if (!st.paddingRight) st.paddingRight = "8px";
  
    // If the element has zero border style/width, ensure something predictable
    // (Otherwise browsers may treat undefined as medium)
    if (!s.borderTopStyle && !s.borderTopWidth) {
      st.border = "1px solid rgba(0,0,0,0.15)";
    }
  
    return st;
  }


  async function handleClick(e: React.MouseEvent<HTMLImageElement, MouseEvent>) {
    if (!shot) return;
    const coords = imageToPageCoords(e);
    const p = await probeAt(coords);
    if (!p) return;

    const isTextField =
        
        (p.tag === "input" && p.type && !["button","submit","checkbox","radio","file"].includes(p.type)) ||
        p.tag === "textarea" ||
        p.contentEditable;

      if (isTextField) {
        setOverlay({ kind: "input", probe: p, draftValue: p.value ?? "", draftLabel: p.labelText ?? "" });
      } else if (p.tag === "a" && p.href && p.href.startsWith("http")) {
        await sendStep({
          type: "NAVIGATE",
          viewport,
          waitAfterMs: 300,
          timestamp: Date.now(),
          url: p.href
        });
      } else {
        await sendStep({
          type: "CLICK",
          coords,
          viewport,
          waitAfterMs: 300,
          timestamp: Date.now()});
      }
  }


  async function replayFromFile(optionalName?: string) {
    setLoading(true);
    try{
    const name =
      optionalName ||
      window.prompt("Replay file (name in 'recordings' or absolute path):", scriptName) ||
      scriptName;

    let pixel = `ReplayFromFile ( sessionId = "${sessionId}", paramValues = [ { "name": "${name}" } ] )`;
    const res = await runPixel(pixel, insightId);
    const { output } = res.pixelReturn[0] as { output: any };

    if (output && typeof output === "object" && output.base64Png) {
      setShot(output as ScreenshotResponse);
    } else {
      console.error("Invalid response structure:", output);
      alert("Error: Invalid response from replayFile endpoint");
    }
  } finally {
    setLoading(false);
  }
}

  async function updatePlaywrightScript(currentDataParam?: VariableRecord[]) {
    const currentData = currentDataParam ?? updatedData;
    if (!currentData || Object.keys(currentData).length === 0) {
      alert("No variables provided!");
      return;
    }

    const newName = window.prompt("Enter the new file name:", scriptName) || scriptName;

    let Variables = Object.entries(currentData)
      .map(([k, v]) => `{ "${k}": "${v}" }`)
      .join(", ");
    
    let metadataVariables = Object.entries(currentData)
    .filter(([k]) => k === "title" || k === "description")
    .map(([k, v]) => `{ "${k}": "${v}" }`)
    .join(",");

    if (metadataVariables) {
      const patchPixel = `PatchFileMeta(name="${scriptName}", paramValues=[${metadataVariables}])`;
      await runPixel(patchPixel, insightId);
    }
    const updatePixel = `UpdatePlaywrightScriptVariables(Script="${scriptName}", Variables=[${Variables}], OutputScript="${newName}")`;
    try {
      const updateRes = await runPixel(updatePixel, insightId);
      const { output } = updateRes.pixelReturn[0] as { output: string };
      replayFromFile(output);
    } catch (err) {
      console.error("Failed to update script:", err);
      alert("Error updating script");
    }
  }

  async function saveSession() {
    if (!sessionId) return;
  
    if (!title.trim()) {
      alert("Please enter a title before saving the session.");
      return;
    }
  
    const today = new Date().toISOString().split("T")[0];
    const name = title ? `${title}-${today}`: `${scriptName}`;
    try {
      const pixel = `SaveAll(
        sessionId="${sessionId}",
        name="${name}",
        title="${title}",
        description="${description}"
      );`;
  
      console.log("Running pixel:", pixel);
      const res = await runPixel(pixel, insightId);
      console.log("SaveAll success:", res.pixelReturn[0].output);
      alert("Session saved successfully!");
    } catch (err) {
      console.error("Error saving session:", err);
      alert("Failed to save session");
    }
  }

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

  async function fetchScreenshot() {
    if (!sessionId) return;
    try {
      let pixel = `Screenshot ( sessionId = "${sessionId}" )`;
      const res = await runPixel(pixel, insightId);
      const { output } = res.pixelReturn[0];
      const snap = normalizeShot(output);
      if (snap) setShot(snap);
    } catch (err) {
      console.error("fetchScreenshot error:", err);
    }
  }

  async function waitAndShot() {
    if (!sessionId) return;
    const ms = Number(window.prompt("Wait how many ms?", "800")) || 800;
    const step: Step = { type: "WAIT", waitAfterMs: ms, viewport, timestamp: Date.now() };
    await sendStep(step); // server will wait + return a fresh screenshot
  }

  const waitAndShotWrapper = () => {
    waitAndShot();
  };

  const fetchScreenshotWrapper = () => {
    fetchScreenshot();
  };

  const handleToolbarButtonClick = async (m: string) => {
    if (m === "scroll-up") {
      if (!shot) return;
      await sendStep({
        type: "SCROLL",
        coords: { x: 0, y: 0 },
        deltaY: -400,
        viewport,
        waitAfterMs: 300,
        timestamp: Date.now(),
      });
    } else if (m === "scroll-down") {
      if (!shot) return;
      await sendStep({
        type: "SCROLL",
        coords: { x: 0, y: 0 },
        deltaY: 400,
        viewport,
        waitAfterMs: 300,
        timestamp: Date.now(),
      });
    } else if (m == "delay") {
      await waitAndShotWrapper();
    } else if (m == "fetch-screenshot") {
      await fetchScreenshotWrapper();
    } else if (m === "cancel") {
      setMode("click");
    } else if (m == "crop") {
      setMode("crop");
    } else {
      setMode(m as Mode);
    }
  };

  const handleOverlaySubmit = async (value: string | undefined, label: string | null | undefined) => {
    const { probe } = overlay!;
    const draftStoreValue = (overlay as any).draftStoreValue ?? true;
    const coords = {
      x: Math.round(probe.rect.x + probe.rect.width / 2),
      y: Math.round(probe.rect.y + probe.rect.height / 2)
    };

    if (overlay!.kind === "input") {
      await sendStep({
        type: "TYPE",
        coords,
        text: value ?? "" ,
        label: label ?? null,
        pressEnter: false,
        isPassword: probe.type === "password",
        storeValue: probe.type == "password" || probe.type == "email" ? false : draftStoreValue,   
        viewport,
        waitAfterMs: 300,
        timestamp: Date.now()
      } as Step);
    } else {
      await sendStep({
        type: "CLICK",
        coords,
        viewport,
        waitAfterMs: 300,
        timestamp: Date.now()
      } as Step);
    }
    setOverlay(null);
  };

  const handleOverlayCancel = () => {
    setOverlay(null);
  };

  const handleImageLoad = () => {
    setLoading(false);
  };

  const handleVisionPopupChange = (e: React.ChangeEvent<HTMLInputElement | HTMLTextAreaElement>) => {
    setVisionPopup({ ...visionPopup!, query: e.target.value });
  };

  async function handleLLMAnalysis() {
    if (!visionPopup || !visionPopup.query.trim() || !currentCropArea) return;
  
    try {
      const cropPixel = `Screenshot(
        sessionId="${sessionId}", 
        paramValues=[{
          "startX": ${currentCropArea.startX}, 
          "startY": ${currentCropArea.startY}, 
          "endX": ${currentCropArea.endX}, 
          "endY": ${currentCropArea.endY}
        }]
      )`;
  
      const cropRes = await runPixel(cropPixel, insightId);
      const croppedImage = cropRes.pixelReturn[0].output as ScreenshotResponse;
      console.log("Cropped image obtained for vision analysis.");
      console.log(croppedImage);
      const resp = await callVisionAPI(visionPopup.query, croppedImage.base64Png);
  
      setVisionPopup({ ...visionPopup, response: resp });
    } catch (err) {
      console.error("Vision analysis error:", err);
      alert("Error: " + err);
    }
  }

  function handleVisionPopup(cropArea: CropArea) { 
    const dialogX = Math.min(cropArea.endX + 20, (shot?.width ?? 800) - 300);
    const dialogY = cropArea.startY;
    console.log(cropArea)
    console.log()
    setCurrentCropArea(cropArea);
    
    setVisionPopup({
      x: dialogX, 
      y: dialogY,  
      query: "Describe what you see",
      response: null,
    });
  }
 

  async function callVisionAPI(query: string, base64Image: string): Promise<string> {
    const AUTH_TOKEN = import.meta.env.VITE_AUTH_KEY;
    const ENGINE_ID = "4acbe913-df40-4ac0-b28a-daa5ad91b172";
    
    const expression = `Vision(engine="${ENGINE_ID}", command = "${query}", image="data:image/png;base64,${base64Image}")`;
    
    const encodedExpression = encodeURIComponent(expression);
    
    const requestBody = `expression=${encodedExpression}`;
    
    const response = await fetch("https://workshop.cfg.deloitte.com/Monolith/api/engine/runPixel", {
      method: "POST",
      headers: {
        "authorization": `Basic ${AUTH_TOKEN}`,
        "content-type": "application/x-www-form-urlencoded",
      },
      body: requestBody
    });
    
    if (!response.ok) {
      throw new Error(`API call failed: ${response.status}`);
    }
    
    const result = await response.json();
    
    return result.pixelReturn[0].output.response || "No response received";
  }

  return (
    <div className="remote-runner-container">
      <div
        className="toolbar"
      >
        {([
          { m: "click", icon: <MouseIcon />, label: "Click" },
          { m: "scroll-up", icon: <ArrowUpIcon />, label: "Scroll Up" },
          { m: "scroll-down", icon: <ArrowDownIcon />, label: "Scroll Down" },
          { m: "delay", icon: <AccessTimeIcon />, label: "Delay" },
          { m: "fetch-screenshot", icon: <SyncIcon />, label: "Refresh" },
          { m: "crop", icon: <CropIcon />, label: "Add Context" }

        ] as { m: string; icon: JSX.Element; label: string }[]).map(({ m, icon, label }) => {
          const active = mode === m;

          return (
            <button
              key={m}
              onClick={async () => await handleToolbarButtonClick(m)}
              title={label}
              aria-pressed={active}
              className={`toolbar-button ${active ? 'active' : ''}`}
              onMouseEnter={(e) => {
                (e.currentTarget as HTMLButtonElement).style.borderRadius = "12px";
              }}
              onMouseLeave={(e) => {
                (e.currentTarget as HTMLButtonElement).style.borderRadius = "50%";
              }}
            >
              {icon}
            </button>
          );
        })}
      </div>


      <h2>Playwright Recorder App</h2>
      <div className="url-input-container">
        <input
          value={url}
          onChange={(e) => setUrl(e.target.value)}
          className="url-input"
          placeholder="Enter URL"
        />
        <button onClick={() => sendStep({ type: "NAVIGATE", url: url, waitAfterMs: 100, viewport, timestamp: Date.now() })}>Open</button>
        <button onClick={saveSession} disabled={!sessionId}>
          Save
        </button>
        <span>Steps: {steps.length}</span>
        {mode === "crop" && <span className="crop-mode-indicator">
          Drag to select crop area
        </span>}
      </div>
      {!shot && loading && (
        <div className="screenshot-placeholder">
          {loading && <CircularProgress />}
        </div>
      )}

      {shot && (
        <>
          <div className={`screenshot-container ${!shot.width ? 'full-width' : ''}`}>
            <div className="form-field">
              <TextField
                label="Title"
                value={title}
                required
                fullWidth
                onChange={(e) => setTitle(e.target.value)}
              />
            </div>

            <div className="form-field">
              <TextField
                label="Description"
                value={description}
                fullWidth
                multiline
                rows={2}
                onChange={(e) => setDescription(e.target.value)}
              />
            </div>
          </div>

          <div className="screenshot-wrapper">
            {mode === "crop" ? (
              <ReactCrop
                crop={crop}
                onChange={(c: Crop) => setCrop(c)}
                onComplete={(c: Crop) => {
                  if (c.width && c.height) {
                    const cropArea: CropArea = {
                      startX: c.x,
                      startY: c.y,
                      endX: c.x + c.width,
                      endY: c.y + c.height,
                    };
                    handleVisionPopup(cropArea);
                    //setMode("click");
                    //setCrop(undefined);
                  }
                }}
                aspect={undefined}
              >
                <img
                  ref={imgRef}
                  src={`data:image/png;base64,${shot.base64Png}`}
                  alt="remote"
                  className="screenshot-image"
                  onLoad={handleImageLoad}
                />
              </ReactCrop>
            ) : (
              <img
                ref={imgRef}
                onClick={handleClick}
                src={`data:image/png;base64,${shot.base64Png}`}
                alt="remote"
                className={`screenshot-image ${mode === "scroll" ? 'scroll-mode' : ''}`}
                onLoad={handleImageLoad}
              />
            )}

            {/* // float slightly above click */}

            {overlay && shot && (
              <>
                {console.log(Overlay)}
                <Overlay
                  ol={overlay}
                  shot={shot}
                   imgRef={imgRef}
                  onCancel={handleOverlayCancel}
                  onSubmit={handleOverlaySubmit}
                />

              </>
            )}

            {loading && (
              <div
                className="loading-overlay"
              >
                <CircularProgress color="inherit" />
              </div>
            )}
          {visionPopup && (
            <Draggable>
              <div style={{
                position: "absolute",
                top: visionPopup.y,
                left: visionPopup.x,
              }} className="vision-popup">
                {!visionPopup.response ? (
                  <>
                    <TextField
                      label="Ask about this area"
                      size="small"
                      fullWidth
                      value={visionPopup.query}
                      onChange={handleVisionPopupChange}
                    />
                    <StyledPrimaryButton
                      onClick={handleLLMAnalysis}
                      fullWidth
                    >
                      Submit
                    </StyledPrimaryButton>
                  </>
                ) : (
                  <>
                    <div className="vision-response">
                      {visionPopup.response}
                    </div>
                    <div className="vision-popup-buttons">
                      <StyledButton onClick={() => {
                        setVisionPopup(null);
                        setCurrentCropArea(null);
                        setMode("click");
                        setCrop(undefined);
                      }}>
                        Close
                      </StyledButton>
                      <StyledPrimaryButton onClick={() => {
                        setVisionPopup(null);
                        setCurrentCropArea(null);
                        setMode("click");
                        setCrop(undefined);
                      }}>
                        Add to Context
                      </StyledPrimaryButton>
                      <StyledDangerButton onClick={async () => {
                        setVisionPopup({ ...visionPopup, response: null });
                      }}>
                        Retry
                      </StyledDangerButton>
                    </div>
                  </>
                )}
              </div>
            </Draggable>
          )}
          </div>
        </>
      )}

      {showData && (
        <div className="variables-editor">
          <h4>Edit Replay Variables </h4>

          {editedData.length === 0 ? (
            <div>No variables found.</div>
          ) : (
            <table className="variables-table">
              <thead>
                <tr>
                  <th>Label</th>
                  <th>Value</th>
                </tr>
              </thead>
              <tbody>
                {editedData.map((obj) => (
                  <tr key={obj.label}>
                    <td>{obj.label}</td>
                    <td>
                      <input
                        type={obj.isPassword ? "password" : "text"} 
                        value={obj.text}
                        onChange={(e) => {
                          const newValue = e.target.value;
                          setEditedData((cur) => 
                            cur.map(item => item.label === obj.label ? { ...item, text: newValue } : item)
                          );
                          setUpdatedData((cur) => 
                            cur.map(item => item.label === obj.label ? { ...item, text: newValue } : item)
                          );
                        }}
                      />
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}

          <div className="editor-buttons">
            <button
              onClick={async () => {
                await updatePlaywrightScript(updatedData);
                setShowData(false);
              }}
            >
              Execute 
            </button>
            <button onClick={() => setShowData(false)}>Cancel</button>
          </div>
        </div>
      )}

    </div>
  );
}

