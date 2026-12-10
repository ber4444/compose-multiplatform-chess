/** Options for an independent chessboard renderer instance. */
export interface Chess3DRendererOptions {
  /** 'balanced' enables the postprocessing chain; 'performance' skips it. */
  quality?: 'performance' | 'balanced'
  /** Called after the browser restores the caller-owned WebGL context. */
  onContextRestored?: () => void
}

/** Instance API. The host owns the canvas, context, render loop, and final framebuffer. */
export interface Chess3DRenderer {
  readonly ready: boolean
  readonly contextLost: boolean
  readonly capabilities: {
    webgl2: boolean
    maxTextureSize: number
    postprocessing: boolean
  }
  /** Initialize with the host's canvas, existing context, and actual pixel dimensions. */
  init(canvas: HTMLCanvasElement, context: WebGLRenderingContext, width: number, height: number): Promise<boolean>
  /** Set compact Board3DScene.encode() data. */
  setScene(scene: string): void
  setCamera(
    px: number, py: number, pz: number,
    tx: number, ty: number, tz: number,
    ux: number, uy: number, uz: number,
    fov: number, aspect: number,
  ): void
  /** Resize the drawing buffer in pixels; leaves the caller's CSS size untouched. */
  resize(width: number, height: number): void
  /** Draw into a host-owned framebuffer. Does not schedule another frame. */
  renderInto(framebuffer: WebGLFramebuffer | null): void
  /** Draw into the caller-owned canvas default framebuffer. Does not schedule a frame. */
  render(): void
  /** Release this instance's GPU and scene resources. The instance cannot be reused. */
  dispose(): void
}

/** Create an isolated renderer instance; no window global is installed. */
export function createChess3DRenderer(options?: Chess3DRendererOptions): Chess3DRenderer
