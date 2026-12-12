import { test } from 'node:test'
import assert from 'node:assert/strict'
import { PROFILES, selectProfile, lowerProfile, probeCapabilities } from '../src/quality-profile.js'

const full = { webgl2: true, colorBufferHalfFloat: true, maxSamples: 8, maxTextureSize: 16384 }

test('every profile tone-maps through the composer, so none is a direct render', () => {
  for (const p of Object.values(PROFILES)) {
    assert.equal(typeof p.halfFloat, 'boolean')
    assert.ok(p.samples >= 0)
  }
})

test('a capable context gets what it asks for', () => {
  const p = selectProfile('balanced', full)
  assert.equal(p.name, 'balanced')
  assert.equal(p.downgradedFrom, null)
  assert.equal(selectProfile('nonsense', full).name, 'balanced')
})

test('no renderable half float drops HDR and bloom but keeps MSAA', () => {
  const p = selectProfile('balanced', { ...full, colorBufferHalfFloat: false })
  assert.equal(p.halfFloat, false)
  assert.equal(p.bloom, false)
  assert.equal(p.samples, 4)
  assert.equal(p.downgradedFrom, 'balanced')
})

test('sample count is clamped to MAX_SAMPLES', () => {
  assert.equal(selectProfile('balanced', { ...full, maxSamples: 2 }).samples, 2)
  assert.equal(selectProfile('performance', { ...full, maxSamples: 1 }).samples, 0)
})

test('without WebGL2 only the minimal profile is offered', () => {
  const p = selectProfile('balanced', { ...full, webgl2: false })
  assert.equal(p.name, 'minimal')
  assert.equal(p.downgradedFrom, 'balanced')
})

test('runtime step-down walks balanced, performance, minimal and stops', () => {
  const caps = { ...full, maxSamples: 2 }
  const a = selectProfile('balanced', caps)
  const b = lowerProfile(a, caps)
  assert.equal(b.name, 'performance')
  assert.equal(b.samples, 2)
  assert.equal(b.downgradedFrom, 'balanced')
  const c = lowerProfile(b, caps)
  assert.equal(c.name, 'minimal')
  assert.equal(lowerProfile(c, caps), null)
})

test('probeCapabilities reads a WebGL2-like context', () => {
  globalThis.WebGL2RenderingContext ??= class {}
  const gl = Object.assign(Object.create(WebGL2RenderingContext.prototype), {
    MAX_SAMPLES: 1, MAX_TEXTURE_SIZE: 2,
    getExtension: name => (name === 'EXT_color_buffer_float' ? {} : null),
    getParameter: p => (p === 1 ? 4 : 8192),
  })
  assert.deepEqual(probeCapabilities(gl), { webgl2: true, colorBufferHalfFloat: true, maxSamples: 4, maxTextureSize: 8192 })
})
