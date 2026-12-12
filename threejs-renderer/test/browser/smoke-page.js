// Runs in a real browser (headless Chrome with SwiftShader in CI). Each check records a result;
// run-browser-smoke.mjs fails the job if any check fails. Thresholds are loose on purpose: this
// catches black, blank or wrong-colour frames and broken lifecycle, not pixel-level regressions.

import { createChess3DRenderer } from '/threejs-renderer/src/chess3d-three-renderer.js'

const ASSET_BASE = '/app/src/wasmJsMain/resources/'
const DRACO = '/threejs-renderer/node_modules/three/examples/jsm/libs/draco/'
const SCENE = (await (await fetch('/threejs-renderer/test/fixtures/scene-v1.txt')).text()).trim()
// OrbitCameraController's default white view: yaw 0, pitch 33°, distance 12, FOV 50°.
const PITCH = 33 * Math.PI / 180
const CAMERA = [0, 12 * Math.sin(PITCH), 12 * Math.cos(PITCH), 0, 0, 0, 0, 1, 0, 50]

const results = []
const check = (name, ok, detail = '') => results.push({ name, ok: !!ok, detail: String(detail) })
const sleep = ms => new Promise(r => setTimeout(r, ms))
async function waitFor(predicate, ms = 15000) {
  const end = performance.now() + ms
  while (!predicate()) {
    if (performance.now() > end) return false
    await sleep(20)
  }
  return true
}

function makeCanvas(w, h) {
  const canvas = document.createElement('canvas')
  canvas.width = w
  canvas.height = h
  document.body.append(canvas)
  const gl = canvas.getContext('webgl2', { antialias: false, alpha: false, preserveDrawingBuffer: true })
  return { canvas, gl }
}

function stats(gl, fb, w, h) {
  const pixels = new Uint8Array(w * h * 4)
  gl.bindFramebuffer(gl.FRAMEBUFFER, fb)
  gl.readPixels(0, 0, w, h, gl.RGBA, gl.UNSIGNED_BYTE, pixels)
  gl.bindFramebuffer(gl.FRAMEBUFFER, null)
  let sum = 0, sumSq = 0
  const n = w * h
  for (let i = 0; i < pixels.length; i += 4) {
    const l = 0.2126 * pixels[i] + 0.7152 * pixels[i + 1] + 0.0722 * pixels[i + 2]
    sum += l; sumSq += l * l
  }
  const mean = sum / n
  return { mean, std: Math.sqrt(Math.max(0, sumSq / n - mean * mean)) }
}

const looksLikeABoard = s => s.mean > 12 && s.std > 6
const fmt = s => `mean ${s.mean.toFixed(1)}, std ${s.std.toFixed(1)}`

async function makeRenderer(quality, w = 256, h = 256) {
  const { canvas, gl } = makeCanvas(w, h)
  const counters = { invalidations: 0, restored: 0 }
  const renderer = createChess3DRenderer({
    quality,
    assetBaseUrl: new URL(ASSET_BASE, location.href).href,
    dracoDecoderPath: DRACO,
    onInvalidate: () => counters.invalidations++,
    onContextRestored: () => counters.restored++,
  })
  const ok = await renderer.init(canvas, gl, w, h)
  check(`${quality}: init`, ok, renderer.lastError ?? '')
  // The skybox loads after init and asks for a frame; wait so every measurement sees it.
  await waitFor(() => counters.invalidations > 0, 15000)
  renderer.setScene(SCENE)
  renderer.setCamera(...CAMERA, w / h)
  return { canvas, gl, renderer, counters }
}

const means = {}
let main = null
for (const quality of ['balanced', 'performance', 'minimal']) {
  const r = await makeRenderer(quality)
  check(`${quality}: profile`, r.renderer.capabilities.profile === quality || r.renderer.capabilities.downgradedFrom === quality,
    JSON.stringify(r.renderer.capabilities))
  r.renderer.render()
  const s = stats(r.gl, null, 256, 256)
  means[quality] = s.mean
  check(`${quality}: draws a board`, looksLikeABoard(s), fmt(s))
  check(`${quality}: no GL error`, r.gl.getError() === r.gl.NO_ERROR)
  check(`${quality}: canvas size untouched`, r.canvas.width === 256 && r.canvas.height === 256, `${r.canvas.width}x${r.canvas.height}`)
  if (quality === 'balanced') main = r
  else { r.renderer.dispose(); r.canvas.remove() }
}
// Every profile tone-maps and encodes sRGB, so they should land near the same brightness.
// (Before the fix, the cheap path skipped both and drew linear colour.)
for (const q of ['performance', 'minimal']) {
  const ratio = means[q] / means.balanced
  check(`${q}: brightness matches balanced`, ratio > 0.75 && ratio < 1.33, ratio.toFixed(2))
}

{
  // A second init on the same instance is refused rather than leaking a second scene.
  check('init twice is refused', !(await main.renderer.init(main.canvas, main.gl, 256, 256)))
  check('a refused init leaves the renderer working', main.renderer.ready && main.renderer.lastError === null)
}

{
  // Host-owned framebuffer smaller than the canvas, as Compose's rememberWebGLRenderTarget gives.
  const { gl, renderer, canvas } = main
  const w = 128, h = 96
  const tex = gl.createTexture()
  gl.bindTexture(gl.TEXTURE_2D, tex)
  gl.texStorage2D(gl.TEXTURE_2D, 1, gl.RGBA8, w, h)
  const depth = gl.createRenderbuffer()
  gl.bindRenderbuffer(gl.RENDERBUFFER, depth)
  gl.renderbufferStorage(gl.RENDERBUFFER, gl.DEPTH24_STENCIL8, w, h)
  const fb = gl.createFramebuffer()
  gl.bindFramebuffer(gl.FRAMEBUFFER, fb)
  gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.COLOR_ATTACHMENT0, gl.TEXTURE_2D, tex, 0)
  gl.framebufferRenderbuffer(gl.FRAMEBUFFER, gl.DEPTH_STENCIL_ATTACHMENT, gl.RENDERBUFFER, depth)
  // Dirty state the way another renderer might leave it.
  gl.enable(gl.BLEND)
  gl.enable(gl.SCISSOR_TEST)
  gl.scissor(0, 0, 1, 1)
  gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, true)
  renderer.resize(w, h)
  renderer.setCamera(...CAMERA, w / h)
  renderer.renderInto(fb)
  check('host framebuffer stays bound', gl.getParameter(gl.FRAMEBUFFER_BINDING) === fb)
  check('no program left bound', gl.getParameter(gl.CURRENT_PROGRAM) === null)
  check('no vertex array left bound', gl.getParameter(gl.VERTEX_ARRAY_BINDING) === null)
  check('blend, depth and scissor tests off', !gl.isEnabled(gl.BLEND) && !gl.isEnabled(gl.DEPTH_TEST) && !gl.isEnabled(gl.SCISSOR_TEST))
  check('UNPACK_FLIP_Y reset', gl.getParameter(gl.UNPACK_FLIP_Y_WEBGL) === false)
  check('canvas size untouched by resize', canvas.width === 256 && canvas.height === 256, `${canvas.width}x${canvas.height}`)
  const s = stats(gl, fb, w, h)
  check('draws a board into the host framebuffer', looksLikeABoard(s), fmt(s))
  gl.deleteFramebuffer(fb); gl.deleteRenderbuffer(depth); gl.deleteTexture(tex)
}

{
  // Portrait resize of the host canvas, then back to square for the context-loss check.
  const { gl, renderer, canvas } = main
  canvas.width = 180; canvas.height = 320
  renderer.resize(180, 320)
  renderer.setCamera(...CAMERA, 180 / 320)
  renderer.render()
  const s = stats(gl, null, 180, 320)
  check('portrait resize draws a board', looksLikeABoard(s), fmt(s))
  canvas.width = 256; canvas.height = 256
  renderer.resize(256, 256)
  renderer.setCamera(...CAMERA, 1)
}

{
  // Forced context loss and restore. The environment map is GPU-generated, so without
  // regeneration the restored board is unlit.
  const { gl, renderer, canvas, counters } = main
  renderer.render()
  const before = stats(gl, null, 256, 256)
  const ext = gl.getExtension('WEBGL_lose_context')
  check('WEBGL_lose_context available', ext)
  if (ext) {
    let lostEvent = false
    canvas.addEventListener('webglcontextlost', () => { lostEvent = true }, { once: true })
    const invalidationsBefore = counters.invalidations
    ext.loseContext()
    await waitFor(() => lostEvent, 5000)
    check('contextLost reported', renderer.contextLost)
    renderer.render()   // must be a no-op while lost
    ext.restoreContext()
    const restored = await waitFor(() => counters.restored > 0 && counters.invalidations > invalidationsBefore, 10000)
    check('restore asks the host for a frame', restored)
    check('contextLost cleared', !renderer.contextLost)
    renderer.render()
    const after = stats(gl, null, 256, 256)
    check('board is lit after restore', looksLikeABoard(after) && after.mean / before.mean > 0.75,
      `before ${fmt(before)}; after ${fmt(after)}`)
    check('no GL error after restore', gl.getError() === gl.NO_ERROR)
  }
}

{
  // Soak: many animated frames with captures, then dispose twice.
  const { gl, renderer } = main
  const t0 = performance.now()
  for (let i = 0; i < 240; i++) {
    const hop = (0.25 * Math.abs(Math.sin(i / 10))).toFixed(3)
    const pieces = i % 60 < 30
      ? `0,0,0.5,0,3.5,0;4,1,2.5,${hop},-3.5,180;5,0,-0.5,0,2.5,0`
      : `0,0,0.5,0,3.5,0;4,1,2.5,${hop},-3.5,180`
    renderer.setScene(i % 2 ? `${pieces}|0.5,0,3.5,${i % 4}` : pieces)
    renderer.render()
  }
  const elapsed = performance.now() - t0
  check('soak: no GL error', gl.getError() === gl.NO_ERROR)
  check('soak: no renderer error', renderer.lastError === null, renderer.lastError ?? '')
  check('soak: finished', true, `${(elapsed / 240).toFixed(1)} ms per frame on this machine`)
  renderer.dispose()
  let threw = null
  try { renderer.dispose(); renderer.render(); renderer.setScene(SCENE) } catch (e) { threw = e }
  check('dispose twice and use after dispose do not throw', threw === null, threw ?? '')
}

window.smokeResults = results
