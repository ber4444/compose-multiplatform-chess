import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import {
  SCENE_CONTRACT_VERSION, PIECE_KINDS, HIGHLIGHT_TONES, MAX_PIECES,
  parseScene, encodeScene, effectiveFovYDegrees,
} from '../src/scene-contract.js'

const fixture = readFileSync(new URL('./fixtures/scene-v1.txt', import.meta.url), 'utf8').trim()

test('contract version and ordinal tables match the Kotlin enums', () => {
  assert.equal(SCENE_CONTRACT_VERSION, 1)
  assert.deepEqual([...PIECE_KINDS], ['king', 'queen', 'rook', 'bishop', 'knight', 'pawn'])
  assert.deepEqual([...HIGHLIGHT_TONES], ['neutral', 'good', 'inaccurate', 'bad'])
})

test('parses the fixture that the Kotlin encoder produces', () => {
  assert.deepEqual(parseScene(fixture), {
    pieces: [
      { kind: 0, color: 0, x: 0.5, y: 0, z: 3.5, rotationYDegrees: 0 },
      { kind: 4, color: 1, x: 2.5, y: 0.25, z: -3.5, rotationYDegrees: 180 },
    ],
    highlights: [{ x: 0.5, y: 0, z: 3.5, tone: 1 }],
    rejected: 0,
  })
})

test('Kotlin/JS and Wasm number formatting parses the same as JVM formatting', () => {
  const jsStyle = '0,0,0.5,0,3.5,0;4,1,2.5,0.25,-3.5,180|0.5,0,3.5,1'
  assert.deepEqual(parseScene(jsStyle), parseScene(fixture))
})

test('encodeScene round-trips', () => {
  const parsed = parseScene(fixture)
  assert.deepEqual(parseScene(encodeScene(parsed)), parsed)
  assert.equal(encodeScene({ pieces: [] }), '')
})

test('empty and piece-only scenes', () => {
  assert.deepEqual(parseScene(''), { pieces: [], highlights: [], rejected: 0 })
  assert.deepEqual(parseScene('|0.5,0,3.5,0').highlights, [{ x: 0.5, y: 0, z: 3.5, tone: 0 }])
  assert.equal(parseScene('5,0,-3.5,0,2.5,0').pieces.length, 1)
})

test('malformed records are skipped and counted, never thrown', () => {
  const bad = [
    '6,0,0,0,0,0',          // unknown kind
    '0,2,0,0,0,0',          // unknown colour
    '0,0,NaN,0,0,0',        // not finite
    '0,0,0,0,0',            // missing field
    '0,0,0,0,0,0,9',        // extra field
  ].join(';')
  const parsed = parseScene(`${bad};1,1,0,0,0,180|0,0,0,4;0,0,0,3`)
  assert.equal(parsed.pieces.length, 1)
  assert.equal(parsed.highlights.length, 1)
  assert.equal(parsed.rejected, 6)
  assert.doesNotThrow(() => parseScene(undefined))
})

test('piece count is capped', () => {
  const many = Array.from({ length: MAX_PIECES + 3 }, () => '5,0,0,0,0,0').join(';')
  const parsed = parseScene(many)
  assert.equal(parsed.pieces.length, MAX_PIECES)
  assert.equal(parsed.rejected, 3)
})

test('portrait FOV matches CameraMath.effectiveFovYRad and is idempotent', () => {
  assert.equal(effectiveFovYDegrees(45, 1.5), 45)
  assert.equal(effectiveFovYDegrees(45, 1), 45)
  const tanHalf60 = Math.tan(Math.PI / 6)
  const aspect = 9 / 16
  const expected = 2 * Math.atan(tanHalf60 / aspect) * 180 / Math.PI
  const once = effectiveFovYDegrees(45, aspect)
  assert.ok(Math.abs(once - expected) < 1e-9)
  // The horizontal FOV stays at 60 degrees.
  const horizontal = 2 * Math.atan(Math.tan(once * Math.PI / 360) * aspect) * 180 / Math.PI
  assert.ok(Math.abs(horizontal - 60) < 1e-9)
  assert.equal(effectiveFovYDegrees(once, aspect), once)
})
