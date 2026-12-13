# Three.js chess renderer

`threejs-renderer/` is the reusable npm package for the chessboard scene, published as `@ber4444/chess-three-renderer`. Compose Wasm serves the package source directly as a resource, so there is no checked-in generated copy. The public contract is `src/chess3d-three-renderer.d.ts`. `createChess3DRenderer()` returns an isolated instance; nothing is attached to `window`.

## Ownership

| Owner | Owns |
| --- | --- |
| Host (Compose, RN Web, Electron) | The canvas and its size, the WebGL2 context, the destination framebuffer, frame scheduling |
| Renderer instance | Its scene, its offscreen render targets, every GPU resource it creates, its asset requests |

- The renderer never calls `requestAnimationFrame` and never writes `canvas.width`/`canvas.height`. It never calls Three.js's `setSize()` or `setPixelRatio()`, because both write the canvas size, and in Compose the canvas is the whole app's canvas.
- When the renderer needs a frame the host did not ask for (the skybox arrived, the context came back, the profile stepped down), it calls `onInvalidate`. The host decides when to draw.
- `init()` may be called once per instance. `dispose()` is terminal and safe to call twice.

## GL state on entry and exit

Checked against the pinned Three.js 0.169.0 source.

- **Only frames change GL state.** `init()` only queries the context (capabilities, anisotropy) and downloads assets. The first `renderInto()` builds the `WebGLRenderer`, prefilters the PMREM environment map and builds the post-processing chain, and a context restore leaves the same rebuild to the next frame. Compose's Skia shares the context and resets its state cache only after its `render {}` block, so GL work anywhere else left it drawing on state it no longer owned: `init()` used to run the PMREM prefilter, and Chrome logged `INVALID_OPERATION` from Skia's next frame on most loads. The `WebGLRenderer` constructor also binds textures and turns on depth testing and face culling. The smoke test records every state-changing call during `init()` and expects none.
- **On entry** `renderInto(fb)` assumes nothing. It calls `renderer.resetState()`, which drops Three.js's cached GL state, so state changed by Skia or other host code is not trusted.
- **Framebuffer** The composer's last pass draws to Three.js's "screen" target. A wrapper maps that to an internal `presentTarget`, and `setRenderTargetFramebuffer(presentTarget, fb)` makes Three.js bind the host's framebuffer for it, with the viewport taken from `presentTarget`'s size. That size is the one passed to `init()`/`resize()`, so the host framebuffer must be at least that big. The wrapper maps "screen" only while the composer draws. Anything else that ends with `setRenderTarget(null)` (PMREM does) would otherwise make Three.js set `presentTarget` up as its own target, and Three.js deletes the framebuffer of such a target when it is disposed, which `setSize()` does on every size change. That was the host's framebuffer: the Compose board vanished on the first window resize.
- **On exit** the context is in WebGL's default state: `resetState()` again (no program; blending, depth and scissor tests off; default masks and viewport), the pixel-store flags Three.js sets for texture uploads reset (`UNPACK_FLIP_Y`, `UNPACK_PREMULTIPLY_ALPHA`, alignments, WebGL2 row and skip settings), no vertex array bound, and `FRAMEBUFFER` bound to `fb`. Texture-unit bindings are not restored.
- **Compose** `rememberWebGLRenderTarget` (Compose Multiplatform 1.13, experimental) binds its framebuffer before the `render {}` block and calls Skia's `DirectContext.resetAll()` after it. Leaving its framebuffer bound and the rest at defaults is what that block expects.

## Context loss

- On `webglcontextlost` the renderer marks itself lost and `renderInto()` is a no-op.
- On `webglcontextrestored` Three.js's own listener rebuilds its GL tables, so geometry and image textures upload again on next use. GPU-generated content does not come back. The renderer drops the old environment map and post-processing chain and calls `onContextRestored` and `onInvalidate`; the next frame prefilters a new environment map from the HDR it kept, builds a new chain and re-arms the GL error check.
- The last scene and camera are held by the scene graph, so the first frame after restore shows the same board.
- Three.js's old geometry, texture and binding-state managers leave a `dispose` listener on every object they uploaded. Run later, each deletes a buffer, vertex array, texture or framebuffer of the lost context, which WebGL rejects with `INVALID_OPERATION: delete: object does not belong to this context`. The rebuild frame removes those listeners from the renderer's own geometries, materials, textures and present target before anything is uploaded again. The post-processing passes all draw one fullscreen triangle that Three.js shares across the page, so for that one the renderer records the listeners its own frames added and removes only those (#221).
- The browser smoke test forces a loss and restore with `WEBGL_lose_context` and checks that the restored board is still lit.
- In the Compose web app this restore path never runs. Compose's Skia shares the context and cannot recover it (CMP-10898), so the app reloads the page on `webglcontextlost` and resumes the autosaved game (`app/src/wasmJsMain/.../WebGlContextLoss.kt`). The path matters to a host that can redraw its own content after a restore.

## Asset conventions

`chess.glb` carries more than the board: six piece templates, a `Plane` shadow catcher and four highlight template quads (`Highlight`, `HighlightGood`, `HighlightInaccurate`, `HighlightBad`, `ChessSetConventions.HIGHLIGHT_NODE_NAMES`) that the Filament backends instance per square. All of them sit at the origin, and the renderer hides them by name (`HIDDEN_NODES`); it draws its own highlight planes. Shown, the highlight templates z-fought into a red and white patch across d4–e5 on every frame (in 0.1.0 too). The smoke test draws an empty scene and checks the board's centre for highlight colours.

## Scene contract (version 1)

The string `Board3DScene.encode()` produces in chess-core. `src/scene-contract.js` holds the grammar, the parser and `SCENE_CONTRACT_VERSION`.

```
pieces     := piece (';' piece)*        (empty = no pieces)
piece      := kind ',' color ',' x ',' y ',' z ',' rotationYDegrees
highlights := '|' square (';' square)*   (optional)
square     := x ',' y ',' z ',' tone
```

- `kind` is the `PieceKind` ordinal, `color` 0 white / 1 black, `tone` the `HighlightTone` ordinal. Both enums are append-only.
- Numbers may be JVM (`0.0`) or JS/Wasm (`0`) formatted.
- Malformed records are skipped and counted; a bad frame never throws.
- `threejs-renderer/test/fixtures/scene-v1.txt` is read by `Board3DSceneContractTest` (chess-core, desktop) and by `test/scene-contract.test.js`. Changing the format means changing the fixture, bumping the version and publishing a new package.
- Chess rules and game state stay in Kotlin. The renderer only draws the positions and tones it is given.

## Coordinates

| Space | Definition |
| --- | --- |
| Board/world | y up, 1-unit squares, board spans ±4. `squareCenter = (col − 3.5, 0, row − 3.5)`, row 0 = rank 8. chess.glb is authored at ±8 and drawn at scale 0.5. |
| Camera | Position, target, up and a landscape vertical FOV in degrees, from `OrbitCameraController`. |
| Projection | In portrait (aspect < 1) the vertical FOV is widened to hold a 60° horizontal FOV: `2·atan(tan 30° / aspect)`. `CameraMath.effectiveFovYRad` inverts the same rule for tap picking, and the Filament backends apply it too. The renderer applies it in `setCamera` and `resize`. It is idempotent, so a host that pre-widens is harmless. |
| Framebuffer | Physical pixels, the size passed to `init()`/`resize()`. Compose passes `requestedSize` (layout px × `resolutionScale`, capped at 2048); RN passes CSS px × min(DPR, 2). |
| Logical screen | Taps are normalized to [0, 1] with origin top-left before picking, so density does not enter the picking math. |

`TapToSquareTest` covers picking in portrait and landscape on the Kotlin side; `test/scene-contract.test.js` checks the JS FOV rule against the same formula.

## Render profiles and fallbacks

Every profile renders into an offscreen target and ends with an `OutputPass`, which applies ACES tone mapping and sRGB output. Three.js applies those only when drawing to render target `null`, and the host framebuffer is reached through a render target, so the old direct path (`quality: 'performance'`) drew linear, untonemapped colour.

| Profile | Target | MSAA | Bloom | SMAA |
| --- | --- | --- | --- | --- |
| `balanced` (default) | half float | 4 | yes | yes |
| `performance` | 8-bit | 4 | no | no |
| `minimal` | 8-bit | 0 | no | no |

- At `init()` the renderer probes the context (WebGL2, renderable half float via `EXT_color_buffer_float` or `EXT_color_buffer_half_float`, `MAX_SAMPLES`, `MAX_TEXTURE_SIZE`) and lowers the requested profile to what is supported. Without half float, bloom goes too, since its threshold assumes HDR input.
- For the first frames after any pipeline build it checks `gl.getError()`, draining host errors first. An error steps down one profile and asks for a frame. This targets the Safari report (black board, repeated WebGL errors), which could not be reproduced here.
- Three.js 0.169 dropped WebGL1, so a WebGL1 context fails `init()` with a clear message and the host falls back to Filament.

**Not done, on purpose:** frame-time adaptation with hysteresis, and GPU or thermal signals. Browsers expose no thermal signal and no reliable GPU timing (`EXT_disjoint_timer_query` is off in Safari and Firefox), and tuning thresholds without device data would add flicker between profiles. Revisit after the device benchmarks below. Shadows are not a profile setting because the scene has none (Android parity).

## Assets

- `assetBaseUrl` (default `document.baseURI`) and `assets` (`glb`, `ibl`, `skybox`) set where files load from. `dracoDecoderPath` sets the Draco decoder folder (default: three@0.169.0 on jsDelivr); Electron or other offline hosts should pass a local copy.
- `onProgress` reports bytes per asset; `onError` and `lastError` report failures.
- The board waits for chess.glb and the IBL, which is the only light source. The skybox is only a backdrop: it loads after the board is shown, over a flat colour, and then asks for a frame.
- `dispose()` releases geometry, materials, textures, the environment map, the kept HDR and all render targets.

**Compression and caching** (measured from chess.glb, 5,061 KB):

- Geometry is already Draco-compressed. Meshopt would mainly change the decoder download, not the file size, so a re-export is not worth it.
- 4.8 MB of the file is seven PNG/JPEG textures: marble albedo (1024², PNG, 2,026 KB), marble metallic-roughness (895 KB), marble normal (587 KB), piece albedos (532 KB and 435 KB), shared metallic-roughness (259 KB) and the board JPEG (63 KB). PNGs decode to uncompressed RGBA on the GPU (about 5.5 MB per 1024² map with mipmaps). KTX2/Basis would cut both download and GPU memory and is the one asset change worth making. It needs a re-export of chess.glb and a KTX2 transcoder (another WASM download), so it is left as a follow-up with its own measurements.
- The HDRs are 1.66 MB (IBL) and 1.33 MB (skybox). The skybox is already off the first-board path.
- A decoded-asset cache shared between instances is not added. It would raise the JS heap the PR already flags (76.7 MB vs 34.6 MB for Filament), and repeat loads are served by the browser's HTTP cache. Memory budgets are not enforced for the same reason; the number to watch is in the device benchmarks.

## Per-frame cost

- The piece pool is reused by index; a slot is rebuilt only when its kind or colour changes (promotion, new position). Clones share geometry and the two piece materials.
- The static board (tiles and frame) is one subtree that never changes.
- `setScene` skips a string identical to the last one. A changed string is parsed whole: at most 32 short records, which costs less than a diff protocol across the Kotlin/JS boundary would cost to maintain. A move animation changes every frame anyway.

## Tests

- `npm test` (Node): scene contract and fixture, ordinals, portrait FOV rule, profile selection and step-down.
- `npm run test:browser`: headless Chrome with SwiftShader WebGL2. Each profile draws a board at similar brightness, with no GL state changed during `init()`; no highlight template at the board's centre; a host framebuffer smaller than the canvas; GL state on exit; canvas size untouched; a host framebuffer that survives a resize after the first frame went into it; portrait resize; forced context loss and restore; a 240-frame soak; double `dispose()`. Any `WebGL:` console warning fails the run, since Chrome stops reporting a context's WebGL errors after its cap.
- `Board3DSceneContractTest` (chess-core desktop): the Kotlin encoder still produces the fixture.
- `.github/workflows/threejs-renderer.yml` runs both npm suites on changes under `threejs-renderer/` and the Kotlin scene files.

**Not done:** golden-image comparison. Pixel output differs between SwiftShader, desktop GPUs and mobile GPUs (MSAA resolve, ACES precision, anisotropic filtering), so goldens would either be loose enough to miss regressions or fail on every runner change. The smoke test checks what a golden would mostly catch: black, blank or wrong-colour frames.

## Still to measure on real devices

p50/p95 frame time and dropped frames, first-board time, JS heap and GPU memory growth over a long game, and context-restore success, on a lower-end Android phone (Chrome), an iPhone (Safari), and desktop Chrome, Safari and Firefox. Record the device and browser, and report JS heap separately from GPU memory.

## Release

Bump `version` in `threejs-renderer/package.json`, then push a tag `chess-three-renderer-v<version>` (or run the publish workflow with that version). Consumers need a token with `read:packages`.
