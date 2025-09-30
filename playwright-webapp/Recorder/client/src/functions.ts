import { runPixel } from "@semoss/sdk";
import { 
  type Step, 
  type ScreenshotResponse, 
  type VariableRecord, 
  type Probe, 
  type ProbeRect, 
  type CropArea, 
  type Coords, 
  type Viewport 
} from "./types";

export function pageRectToImageCss(rect: ProbeRect, imgEl: HTMLImageElement, shot: ScreenshotResponse) {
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

export function buildInputStyleFromProbe(p: Probe): React.CSSProperties {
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

export async function sendStep(
  step: Step, 
  sessionId: string | undefined, 
  insightId: string, 
  setShot: React.Dispatch<React.SetStateAction<ScreenshotResponse | undefined>>, 
  setSteps: React.Dispatch<React.SetStateAction<Step[]>>
) {
  if (!sessionId) return;

  let shouldStore = step.type == "TYPE" && step.storeValue;

  try {
    let pixel = `Step ( sessionId = "${sessionId}", shouldStore = ${shouldStore}, paramValues = [ ${JSON.stringify(step)} ] )`;
    const res = await runPixel(pixel, insightId);

    const { output } = res.pixelReturn[0];

    const data: ScreenshotResponse = output as ScreenshotResponse;
    setShot(data);
    setSteps(prev => [...prev, step]);
  } catch (error) {
    console.error("Error sending step:", error);
  }
}

export function imageToPageCoords(
  e: React.MouseEvent<HTMLImageElement, MouseEvent>,
  imgRef: React.RefObject<HTMLImageElement>,
  shot: ScreenshotResponse | undefined
): Coords {
  const img = imgRef.current!;
  const rect = img.getBoundingClientRect();
  const scaleX = shot!.width / rect.width;
  const scaleY = shot!.height / rect.height;

  const x = (e.clientX - rect.left) * scaleX;
  const y = (e.clientY - rect.top) * scaleY;

  return { x: Math.round(x), y: Math.round(y) };
}

export async function probeAt(
  pendingCoords: Coords | null,
  sessionId: string | undefined,
  insightId: string
): Promise<Probe | undefined> {
  if (!sessionId) return undefined;
  if (!pendingCoords) {
    alert("Invalid Coordinates");
    return undefined;
  }

  try {
    let pixel = `ProbeElement (sessionId = "${sessionId}" , coords = "${pendingCoords?.x}, ${pendingCoords?.y}");`
    const res = await runPixel(pixel, insightId);
    const { output } = res.pixelReturn[0] as { output: Probe };
    console.log(output)
    return output;
  } catch (error) {
    console.error("Error probing at coordinates:", error);
    return undefined;
  }
}

export async function replayFromFile(
  optionalName: string | undefined,
  sessionId: string | undefined,
  scriptName: string,
  insightId: string,
  setShot: React.Dispatch<React.SetStateAction<ScreenshotResponse | undefined>>,
  setLoading: React.Dispatch<React.SetStateAction<boolean>>
) {
  setLoading(true);
  try {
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
  } catch (err) {
    console.error("Error replaying from file:", err);
    alert("Error replaying from file");
  } finally {
    setLoading(false);
  }
}

export async function updatePlaywrightScript(
  currentDataParam: VariableRecord[] | undefined,
  updatedData: VariableRecord[],
  scriptName: string,
  insightId: string,
  replayFromFile: (name?: string) => void,
  setUpdatedData: React.Dispatch<React.SetStateAction<VariableRecord[]>>
) {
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

export async function saveSession(
  sessionId: string | undefined,
  title: string,
  description: string,
  scriptName: string,
  insightId: string
) {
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

export function normalizeShot(raw: any | undefined | null): ScreenshotResponse | undefined {
  if (!raw) return undefined;
  const base64 =
    raw.base64Png ?? raw.base64 ?? raw.imageBase64 ?? raw.pngBase64 ?? raw.data ?? "";
  const width = raw.width ?? raw.w ?? 1280;
  const height = raw.height ?? raw.h ?? 800;
  const dpr = raw.deviceScaleFactor ?? raw.dpr ?? 1;
  if (!base64 || typeof base64 !== "string") return undefined;
  return { base64Png: base64, width, height, deviceScaleFactor: dpr };
}

export async function fetchScreenshot(
  sessionId: string | undefined,
  insightId: string,
  setShot: React.Dispatch<React.SetStateAction<ScreenshotResponse | undefined>>,
  normalizeShot: (raw: any) => ScreenshotResponse | undefined
) {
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

export async function waitAndShot(
  sessionId: string | undefined,
  insightId: string,
  setShot: React.Dispatch<React.SetStateAction<ScreenshotResponse | undefined>>,
  setSteps: React.Dispatch<React.SetStateAction<Step[]>>,
  viewport: Viewport
) {
  if (!sessionId) return;
  const ms = Number(window.prompt("Wait how many ms?", "800")) || 800;
  const step: Step = { type: "WAIT", waitAfterMs: ms, viewport, timestamp: Date.now() };
  // This would need the sendStep function to be passed in or imported
  // await sendStep(step, sessionId, insightId, setShot, setSteps); // server will wait + return a fresh screenshot
}

export async function handleLLMAnalysis(
  visionPopup: {x: number; y: number; query: string; response: string | null; } | null,
  currentCropArea: CropArea | null,
  sessionId: string | undefined,
  insightId: string,
  callVisionAPI: (query: string, base64Image: string) => Promise<string>,
  setVisionPopup: React.Dispatch<React.SetStateAction<{x: number; y: number; query: string; response: string | null; } | null>>
) {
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

export function handleVisionPopup(
  cropArea: CropArea,
  shot: ScreenshotResponse | undefined,
  setCurrentCropArea: React.Dispatch<React.SetStateAction<CropArea | null>>,
  setVisionPopup: React.Dispatch<React.SetStateAction<{x: number; y: number; query: string; response: string | null; } | null>>
) { 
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

export async function callVisionAPI(query: string, base64Image: string): Promise<string> {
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