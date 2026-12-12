// Reusable Three.js chessboard renderer. Import createChess3DRenderer() and retain its handle;
// this module does not install state on window and each handle owns its scene and GPU resources.
//
// Visual target: parity with the Android Filament reference. Android renders chess.glb verbatim
// (marble tiles a1..h8, the engraved stone frame, six piece template meshes) scaled to the game's
// ±4 board and lit only by the papermill environment. This renderer does the same: the whole glTF
// scene is shown, pieces are cloned per square at scale 0.5 with the glb's own white/black
// materials, and lighting is the papermill IBL.
//
// Ownership (docs/threejs-renderer.md has the full contract):
// - The host owns the canvas, the WebGL context, the destination framebuffer and frame scheduling.
//   This module never calls requestAnimationFrame and never resizes the canvas. When it needs a
//   new frame (an asset arrived, the context came back) it calls options.onInvalidate.
// - The renderer owns its scene, its offscreen render targets and every GPU resource it creates.
// - renderInto() assumes nothing about GL state on entry (it calls resetState()). On return the
//   context is in WebGL's default state, except that FRAMEBUFFER is bound to the framebuffer the
//   host passed in. Texture-unit bindings are not restored.
// - GL state changes only inside renderInto()/render(). init() and the context-restore handler only
//   query the context; the WebGLRenderer, the PMREM environment map and the post-processing chain
//   are built by the next frame. A host that shares the context (Compose's Skia) resets its own
//   state cache after its render block, and does not know about GL work done anywhere else.

import * as THREE from 'three'
import { GLTFLoader } from 'three/addons/loaders/GLTFLoader.js'
import { DRACOLoader } from 'three/addons/loaders/DRACOLoader.js'
import { RGBELoader } from 'three/addons/loaders/RGBELoader.js'
import { RoomEnvironment } from 'three/addons/environments/RoomEnvironment.js'
import { EffectComposer } from 'three/addons/postprocessing/EffectComposer.js'
import { RenderPass } from 'three/addons/postprocessing/RenderPass.js'
import { UnrealBloomPass } from 'three/addons/postprocessing/UnrealBloomPass.js'
import { SMAAPass } from 'three/addons/postprocessing/SMAAPass.js'
import { OutputPass } from 'three/addons/postprocessing/OutputPass.js'
import { SCENE_CONTRACT_VERSION, PIECE_KINDS, parseScene, effectiveFovYDegrees } from './scene-contract.js'
import { probeCapabilities, selectProfile, lowerProfile } from './quality-profile.js'

export { SCENE_CONTRACT_VERSION, parseScene, encodeScene, effectiveFovYDegrees } from './scene-contract.js'

// chess.glb is authored at ±8 with 2-unit squares; the game board is ±4 with 1-unit squares.
const PIECE_SCALE = 0.5
// Subtle bloom: only the brightest specular highlights bloom.
const BLOOM_STRENGTH = 0.35
const BLOOM_RADIUS = 0.4
const BLOOM_THRESHOLD = 0.85
// De-band (mirrors the desktop Vulkan renderer): the glb bakes striped wood grain and a striped
// roughness map that wrap into hard rings on the turned pieces. Pull the albedo toward the
// per-material mean colour (sRGB, measured from the glb) and use a constant roughness.
const WHITE_MEAN = [0.427, 0.361, 0.263]
const BLACK_MEAN = [0.176, 0.114, 0.075]
const GRAIN_STRENGTH = 0.5   // 1 = full grain; 0 = flat colour.
const PIECE_ROUGHNESS = 0.4
// Piece templates (geometry sources), the stray "Plane" shadow catcher Android also hides, and the
// four highlight template quads (ChessSetConventions.HIGHLIGHT_NODE_NAMES), which sit at the board's
// centre. Every Filament backend hides those too; this renderer draws its own highlight planes.
const HIGHLIGHT_TEMPLATE_NODES = ['highlight', 'highlightgood', 'highlightinaccurate', 'highlightbad']
const HIDDEN_NODES = new Set([...PIECE_KINDS, 'plane', ...HIGHLIGHT_TEMPLATE_NODES])
// Indexed by HighlightTone ordinal: NEUTRAL, GOOD, INACCURATE, BAD.
const HIGHLIGHT_COLORS = [0x278dd2, 0x20b26b, 0xf0b72e, 0xd94b4b]
const MAX_HIGHLIGHTS = 4
const FALLBACK_BACKGROUND = 0x1a2a3a
// Frames after a pipeline (re)build whose GL errors are checked. getError() stalls the GPU
// pipeline, so it is only paid while a new configuration proves itself.
const ERROR_CHECK_FRAMES = 3

/** Asset file names, resolved against options.assetBaseUrl (default: the document's base URL). */
export const DEFAULT_ASSETS = Object.freeze({
  glb: 'chess.glb',
  ibl: 'papermill_ibl.hdr',
  skybox: 'papermill_skybox.hdr',
})
/** chess.glb is Draco-compressed, so a decoder is required. Hosts that must work offline pass their own copy. */
export const DEFAULT_DRACO_DECODER_PATH = 'https://cdn.jsdelivr.net/npm/three@0.169.0/examples/jsm/libs/draco/'

/**
 * Creates one renderer instance for a caller-owned canvas and WebGL context.
 * See chess3d-three-renderer.d.ts for the option and method contract.
 */
export function createChess3DRenderer(options = {}) {
  const requestedQuality = ['balanced', 'performance', 'minimal'].includes(options.quality)
    ? options.quality : 'balanced'
  const assets = { ...DEFAULT_ASSETS, ...(options.assets ?? {}) }
  const dracoDecoderPath = options.dracoDecoderPath ?? DEFAULT_DRACO_DECODER_PATH

  let renderer = null, scene = null, camera = null, gl = null, canvasElement = null
  let caps = null, profile = null
  let composer = null, presentTarget = null, originalSetRenderTarget = null
  // The fullscreen triangle every post-processing pass draws. Pass.js shares one instance across the
  // page, so its 'dispose' listeners can belong to other renderers too; quadListeners holds the
  // ones this renderer's draws added (see dropLostContextDisposeListeners()).
  let quadGeometry = null
  const quadListeners = new Set()
  let presenting = false     // true only while composer.render() draws a frame for the host
  let width = 1, height = 1
  let baseFov = 45
  let iblSource = null       // equirect HDR, kept so the PMREM map can be rebuilt after context loss
  let lastScene = null       // last scene string applied
  let errorCheckFramesLeft = 0
  let initialized = false, ready = false, lost = false, disposed = false
  // GPU-side setup still owed to the next frame: 'build' before the first one, 'rebuild' after a
  // context restore, null when done. See gpuSetup().
  let pendingGpuSetup = 'build'
  let lastError = null
  const pieceTemplates = {}
  const piecePool = []       // { holder: Object3D | null, kind, color }, reused by index
  const highlightMeshes = []
  let whiteMat = null, blackMat = null

  const invalidate = () => { if (!disposed) options.onInvalidate?.() }
  const progress = (stage, event) => options.onProgress?.({ stage, loaded: event.loaded, total: event.total })
  const resolveAsset = name =>
    new URL(name, options.assetBaseUrl ?? globalThis.document?.baseURI ?? globalThis.location?.href).href

  const api = {
    get ready() { return ready },
    get contextLost() { return lost },
    get sceneContractVersion() { return SCENE_CONTRACT_VERSION },
    get lastError() { return lastError },
    get capabilities() {
      return {
        webgl2: !!caps?.webgl2,
        maxTextureSize: caps?.maxTextureSize ?? 0,
        colorBufferHalfFloat: !!caps?.colorBufferHalfFloat,
        maxSamples: caps?.maxSamples ?? 0,
        profile: profile?.name ?? null,
        postprocessing: !!(profile && (profile.bloom || profile.smaa)),
        downgradedFrom: profile?.downgradedFrom ?? null,
        downgradeReasons: profile ? [...profile.reasons] : [],
      }
    },

    async init(canvas, context, w, h) {
      if (initialized || disposed) {
        // A caller mistake, not a renderer failure: the instance keeps working as before.
        console.warn(`[chess3d] init() ignored: the renderer is already ${disposed ? 'disposed' : 'initialized'}; create a new instance`)
        return false
      }
      try {
        if (!canvas || !context || !(w > 0) || !(h > 0)) throw new Error('invalid canvas, context, or dimensions')
        initialized = true
        canvasElement = canvas
        gl = context
        width = w | 0; height = h | 0
        caps = probeCapabilities(gl)
        if (!caps.webgl2) throw new Error('a WebGL2 context is required (Three.js 0.169 dropped WebGL1)')
        profile = selectProfile(requestedQuality, caps)
        if (profile.downgradedFrom) console.info(`[chess3d] using the ${profile.name} profile: ${profile.reasons.join('; ')}`)

        // No WebGLRenderer yet: its constructor binds textures and enables depth testing and face
        // culling, which a host sharing the context would draw with until its next reset. The
        // first renderInto() builds it (gpuSetup()).
        scene = new THREE.Scene()
        scene.background = new THREE.Color(FALLBACK_BACKGROUND)
        camera = new THREE.PerspectiveCamera(45, width / height, 0.05, 200)

        // The board needs the glb and the lighting. The skybox is only a backdrop and loads after.
        const [glbOk] = await Promise.all([loadGlb(), loadLighting()])
        if (disposed) return false
        if (!glbOk) throw new Error(`${assets.glb} could not be loaded`)
        createHighlights()

        // A render target allocates nothing on the GPU until Three.js first draws into it.
        presentTarget = new THREE.WebGLRenderTarget(width, height, { depthBuffer: false })

        canvas.addEventListener('webglcontextlost', onContextLost, false)
        canvas.addEventListener('webglcontextrestored', onContextRestored, false)
        ready = true
        loadSkybox()
        return true
      } catch (e) {
        lastError = String(e?.message ?? e)
        console.error('[chess3d] init failed', e)
        options.onError?.(e)
        return false
      }
    },

    // s = Board3DScene.encode() (scene contract v1). Pool slots are reused by index and rebuilt
    // only when their kind or colour changes; a string identical to the last one is skipped.
    setScene(s) {
      if (!ready || disposed || s === lastScene) return
      lastScene = s
      const parsed = parseScene(s)
      const pieces = parsed.pieces
      for (let i = 0; i < pieces.length; i++) {
        const p = pieces[i]
        let slot = piecePool[i]
        if (!slot) { slot = { holder: null, kind: -1, color: -1 }; piecePool[i] = slot }
        if (slot.kind !== p.kind || slot.color !== p.color) {
          if (slot.holder) scene.remove(slot.holder)
          const tpl = pieceTemplates[PIECE_KINDS[p.kind]]
          if (!tpl) { slot.holder = null; slot.kind = -1; slot.color = -1; continue }
          const piece = tpl.clone(true)   // shares geometry; only the transform is per instance
          const material = p.color === 0 ? whiteMat : blackMat
          piece.traverse(o => { if (o.isMesh) o.material = material })
          piece.scale.setScalar(PIECE_SCALE)
          scene.add(piece)
          slot.holder = piece
          slot.kind = p.kind
          slot.color = p.color
        }
        const h = slot.holder
        if (!h) continue
        h.visible = true
        h.position.set(p.x, p.y, p.z)
        h.rotation.y = p.rotationYDegrees * Math.PI / 180
      }
      // Hide pool slots beyond the current piece count (e.g. after a capture).
      for (let i = pieces.length; i < piecePool.length; i++) {
        if (piecePool[i]?.holder) piecePool[i].holder.visible = false
      }
      for (let i = 0; i < highlightMeshes.length; i++) {
        const mesh = highlightMeshes[i]
        const hl = parsed.highlights[i]
        mesh.visible = !!hl
        if (!hl) continue
        mesh.material.color.setHex(HIGHLIGHT_COLORS[hl.tone])
        mesh.position.set(hl.x, hl.y + 0.018, hl.z)
      }
      if (parsed.rejected > 0) console.warn(`[chess3d] skipped ${parsed.rejected} malformed scene record(s)`)
    },

    // fov is the landscape vertical FOV in degrees. In portrait (aspect < 1) it is widened to keep
    // a fixed horizontal FOV, the same rule the Filament backends and Kotlin picking use.
    setCamera(px, py, pz, tx, ty, tz, ux, uy, uz, fov, aspect) {
      if (!camera || disposed) return
      camera.position.set(px, py, pz)
      camera.up.set(ux, uy, uz)
      camera.lookAt(tx, ty, tz)
      baseFov = fov
      applyProjection(aspect > 0 ? aspect : width / height)
    },

    resize(w, h) {
      // Works while init() is loading too: the targets built afterwards take the latest size.
      if (!camera || disposed || !(w > 0) || !(h > 0)) return
      width = w | 0; height = h | 0
      applyProjection(width / height)
      presentTarget?.setSize(width, height)
      composer?.setSize(width, height)
    },

    renderInto(hostFramebuffer) {
      if (!ready || lost || disposed) return
      if (pendingGpuSetup && !gpuSetup()) return
      if (!composer) return
      const checkErrors = errorCheckFramesLeft > 0
      if (checkErrors) drainGlErrors()
      renderer.resetState()
      renderer.setRenderTargetFramebuffer(presentTarget, hostFramebuffer)
      presenting = true
      const quadBefore = disposeListeners(quadGeometry)
      try { composer.render() } finally { presenting = false }
      for (const listener of disposeListeners(quadGeometry)) {
        if (!quadBefore.includes(listener)) quadListeners.add(listener)
      }
      restoreHostState(hostFramebuffer)
      if (checkErrors) {
        errorCheckFramesLeft--
        const error = gl.getError()
        if (error !== gl.NO_ERROR && error !== gl.CONTEXT_LOST_WEBGL) stepDownAfterGlError(error)
      }
    },

    render() {
      this.renderInto(null)
    },

    dispose() {
      if (disposed) return
      disposed = true
      ready = false
      if (canvasElement) {
        canvasElement.removeEventListener('webglcontextlost', onContextLost, false)
        canvasElement.removeEventListener('webglcontextrestored', onContextRestored, false)
      }
      disposePipeline()
      presentTarget?.dispose()
      presentTarget = null
      const { geometries, materials, textures } = ownedResources()
      geometries.forEach(g => g.dispose())
      materials.forEach(m => m.dispose())
      textures.forEach(t => t.dispose())
      piecePool.length = 0
      highlightMeshes.length = 0
      for (const key of Object.keys(pieceTemplates)) delete pieceTemplates[key]
      whiteMat = blackMat = iblSource = null
      if (renderer && originalSetRenderTarget) renderer.setRenderTarget = originalSetRenderTarget
      originalSetRenderTarget = null
      renderer?.dispose()
      renderer = scene = camera = gl = canvasElement = null
    },
  }

  // Every geometry, material and texture the scene owns. Piece templates are hidden children of the
  // glb scene, so the traversal reaches their geometry too.
  function ownedResources() {
    const geometries = new Set(), materials = new Set(), textures = new Set()
    const addMaterial = m => {
      if (!m) return
      materials.add(m)
      for (const value of Object.values(m)) if (value?.isTexture) textures.add(value)
    }
    scene?.traverse(object => {
      if (!object.isMesh) return
      if (object.geometry) geometries.add(object.geometry)
      for (const m of (Array.isArray(object.material) ? object.material : [object.material])) addMaterial(m)
    })
    addMaterial(whiteMat)
    addMaterial(blackMat)
    if (scene?.environment) textures.add(scene.environment)
    if (scene?.background?.isTexture) textures.add(scene.background)
    if (iblSource) textures.add(iblSource)
    return { geometries, materials, textures }
  }

  // On a restore, WebGLRenderer replaces its geometry, texture and binding-state managers. The old
  // managers' 'dispose' listeners stay on every object they uploaded, and a later dispose() would
  // run them: each deletes a buffer, vertex array, texture or framebuffer of the lost context, and
  // WebGL rejects each one with "object does not belong to this context" (256 of them filled
  // Chrome's per-context warning cap, #221). Remove those listeners before anything is uploaded to
  // the new context; the new managers add their own on first use. EventDispatcher keeps listeners
  // in _listeners, which three 0.169.0 (pinned in package.json) has no public way to enumerate.
  function dropLostContextDisposeListeners() {
    const { geometries, materials, textures } = ownedResources()
    const owners = [...geometries, ...materials, ...textures]
    if (presentTarget) owners.push(presentTarget, ...presentTarget.textures)
    for (const owner of owners) {
      for (const listener of disposeListeners(owner)) owner.removeEventListener('dispose', listener)
    }
    // The passes' shared fullscreen triangle went with the old composer, but the next pipeline
    // draws the same object, and its dispose() would run the old managers' listener too. Remove
    // only the listeners this renderer added: another renderer's are still live.
    for (const listener of quadListeners) quadGeometry?.removeEventListener('dispose', listener)
    quadListeners.clear()
  }

  function disposeListeners(owner) {
    return [...(owner?._listeners?.dispose ?? [])]
  }

  function applyProjection(aspect) {
    camera.aspect = aspect
    camera.fov = effectiveFovYDegrees(baseFov, aspect)
    camera.updateProjectionMatrix()
  }

  // Every profile renders into an offscreen target and ends with an OutputPass, which applies ACES
  // tone mapping and sRGB encoding. Three.js only applies those when drawing to render target null,
  // and the host framebuffer is reached through presentTarget, so a direct render would be linear.
  function buildPipeline() {
    disposePipeline()
    const target = new THREE.WebGLRenderTarget(width, height, {
      type: profile.halfFloat ? THREE.HalfFloatType : THREE.UnsignedByteType,
      samples: profile.samples,
    })
    composer = new EffectComposer(renderer, target)
    composer.addPass(new RenderPass(scene, camera))
    if (profile.bloom) {
      composer.addPass(new UnrealBloomPass(new THREE.Vector2(width, height), BLOOM_STRENGTH, BLOOM_RADIUS, BLOOM_THRESHOLD))
    }
    if (profile.smaa) composer.addPass(new SMAAPass(width, height))
    composer.addPass(new OutputPass())
    composer.setSize(width, height)
    quadGeometry = composer.copyPass.fsQuad._mesh.geometry
    errorCheckFramesLeft = ERROR_CHECK_FRAMES
  }

  function disposePipeline() {
    if (!composer) return
    for (const pass of composer.passes) pass.dispose?.()
    composer.dispose()   // also disposes its two render targets
    composer = null
  }

  function stepDownAfterGlError(error) {
    const message = `GL error 0x${error.toString(16)} on the ${profile.name} profile`
    const next = lowerProfile(profile, caps)
    if (!next) {
      lastError = message
      console.error(`[chess3d] ${message}; no lower profile left`)
      return
    }
    console.warn(`[chess3d] ${message}; switching to ${next.name}`)
    profile = next
    buildPipeline()
    options.onProfileChange?.(api.capabilities)
    invalidate()
  }

  function drainGlErrors() {
    // Errors raised by the host before this frame are not ours to act on.
    for (let i = 0; i < 16 && gl.getError() !== gl.NO_ERROR; i++) { /* discard */ }
  }

  // Leave the context in WebGL's default state with the host framebuffer bound. resetState() covers
  // Three.js's own cache (programs, blending, depth, buffers, viewport). The pixel-store flags it
  // sets for texture uploads and its last vertex array are not covered and would otherwise leak
  // into the host's next upload or draw.
  function restoreHostState(hostFramebuffer) {
    renderer.resetState()
    gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, false)
    gl.pixelStorei(gl.UNPACK_PREMULTIPLY_ALPHA_WEBGL, false)
    gl.pixelStorei(gl.UNPACK_ALIGNMENT, 4)
    gl.pixelStorei(gl.PACK_ALIGNMENT, 4)
    if (caps.webgl2) {
      gl.bindVertexArray(null)
      gl.pixelStorei(gl.UNPACK_ROW_LENGTH, 0)
      gl.pixelStorei(gl.UNPACK_SKIP_ROWS, 0)
      gl.pixelStorei(gl.UNPACK_SKIP_PIXELS, 0)
      gl.pixelStorei(gl.UNPACK_IMAGE_HEIGHT, 0)
      gl.pixelStorei(gl.UNPACK_SKIP_IMAGES, 0)
    }
    gl.bindFramebuffer(gl.FRAMEBUFFER, hostFramebuffer)
  }

  function onContextLost(event) {
    event.preventDefault()
    lost = true
  }

  // Three.js rebuilds its GL tables in its own restore listener, so buffers and image textures
  // re-upload on next use. GPU-generated content does not come back: the next frame rebuilds the
  // PMREM environment map and the pipeline, after both listeners have run.
  function onContextRestored() {
    lost = false
    if (disposed) return
    // The old environment map and pipeline targets belonged to the lost context. Drop them without
    // dispose(): their GL handles are already gone, and deleting them raises INVALID_OPERATION.
    // The next frame prefilters a new map and builds a new pipeline (gpuSetup()).
    if (renderer) {
      scene.environment = null
      composer = null
      pendingGpuSetup = 'rebuild'
    }
    lastScene = null
    options.onContextRestored?.()
    invalidate()
  }

  // GPU work that changes GL state, run at the start of a frame so it lands inside the host's GL
  // scope. Returns false if the context cannot be used; lastError says why.
  function gpuSetup() {
    try {
      if (pendingGpuSetup === 'build') {
        renderer = new THREE.WebGLRenderer({ canvas: canvasElement, context: gl, antialias: false, alpha: false })
        // Never call renderer.setSize() or setPixelRatio(): both write canvas.width/height, which
        // belongs to the host (in Compose it is the whole app's canvas). Every draw goes through
        // render targets sized here, so Three.js's own drawing-buffer size is never used.
        // Android has no cast shadows; it is lit purely by the papermill IBL.
        renderer.shadowMap.enabled = false
        renderer.toneMapping = THREE.ACESFilmicToneMapping
        renderer.toneMappingExposure = 1.0
        renderer.outputColorSpace = THREE.SRGBColorSpace
        // The composer's last pass draws to the "screen" (render target null). Route that to the
        // host framebuffer through presentTarget, whose framebuffer renderInto() swaps in. Only
        // while presenting: PMREM ends with setRenderTarget(null), and routing that made Three.js
        // set presentTarget up as its own target, with a dispose listener that deleted the host's
        // framebuffer (Compose's) on the next resize.
        originalSetRenderTarget = renderer.setRenderTarget.bind(renderer)
        renderer.setRenderTarget = (target, ...args) =>
          originalSetRenderTarget(target === null && presenting ? presentTarget : target, ...args)
      } else {
        // 'rebuild': Three.js's own restore handler has run by now, and nothing has been uploaded
        // to the new context yet.
        dropLostContextDisposeListeners()
      }
      renderer.resetState()
      scene.environment = iblSource ? prefilter(iblSource) : roomEnvironment()
      buildPipeline()
      pendingGpuSetup = null
      return true
    } catch (e) {
      lastError = String(e?.message ?? e)
      console.error('[chess3d] GPU setup failed', e)
      options.onError?.(e)
      ready = false
      return false
    }
  }

  function prefilter(equirect) {
    const pmrem = new THREE.PMREMGenerator(renderer)
    const env = pmrem.fromEquirectangular(equirect).texture
    pmrem.dispose()
    return env
  }

  function roomEnvironment() {
    const pmrem = new THREE.PMREMGenerator(renderer)
    const env = pmrem.fromScene(new RoomEnvironment(), 0.04).texture
    pmrem.dispose()
    return env
  }

  // The IBL is the only light source, so the board is not shown until it (or the fallback) is in.
  // Only the download happens here; gpuSetup() prefilters it, or uses RoomEnvironment without it.
  async function loadLighting() {
    try {
      const ibl = await new RGBELoader().loadAsync(resolveAsset(assets.ibl), e => progress('ibl', e))
      if (disposed) { ibl.dispose(); return }
      ibl.mapping = THREE.EquirectangularReflectionMapping
      iblSource = ibl
    } catch (e) {
      console.warn('[chess3d] papermill IBL failed to load; using RoomEnvironment', e)
    }
  }

  // Backdrop only; the board renders over the flat fallback colour until it arrives.
  async function loadSkybox() {
    try {
      const sky = await new RGBELoader().loadAsync(resolveAsset(assets.skybox), e => progress('skybox', e))
      if (disposed) { sky.dispose(); return }
      sky.mapping = THREE.EquirectangularReflectionMapping
      scene.background = sky
      invalidate()
    } catch (e) {
      console.warn('[chess3d] papermill skybox failed to load; keeping the flat background', e)
    }
  }

  async function loadGlb() {
    const loader = new GLTFLoader()
    const draco = new DRACOLoader()
    draco.setDecoderPath(dracoDecoderPath)
    loader.setDRACOLoader(draco)
    let gltf
    try {
      gltf = await loader.loadAsync(resolveAsset(assets.glb), e => progress('glb', e))
    } catch (e) {
      console.error(`[chess3d] ${assets.glb} failed to load`, e)
      return false
    } finally {
      draco.dispose()
    }
    if (disposed) return false

    // Reuse the glb's own white/black piece materials so the look matches the model.
    const materials = await gltf.parser.getDependencies('material')
    whiteMat = materials.find(m => m.name === 'white') || materials[0] || null
    blackMat = materials.find(m => m.name === 'black') || whiteMat
    debandPieceMaterial(whiteMat, WHITE_MEAN)
    debandPieceMaterial(blackMat, BLACK_MEAN)

    gltf.scene.traverse(o => {
      const name = o.name ? o.name.toLowerCase() : ''
      if (PIECE_KINDS.includes(name)) pieceTemplates[name] = o
      if (HIDDEN_NODES.has(name)) o.visible = false
    })
    const boardRoot = new THREE.Group()
    boardRoot.scale.setScalar(PIECE_SCALE)
    boardRoot.add(gltf.scene)
    scene.add(boardRoot)

    // Marble tiles and frame alias at grazing angles without anisotropic filtering, which Filament
    // enables by default.
    // Queried from the context directly, since the WebGLRenderer does not exist yet.
    const anisoExt = gl.getExtension('EXT_texture_filter_anisotropic')
    const maxAniso = anisoExt ? gl.getParameter(anisoExt.MAX_TEXTURE_MAX_ANISOTROPY_EXT) : 1
    const seen = new Set()
    gltf.scene.traverse(o => {
      if (!o.isMesh) return
      for (const mat of (Array.isArray(o.material) ? o.material : [o.material])) {
        if (!mat) continue
        for (const t of Object.values(mat)) {
          if (!t?.isTexture || seen.has(t)) continue
          seen.add(t)
          t.anisotropy = maxAniso
          t.generateMipmaps = true
          t.minFilter = THREE.LinearMipmapLinearFilter
          t.needsUpdate = true
        }
      }
    })
    return true
  }

  function createHighlights() {
    const geometry = new THREE.PlaneGeometry(0.96, 0.96)
    for (let i = 0; i < MAX_HIGHLIGHTS; i++) {
      const material = new THREE.MeshBasicMaterial({
        color: HIGHLIGHT_COLORS[0],
        transparent: true,
        opacity: 0.34,
        depthWrite: false,
        side: THREE.DoubleSide,
        toneMapped: false,
      })
      const mesh = new THREE.Mesh(geometry, material)
      mesh.rotation.x = -Math.PI / 2
      mesh.visible = false
      mesh.renderOrder = 3
      scene.add(mesh)
      highlightMeshes.push(mesh)
    }
  }

  return api
}

// De-band a shared piece material in place (see WHITE_MEAN/BLACK_MEAN). The albedo map is sampled
// into linear space, so the mix toward the mean happens in linear space too.
function debandPieceMaterial(mat, meanSrgb) {
  if (!mat) return
  mat.roughnessMap = null
  mat.roughness = PIECE_ROUGHNESS
  mat.metalnessMap = null
  mat.metalness = 0.0
  const meanLin = new THREE.Vector3(...meanSrgb.map(c => Math.pow(c, 2.2)))
  mat.onBeforeCompile = (shader) => {
    shader.uniforms.uGrainMean = { value: meanLin }
    shader.uniforms.uGrainStrength = { value: GRAIN_STRENGTH }
    shader.fragmentShader =
      'uniform vec3 uGrainMean;\nuniform float uGrainStrength;\n' +
      shader.fragmentShader.replace(
        '#include <map_fragment>',
        '#include <map_fragment>\n  diffuseColor.rgb = mix(uGrainMean, diffuseColor.rgb, uGrainStrength);',
      )
  }
  mat.needsUpdate = true
}
