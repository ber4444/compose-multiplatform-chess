// Reusable Three.js chessboard renderer. Import createChess3DRenderer() and retain its handle;
// this module does not install state on window and each handle owns its scene and GPU resources.
//
// Visual target: faithful parity with the Android Filament reference. Android renders chess.glb
// verbatim — its marble tiles (nodes a1..h8), the engraved stone "frame" rim, and the six piece
// template meshes — scaled to the game's ±4 board and lit by the papermill environment. This
// renderer does the same with three.js: the whole glTF scene is shown (materials/textures baked in
// the glb), pieces are cloned per FEN square at scale 0.5 with the glb's own white/black materials,
// and lighting is a warm directional key + RoomEnvironment IBL (three's closest analogue to the
// papermill IBL Android loads from KTX).

import * as THREE from 'three'
import { GLTFLoader } from 'three/addons/loaders/GLTFLoader.js'
import { DRACOLoader } from 'three/addons/loaders/DRACOLoader.js'
import { RGBELoader } from 'three/addons/loaders/RGBELoader.js'
import { RoomEnvironment } from 'three/addons/environments/RoomEnvironment.js'
// Part C: EffectComposer supplies both crisper AA (HalfFloat MSAA render target + supersample +
// SMAA) and bloom. Pinned to three@0.169.0 via the import map (web) / esbuild (iOS bundle).
import { EffectComposer } from 'three/addons/postprocessing/EffectComposer.js'
import { RenderPass } from 'three/addons/postprocessing/RenderPass.js'
import { UnrealBloomPass } from 'three/addons/postprocessing/UnrealBloomPass.js'
import { SMAAPass } from 'three/addons/postprocessing/SMAAPass.js'
import { OutputPass } from 'three/addons/postprocessing/OutputPass.js'

// The board lives in the game's ±4 space (1-unit squares). chess.glb is authored at ±8 with
// 2-unit squares, so every glb node is scaled by 0.5 — matching Android's scale=0.5 exactly.
// Piece world coordinates now arrive already in this ±4 space from Kotlin (Board3DScene/BoardGeometry
// via chess3d.setScene), including the animated y (move arc hop + selection bounce).
const PIECE_SCALE = 0.5
// Bloom tuned to a subtle Android-matching halo. The earlier punchy preset (strength 0.7 /
// threshold 0.6) blew out the whole bright board centre; raise the threshold so only the brightest
// specular/sun highlights bloom, and lower the strength so it reads as atmosphere, not glare.
const BLOOM_STRENGTH = 0.35
const BLOOM_RADIUS = 0.4
const BLOOM_THRESHOLD = 0.85
// De-band (mirrors the desktop Vulkan renderer): the glb whites/blacks albedo bakes high-contrast
// horizontal wood grain and the shared metallicRoughness map's green channel is striped too, so on
// the lathe-turned pieces both wrap into hard rings. We soften the albedo grain toward the per-
// material mean wood colour and flatten roughness to a constant (even sheen, not glossy/matte bands).
// Means measured from the glb albedos (sRGB).
const WHITE_MEAN = [0.427, 0.361, 0.263]
const BLACK_MEAN = [0.176, 0.114, 0.075]
const GRAIN_STRENGTH = 0.5   // 1 = full grain; 0 = flat colour. 0.5 keeps subtle character.
const PIECE_ROUGHNESS = 0.4  // constant roughness for pieces (replaces the striped roughnessMap)
/**
 * Creates one renderer instance for a caller-owned canvas and WebGL context.
 * The host owns target dimensions and resolution scaling. The renderer never changes
 * the backing size of a caller-owned canvas.
 */
export function createChess3DRenderer(options = {}) {
  const resolutionScale = Number.isFinite(options.resolutionScale)
    ? Math.max(0.5, Math.min(options.resolutionScale, 2)) : 1
  const quality = options.quality === 'performance' ? 'performance' : 'balanced'
  let composer, bloomPass, smaaPass   // alongside `renderer, scene, camera`
  let presentTarget
  let originalSetRenderTarget
  let canvasElement
  const highlightMeshes = []
  let usePost = false
  let lost = false
  let disposed = false
// Glb node names that are piece templates (kept at origin as geometry sources) or stray helpers
// (the "Plane" shadow catcher Android also hides). Everything else (a1..h8 tiles + frame) is shown.
const HIDDEN_NODES = new Set(['king', 'queen', 'rook', 'bishop', 'knight', 'pawn', 'plane'])
// Piece template node NAMES in the glb (used to recognise + stash them).
const PIECE_NAMES = new Set(['king', 'queen', 'rook', 'bishop', 'knight', 'pawn'])
// Index = Kotlin PieceKind ordinal (see Board3DScene.encode): KING,QUEEN,ROOK,BISHOP,KNIGHT,PAWN.
const KIND_NAMES = ['king', 'queen', 'rook', 'bishop', 'knight', 'pawn']

  let renderer, scene, camera, boardRoot
  const pieceTemplates = {}
// Fixed pool of piece nodes, reconciled by index against the scene Kotlin pushes each frame
// (chess3d.setScene). Each slot = { holder: Object3D, kind: number, color: number }. Reusing nodes
// (only rebuilding a slot when its kind/colour changes) keeps the 60fps animation cheap.
  const piecePool = []
// White/black materials sourced from the glb (their textured "white"/"black" materials), so pieces
// render with the same albedo the modeller authored — not a flat replacement colour.
  let whiteMat = null
  let blackMat = null

// Load the papermill environment (the same HDR Android's Filament backend and the desktop Vulkan
// backend use). The skybox equirect is the visible backdrop (vegetation + sun + sky); the IBL
// equirect is PMREM-prefiltered for PBR specular/diffuse lighting. Falls back to RoomEnvironment +
// a flat backdrop if the bundled .hdr files are unavailable.
  async function loadEnvironment() {
  const rgbe = new RGBELoader()
  try {
    const sky = await rgbe.loadAsync('./papermill_skybox.hdr')
    sky.mapping = THREE.EquirectangularReflectionMapping
    scene.background = sky
    const ibl = await rgbe.loadAsync('./papermill_ibl.hdr')
    ibl.mapping = THREE.EquirectangularReflectionMapping
    const pmrem = new THREE.PMREMGenerator(renderer)
    const envMap = pmrem.fromEquirectangular(ibl).texture
    pmrem.dispose()
    scene.environment = envMap
    return true
  } catch (e) {
    console.warn('[chess3d] papermill HDR load failed; falling back to RoomEnvironment', e)
    scene.background = new THREE.Color(0x1a2a3a)
    const pmrem = new THREE.PMREMGenerator(renderer)
    scene.environment = pmrem.fromScene(new RoomEnvironment(), 0.04).texture
    return false
  }
}

  const api = {
  ready: false,
  get contextLost() { return lost },
  get capabilities() {
    return {
      webgl2: !!renderer?.capabilities?.isWebGL2,
      maxTextureSize: renderer?.capabilities?.maxTextureSize ?? 0,
      postprocessing: usePost,
    }
  },
  async init(canvas, context, width, height) {
    try {
      if (disposed) throw new Error('renderer has been disposed')
      if (!canvas || !context || width <= 0 || height <= 0) throw new Error('invalid canvas, context, or dimensions')
      // A re-init builds a fresh scene; drop pool slots pointing at the previous scene's nodes.
      piecePool.length = 0
      canvasElement = canvas
      renderer = new THREE.WebGLRenderer({ canvas, context, antialias: false, alpha: false })
      // Part C: supersample the render buffer for crisper edges (the web regression was MSAA-only
      // softness). The composer below renders into a HalfFloat MSAA target so AA stays sharp and
      // bloom can work in HDR before the OutputPass tonemaps.
      // Compose owns the target size and context. Keep Three.js at that exact pixel size instead
      // of resizing its canvas independently or applying a second device-pixel-ratio scale.
      renderer.setPixelRatio(1)
      renderer.setSize(width, height, false)
      // Android (the visual reference) has NO cast shadows — it's lit purely by the papermill IBL,
      // whose radiance cube bakes in the sun's direction so the lighting already reads as sunlight
      // and stays fixed relative to the world as the camera orbits (as it would in nature). Adding
      // a shadow-casting directional here lit the board "from nowhere" (no visible sun disk to
      // explain the hard shadows) and made the scene depart from Android, so we keep it IBL-only.
      renderer.shadowMap.enabled = false
      renderer.toneMapping = THREE.ACESFilmicToneMapping
      renderer.toneMappingExposure = 1.0
      renderer.outputColorSpace = THREE.SRGBColorSpace

      scene = new THREE.Scene()

      // Papermill skybox (visible background) + IBL (sole light source), matching desktop Vulkan +
      // Android Filament. Camera created before the env load so a failed load can't strand init.
      camera = new THREE.PerspectiveCamera(45, width / height, 0.05, 200)
      await loadEnvironment()

      // Selection is shown by bouncing the picked piece (its y oscillates in setScene), not a disc.

      if (!(await loadGlb())) throw new Error('chess.glb could not be loaded')
      this.createHighlights()
      // Part C: build the post chain. RenderPass -> UnrealBloom (HDR) -> SMAA (edge AA) -> OutputPass
      // (tonemap + sRGB). Wrapped so any addon/load failure falls back to the bare render loop below
      // rather than a black canvas.
      try {
        if (quality === 'performance') throw new Error('postprocessing disabled by performance quality')
        const rt = new THREE.WebGLRenderTarget(width, height, {
          type: THREE.HalfFloatType,
          samples: renderer.capabilities.isWebGL2 ? 4 : 0,
        })
        composer = new EffectComposer(renderer, rt)
        composer.addPass(new RenderPass(scene, camera))
        bloomPass = new UnrealBloomPass(new THREE.Vector2(width, height), BLOOM_STRENGTH, BLOOM_RADIUS, BLOOM_THRESHOLD)
        composer.addPass(bloomPass)
        smaaPass = new SMAAPass(width, height)
        composer.addPass(smaaPass)
        composer.addPass(new OutputPass())
        usePost = true
      } catch (e) {
        console.warn('[chess3d] EffectComposer init failed; falling back to bare render', e)
        composer = null; bloomPass = null; smaaPass = null; usePost = false
      }
      presentTarget = new THREE.WebGLRenderTarget(width, height)
      originalSetRenderTarget = renderer.setRenderTarget.bind(renderer)
      renderer.setRenderTarget = (target, ...args) =>
        originalSetRenderTarget(target === null ? presentTarget : target, ...args)
      canvas.addEventListener('webglcontextlost', onContextLost, false)
      canvas.addEventListener('webglcontextrestored', onContextRestored, false)
      this.ready = true
      return true
    } catch (e) {
      console.error('[chess3d] init failed', e)
      return false
    }
  },

  // Renders one animation frame. s = Board3DScene.encode() from Kotlin: pieces as
  // "kindOrdinal,colorOrdinal,x,y,z,rotationYDegrees" joined by ";" (empty string = no pieces).
  // World coords and y (move arc hop / selection bounce) are computed in commonMain; the pool just
  // mirrors them, rebuilding a slot only when its kind/colour changes (promotion or a new position).
  setScene(s) {
    if (!whiteMat) return
    const [piecesEncoded, highlightsEncoded = ''] = s.split('|', 2)
    const items = piecesEncoded.length ? piecesEncoded.split(';') : []
    for (let i = 0; i < items.length; i++) {
      const f = items[i].split(',')
      const kind = parseInt(f[0], 10)
      const color = parseInt(f[1], 10)
      let slot = piecePool[i]
      if (!slot) { slot = { holder: null, kind: -1, color: -1 }; piecePool[i] = slot }
      if (slot.kind !== kind || slot.color !== color) {
        if (slot.holder && slot.holder.parent) slot.holder.parent.remove(slot.holder)
        const tpl = pieceTemplates[KIND_NAMES[kind]]
        if (!tpl) { slot.holder = null; slot.kind = -1; slot.color = -1; continue }
        const isWhite = color === 0
        const piece = tpl.clone(true)
        piece.traverse(o => {
          if (!o.isMesh) return
          o.castShadow = true
          o.receiveShadow = true
          o.material = isWhite ? whiteMat : blackMat
        })
        piece.scale.setScalar(PIECE_SCALE)
        scene.add(piece)
        slot.holder = piece
        slot.kind = kind
        slot.color = color
      }
      const h = slot.holder
      if (!h) continue
      h.visible = true
      h.position.set(parseFloat(f[2]), parseFloat(f[3]), parseFloat(f[4]))
      h.rotation.y = parseFloat(f[5]) * Math.PI / 180
    }
    // Hide pool slots beyond the current piece count (e.g. after a capture).
    for (let i = items.length; i < piecePool.length; i++) {
      const slot = piecePool[i]
      if (slot && slot.holder) slot.holder.visible = false
    }
    this.setHighlights(highlightsEncoded)
  },

  createHighlights() {
    const geometry = new THREE.PlaneGeometry(0.96, 0.96)
    for (let i = 0; i < 4; i++) {
      const material = new THREE.MeshBasicMaterial({
        color: 0x278dd2,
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
  },

  setHighlights(encoded) {
    for (const mesh of highlightMeshes) mesh.visible = false
    if (!encoded) return
    const tones = encoded.split(';')
    const colors = [0x278dd2, 0x20b26b, 0xf0b72e, 0xd94b4b]
    for (let i = 0; i < Math.min(tones.length, highlightMeshes.length); i++) {
      const record = tones[i]
      const [x, y, z, tone] = record.split(',').map(Number)
      const mesh = highlightMeshes[i]
      if (!mesh || !Number.isFinite(x) || !Number.isFinite(z)) continue
      mesh.material.color.setHex(colors[tone] || colors[0])
      mesh.position.set(x, (Number.isFinite(y) ? y : 0) + 0.018, z)
      mesh.visible = true
    }
  },

  setCamera(px, py, pz, tx, ty, tz, ux, uy, uz, fov, aspect) {
    camera.position.set(px, py, pz)
    camera.up.set(ux, uy, uz)
    camera.lookAt(tx, ty, tz)
    camera.fov = fov
    camera.aspect = aspect
    camera.updateProjectionMatrix()
  },

  resize(w, h) {
    if (!renderer || w <= 0 || h <= 0 || disposed) return
    renderer.setPixelRatio(1)
    renderer.setSize(w, h, false)
    camera.aspect = w / h
    camera.updateProjectionMatrix()
    // Part C: keep the composer + its passes in sync with the (supersampled) drawing buffer.
    if (presentTarget) presentTarget.setSize(w, h)
    if (composer || bloomPass || smaaPass) {
      if (composer) composer.setSize(w, h)
      if (bloomPass) bloomPass.setSize(w, h)
      if (smaaPass) smaaPass.setSize(w, h)
    }
  },

  renderInto(composeFramebuffer) {
    if (!renderer || !scene || !camera || !presentTarget || lost || disposed) return
    renderer.resetState()
    renderer.setRenderTargetFramebuffer(presentTarget, composeFramebuffer)
    if (usePost && composer) composer.render()
    else renderer.render(scene, camera)
  },

  render() {
    this.renderInto(null)
  },

  dispose() {
    if (disposed) return
    disposed = true
    this.ready = false
    if (canvasElement) {
      canvasElement.removeEventListener('webglcontextlost', onContextLost, false)
      canvasElement.removeEventListener('webglcontextrestored', onContextRestored, false)
    }
    if (composer) { composer.dispose(); composer = null }
    bloomPass = null; smaaPass = null; usePost = false
    if (presentTarget) { presentTarget.dispose(); presentTarget = null }
    for (const mesh of highlightMeshes) {
      mesh.geometry.dispose()
      if (Array.isArray(mesh.material)) mesh.material.forEach(m => m.dispose())
      else mesh.material.dispose()
    }
    highlightMeshes.length = 0
    for (const slot of piecePool) slot?.holder?.parent?.remove(slot.holder)
    piecePool.length = 0
    whiteMat = null
    blackMat = null
    for (const texture of scene?.environment ? [scene.environment] : []) texture.dispose?.()
    if (scene?.background?.isTexture) scene.background.dispose()
    const disposedGeometries = new Set()
    const disposedMaterials = new Set()
    const disposedTextures = new Set()
    const disposeTexture = texture => {
      if (texture && !disposedTextures.has(texture)) {
        disposedTextures.add(texture)
        texture.dispose()
      }
    }
    scene?.traverse(object => {
      if (!object.isMesh) return
      if (object.geometry && !disposedGeometries.has(object.geometry)) {
        disposedGeometries.add(object.geometry)
        object.geometry.dispose()
      }
      for (const material of (Array.isArray(object.material) ? object.material : [object.material])) {
        if (!material || disposedMaterials.has(material)) continue
        disposedMaterials.add(material)
        for (const key of ['map', 'normalMap', 'roughnessMap', 'metalnessMap', 'aoMap', 'emissiveMap']) disposeTexture(material[key])
        material.dispose()
      }
    })
    disposeTexture(scene?.environment)
    if (scene?.background?.isTexture) disposeTexture(scene.background)
    for (const key of Object.keys(pieceTemplates)) delete pieceTemplates[key]
    originalSetRenderTarget = null
    canvasElement = null
    scene = null
    camera = null
    if (renderer) { renderer.dispose(); renderer = null }
  },
  }

  function onContextLost(event) {
    event.preventDefault()
    lost = true
  }
  function onContextRestored() {
    lost = false
    renderer?.resetState()
    options.onContextRestored?.()
  }

  return api

// De-band a shared piece material in place (see WHITE_MEAN/BLACK_MEAN comment). Flattens the striped
// roughness/metalness maps to constants, and injects a tiny shader patch that pulls the sampled
// albedo toward the per-material mean wood colour so the baked grain reads as subtle texture, not
// hard rings — the three.js analogue of the desktop renderer's grainStrength/roughnessOverride.
function debandPieceMaterial(mat, meanSrgb) {
  if (!mat) return
  // Flatten roughness: the glb metallicRoughness map's green channel is striped. Drop the map and
  // use a constant; also drop the metalness map (wood is dielectric) so it can't add banding.
  mat.roughnessMap = null
  mat.roughness = PIECE_ROUGHNESS
  mat.metalnessMap = null
  mat.metalness = 0.0
  // Soften the striped albedo grain toward the linearised mean. The map is sampled into linear space
  // (three colour management), so `diffuseColor.rgb` after <map_fragment> is linear — mix toward the
  // linearised mean there. GRAIN_STRENGTH == 1 would be a no-op.
  const meanLin = new THREE.Vector3(
    Math.pow(meanSrgb[0], 2.2), Math.pow(meanSrgb[1], 2.2), Math.pow(meanSrgb[2], 2.2),
  )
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

  async function loadGlb() {
  const loader = new GLTFLoader()
  const dracoLoader = new DRACOLoader()
  dracoLoader.setDecoderPath('https://cdn.jsdelivr.net/npm/three@0.169.0/examples/jsm/libs/draco/')
  loader.setDRACOLoader(dracoLoader)
  const paths = ['./chess.glb', 'chess.glb', '/app/src/commonMain/composeResources/files/models/chess.glb']
  let gltf = null
  for (const p of paths) {
    try {
      gltf = await new Promise((res, rej) => loader.load(p, res, undefined, rej))
      break
    } catch (e) { console.warn(`[chess3d] failed to load ${p}`, e) }
  }
  if (!gltf) { console.error('[chess3d] chess.glb not found'); return false }

  // The glb's white/black piece materials carry their albedo/mr textures; reuse them verbatim so
  // the ivory/ebony look matches the model rather than a flat colour override.
  const materials = await gltf.parser.getDependencies('material')
  whiteMat = materials.find(m => m.name === 'white') || materials[0] || null
  blackMat = materials.find(m => m.name === 'black') || whiteMat
  debandPieceMaterial(whiteMat, WHITE_MEAN)
  debandPieceMaterial(blackMat, BLACK_MEAN)

  // Stash the six piece template meshes by kind (they sit at the glb origin).
  gltf.scene.traverse(o => {
    const name = o.name ? o.name.toLowerCase() : ''
    if (name && PIECE_NAMES.has(name)) pieceTemplates[name] = o
  })
  dracoLoader.dispose()

  // Add the whole glb scene under a 0.5 group: marble tiles + stone frame land at the game's ±4
  // board, matching Android. Hide the piece templates (geometry sources) + the stray "Plane".
  boardRoot = new THREE.Group()
  boardRoot.scale.setScalar(PIECE_SCALE)
  gltf.scene.traverse(o => {
    const name = o.name ? o.name.toLowerCase() : ''
    if (name && HIDDEN_NODES.has(name)) o.visible = false
    if (o.isMesh) { o.castShadow = true; o.receiveShadow = true }
  })
  boardRoot.add(gltf.scene)
  scene.add(boardRoot)
  // Marble tiles + frame read as pixelated at grazing angles without anisotropic filtering —
  // Filament enables it by default; three.js needs it set per-texture. Crank every glb texture to
  // the renderer's max anisotropy and ensure mipmaps are generated.
  const maxAniso = renderer.capabilities.getMaxAnisotropy()
  const seenTextures = new Set()
  gltf.scene.traverse(o => {
    if (!o.isMesh) return
    for (const mat of (Array.isArray(o.material) ? o.material : [o.material])) {
      if (!mat) continue
      for (const t of [mat.map, mat.normalMap, mat.roughnessMap, mat.metalnessMap, mat.aoMap, mat.emissiveMap]) {
        if (t && !seenTextures.has(t.uuid)) {
          seenTextures.add(t.uuid)
          t.anisotropy = maxAniso
          t.generateMipmaps = true
          t.minFilter = THREE.LinearMipmapLinearFilter
          t.needsUpdate = true
        }
      }
    }
  })
  return true
  }
}
