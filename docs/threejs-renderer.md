# Three.js chess renderer

`threejs-renderer/` is the reusable npm package for the chessboard scene. Compose Wasm consumes the package source directly as a resource, so there is no checked-in generated copy. The package declares its public contract in `src/chess3d-three-renderer.d.ts`. Import `createChess3DRenderer()` to create an isolated renderer; it does not attach a singleton to `window`.

The host owns the canvas, WebGL context, render scheduling, and destination framebuffer. Call `init(canvas, context, width, height)` with the current backing-store pixel dimensions, then push `setScene` and `setCamera` changes. Call `renderInto(framebuffer)` only while the host render target is active, or `render()` to draw to the caller-owned canvas default framebuffer. `resize` updates the drawing buffer and Three.js passes without changing the canvas's CSS size. `dispose` releases the instance and is terminal.

The Compose Wasm adapter uses the `rememberWebGLRenderTarget` framebuffer (Compose Multiplatform 1.13). Its target follows the Compose layout's pixel dimensions, with `ThreeJsRendererConfig.resolutionScale` controlling the texture resolution and a 2048-pixel ceiling per dimension. `quality` selects the balanced postprocessing chain or the lower-cost direct render path. Context loss pauses drawing; context restoration resets Three.js state and requests a new Compose frame.

Do not add `requestAnimationFrame` loops to the renderer. Kotlin's animation driver remains the source of scene updates, and Compose schedules actual draws. RN Web can import the published package and provide its own canvas/context/framebuffer integration. Native RN mobile rendering remains on Filament.
