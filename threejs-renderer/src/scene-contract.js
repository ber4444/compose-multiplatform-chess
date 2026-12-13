// The wire contract between the Kotlin scene model and this renderer. Pure functions only, so they
// run under `node --test` without WebGL.
//
// Version 1 is the string produced by chess-core's `Board3DScene.encode()`:
//
//   pieces     := piece (';' piece)*            (empty string = no pieces)
//   piece      := kind ',' color ',' x ',' y ',' z ',' rotationYDegrees
//   highlights := '|' square (';' square)*       (optional)
//   square     := x ',' y ',' z ',' tone
//
// kind is the PieceKind ordinal (KING, QUEEN, ROOK, BISHOP, KNIGHT, PAWN), color is 0 white /
// 1 black, tone is the HighlightTone ordinal (NEUTRAL, GOOD, INACCURATE, BAD). Coordinates are
// world units on the ±4 board (1-unit squares, y up). Numbers may be written by Kotlin/JVM
// ("0.0"), Kotlin/JS or Wasm ("0"), or a JS host, so parsing accepts any finite decimal.
//
// Ordinals are append-only on the Kotlin side. Any change that is not append-only, or a new
// field, must bump SCENE_CONTRACT_VERSION and the shared fixture in test/fixtures/.
// Chess rules and game-state interpretation stay in Kotlin; this side only draws what it is told.

export const SCENE_CONTRACT_VERSION = 1

export const PIECE_KINDS = Object.freeze(['king', 'queen', 'rook', 'bishop', 'knight', 'pawn'])
export const HIGHLIGHT_TONES = Object.freeze(['neutral', 'good', 'inaccurate', 'bad'])

/** Most pieces a legal game can show (32) plus headroom for animation overlap. */
export const MAX_PIECES = 64

/**
 * Parses a version-1 scene string. Malformed records are skipped and counted in `rejected`
 * rather than throwing, so one bad frame cannot take the board down.
 */
export function parseScene(encoded) {
  const result = { pieces: [], highlights: [], rejected: 0 }
  if (typeof encoded !== 'string' || encoded.length === 0) return result
  const bar = encoded.indexOf('|')
  const piecesPart = bar < 0 ? encoded : encoded.slice(0, bar)
  const highlightsPart = bar < 0 ? '' : encoded.slice(bar + 1)

  if (piecesPart.length) {
    for (const record of piecesPart.split(';')) {
      const f = record.split(',')
      const kind = Number(f[0])
      const color = Number(f[1])
      const x = Number(f[2]), y = Number(f[3]), z = Number(f[4]), rotationYDegrees = Number(f[5])
      if (
        f.length !== 6 ||
        !Number.isInteger(kind) || kind < 0 || kind >= PIECE_KINDS.length ||
        (color !== 0 && color !== 1) ||
        ![x, y, z, rotationYDegrees].every(Number.isFinite) ||
        result.pieces.length >= MAX_PIECES
      ) {
        result.rejected++
        continue
      }
      result.pieces.push({ kind, color, x, y, z, rotationYDegrees })
    }
  }

  if (highlightsPart.length) {
    for (const record of highlightsPart.split(';')) {
      const f = record.split(',')
      const x = Number(f[0]), y = Number(f[1]), z = Number(f[2])
      const tone = Number(f[3])
      if (f.length !== 4 || ![x, y, z].every(Number.isFinite) ||
          !Number.isInteger(tone) || tone < 0 || tone >= HIGHLIGHT_TONES.length) {
        result.rejected++
        continue
      }
      result.highlights.push({ x, y, z, tone })
    }
  }
  return result
}

/** Inverse of parseScene, used by hosts that build scenes in JS (the React Native port). */
export function encodeScene(scene) {
  const pieces = (scene?.pieces ?? [])
    .map(p => `${p.kind},${p.color},${p.x},${p.y},${p.z},${p.rotationYDegrees}`)
    .join(';')
  const highlights = (scene?.highlights ?? []).map(h => `${h.x},${h.y},${h.z},${h.tone}`).join(';')
  return highlights.length ? `${pieces}|${highlights}` : pieces
}

/** Fixed horizontal FOV, in degrees, that every backend holds in portrait. */
export const PORTRAIT_HORIZONTAL_FOV_DEGREES = 60

/**
 * The vertical FOV the renderer projects with. In portrait (aspect < 1) every backend widens the
 * vertical FOV to keep a fixed 60° horizontal FOV; Kotlin's `CameraMath.effectiveFovYRad` inverts
 * the same formula for tap picking, so the two must stay identical. Idempotent: applying it to an
 * already-widened FOV returns the same value, so a host that pre-widens is harmless.
 */
export function effectiveFovYDegrees(fovYDegrees, aspect) {
  if (!(aspect > 0) || aspect >= 1) return fovYDegrees
  const tanHalfFovX = Math.tan((PORTRAIT_HORIZONTAL_FOV_DEGREES * Math.PI / 180) / 2)
  return 2 * Math.atan(tanHalfFovX / aspect) * 180 / Math.PI
}
