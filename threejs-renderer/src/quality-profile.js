// Render profiles and the capability checks that choose between them. Pure functions only, so
// they run under `node --test` without WebGL; the renderer feeds them a probe of the real context.
//
// Every profile renders through an offscreen target and finishes with an OutputPass. Rendering the
// scene straight into the host framebuffer is not an option: Three.js only applies tone mapping and
// sRGB output when the current render target is null, and the host framebuffer is reached through a
// render target, so the direct path drew linear, untonemapped colour.

export const PROFILES = Object.freeze({
  // HDR target, MSAA, bloom and SMAA: the look the Android Filament reference sets.
  balanced: Object.freeze({ name: 'balanced', halfFloat: true, samples: 4, bloom: true, smaa: true }),
  // 8-bit target with MSAA only. 8-bit multisampled colour is the most widely supported
  // renderable format, so this is also where a context without float colour buffers lands.
  performance: Object.freeze({ name: 'performance', halfFloat: false, samples: 4, bloom: false, smaa: false }),
  // Last resort: one 8-bit target, no multisampling, tone mapping only.
  minimal: Object.freeze({ name: 'minimal', halfFloat: false, samples: 0, bloom: false, smaa: false }),
})

const ORDER = ['balanced', 'performance', 'minimal']

/**
 * Reads what the profiles depend on from a live context. Kept separate from selection so tests
 * can feed plain objects.
 */
export function probeCapabilities(gl) {
  const isWebGL2 = typeof WebGL2RenderingContext !== 'undefined' && gl instanceof WebGL2RenderingContext
  const has = name => { try { return !!gl.getExtension(name) } catch { return false } }
  return {
    webgl2: isWebGL2,
    // WebGL2 needs EXT_color_buffer_float (or the newer EXT_color_buffer_half_float) to render to
    // RGBA16F. WebGL1 half-float targets are not used at all.
    colorBufferHalfFloat: isWebGL2 && (has('EXT_color_buffer_float') || has('EXT_color_buffer_half_float')),
    maxSamples: isWebGL2 ? (gl.getParameter(gl.MAX_SAMPLES) | 0) : 0,
    maxTextureSize: gl.getParameter(gl.MAX_TEXTURE_SIZE) | 0,
  }
}

/** Picks the requested profile, then lowers whatever this context cannot do. */
export function selectProfile(requested, caps) {
  const base = PROFILES[requested] ?? PROFILES.balanced
  const profile = { ...base, downgradedFrom: null, reasons: [] }
  // Three.js 0.169 requires WebGL2, so the renderer refuses a WebGL1 context before getting here.
  // Keep the selection total anyway so tests and callers get a usable answer.
  if (!caps.webgl2) {
    if (base.name !== 'minimal') profile.reasons.push('WebGL2 unavailable')
    return finish(PROFILES.minimal, base, profile.reasons)
  }
  if (profile.halfFloat && !caps.colorBufferHalfFloat) {
    profile.halfFloat = false
    profile.bloom = false   // bloom thresholds assume HDR input
    profile.reasons.push('half-float colour buffers are not renderable')
  }
  if (profile.samples > caps.maxSamples) {
    profile.samples = caps.maxSamples >= 2 ? caps.maxSamples : 0
    profile.reasons.push(`MAX_SAMPLES is ${caps.maxSamples}`)
  }
  if (profile.reasons.length) profile.downgradedFrom = base.name
  return Object.freeze(profile)
}

/**
 * The next profile down, used when a frame on the current one raised GL errors (seen on Safari).
 * The result is checked against the same capabilities, so it never asks for more than the context
 * offers. Returns null at the bottom of the ladder.
 */
export function lowerProfile(current, caps) {
  const index = ORDER.indexOf(current.name)
  if (index < 0 || index === ORDER.length - 1) return null
  const next = selectProfile(ORDER[index + 1], caps)
  return Object.freeze({ ...next, downgradedFrom: current.name, reasons: [...next.reasons, 'GL errors on the previous profile'] })
}

function finish(target, base, reasons) {
  return Object.freeze({ ...target, downgradedFrom: target.name === base.name ? null : base.name, reasons })
}
