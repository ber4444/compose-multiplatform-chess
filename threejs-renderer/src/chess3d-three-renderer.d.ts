/**
 * Render profile. Every profile tone-maps (ACES) and encodes sRGB through an OutputPass.
 * - 'balanced': half-float target, 4x MSAA, bloom and SMAA (the Android reference look).
 * - 'performance': 8-bit target with MSAA, no bloom or SMAA.
 * - 'minimal': 8-bit target without MSAA.
 * The renderer lowers the requested profile when the context cannot support it, and steps down
 * once more at runtime if the first frames of a profile raise GL errors.
 */
export type Chess3DQuality = 'balanced' | 'performance' | 'minimal'

/** Asset file names or URLs, resolved against assetBaseUrl. */
export interface Chess3DAssets {
  /** Draco-compressed board and pieces. Default 'chess.glb'. */
  glb?: string
  /** Equirect HDR used as the only light source. Default 'papermill_ibl.hdr'. */
  ibl?: string
  /** Equirect HDR shown as the backdrop; loaded after the board is ready. Default 'papermill_skybox.hdr'. */
  skybox?: string
}

/** Options for an independent chessboard renderer instance. */
export interface Chess3DRendererOptions {
  /** Requested profile; default 'balanced'. */
  quality?: Chess3DQuality
  /** Base URL for the asset names. Default: document.baseURI. */
  assetBaseUrl?: string | URL
  /** Override individual asset names or URLs. */
  assets?: Chess3DAssets
  /**
   * Folder holding the Draco decoder (draco_decoder.js / .wasm). Default: the three@0.169.0 copy
   * on jsDelivr. Pass a local folder for offline hosts such as Electron.
   */
  dracoDecoderPath?: string
  /**
   * Called when the renderer needs a frame the host did not ask for: the skybox arrived, the
   * context was restored, or the profile stepped down. The host schedules the frame.
   */
  onInvalidate?: () => void
  /** Called after the browser restores the caller-owned WebGL context (before onInvalidate). */
  onContextRestored?: () => void
  /** Called with the new capabilities after a runtime profile step-down. */
  onProfileChange?: (capabilities: Chess3DCapabilities) => void
  /** Download progress for each asset. total is 0 when the server sends no length. */
  onProgress?: (event: { stage: 'glb' | 'ibl' | 'skybox'; loaded: number; total: number }) => void
  /** Called when init() fails, with the error it also logs. */
  onError?: (error: unknown) => void
}

export interface Chess3DCapabilities {
  webgl2: boolean
  maxTextureSize: number
  colorBufferHalfFloat: boolean
  maxSamples: number
  /** Active profile, or null before init(). */
  profile: Chess3DQuality | null
  /** True when bloom or SMAA is active. */
  postprocessing: boolean
  /** The profile that was requested or running before a downgrade, if any. */
  downgradedFrom: Chess3DQuality | null
  downgradeReasons: string[]
}

/**
 * Instance API. The host owns the canvas, context, render loop, and final framebuffer.
 * After renderInto() returns, the context is in WebGL's default state except that FRAMEBUFFER is
 * bound to the framebuffer that was passed in. Texture-unit bindings are not restored.
 */
export interface Chess3DRenderer {
  readonly ready: boolean
  readonly contextLost: boolean
  /** Version of the Board3DScene.encode() string format this renderer reads. */
  readonly sceneContractVersion: number
  /** Last init or rendering failure, if any. */
  readonly lastError: string | null
  readonly capabilities: Chess3DCapabilities
  /**
   * Initialize with the host's canvas, existing WebGL2 context, and pixel dimensions.
   * Resolves false on failure (see lastError). May be called once per instance; a second call is
   * ignored and resolves false. Only queries the context and loads assets: the first render builds
   * the GPU resources, so a host sharing the context sees GL state change only inside its frames.
   */
  init(canvas: HTMLCanvasElement | OffscreenCanvas, context: WebGL2RenderingContext, width: number, height: number): Promise<boolean>
  /** Set compact Board3DScene.encode() data (scene contract v1). Identical strings are skipped. */
  setScene(scene: string): void
  /**
   * Position the camera. fov is the landscape vertical FOV in degrees; in portrait (aspect < 1)
   * it is widened to hold a 60° horizontal FOV, matching the Kotlin tap-picking math.
   */
  setCamera(
    px: number, py: number, pz: number,
    tx: number, ty: number, tz: number,
    ux: number, uy: number, uz: number,
    fov: number, aspect: number,
  ): void
  /** Resize the drawing size in pixels; leaves the caller's canvas and CSS size untouched. */
  resize(width: number, height: number): void
  /** Draw into a host-owned framebuffer (null = the canvas). Does not schedule another frame. */
  renderInto(framebuffer: WebGLFramebuffer | null): void
  /** Draw into the canvas default framebuffer. Does not schedule a frame. */
  render(): void
  /** Release this instance's GPU and scene resources. Safe to call more than once. */
  dispose(): void
}

/** Create an isolated renderer instance; no window global is installed. */
export function createChess3DRenderer(options?: Chess3DRendererOptions): Chess3DRenderer

export const SCENE_CONTRACT_VERSION: number
export const DEFAULT_ASSETS: Readonly<Required<Chess3DAssets>>
export const DEFAULT_DRACO_DECODER_PATH: string

export interface ParsedScene {
  pieces: { kind: number; color: number; x: number; y: number; z: number; rotationYDegrees: number }[]
  highlights: { x: number; y: number; z: number; tone: number }[]
  /** Malformed records that were skipped. */
  rejected: number
}
/** Parse a scene contract v1 string. Never throws. */
export function parseScene(encoded: string): ParsedScene
/** Build a scene contract v1 string from JS (for hosts that do not run the Kotlin encoder). */
export function encodeScene(scene: Pick<ParsedScene, 'pieces'> & Partial<Pick<ParsedScene, 'highlights'>>): string
/** Vertical FOV after the portrait widening rule. Idempotent. */
export function effectiveFovYDegrees(fovYDegrees: number, aspect: number): number
