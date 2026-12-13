// Serves the repository root, opens smoke.html in headless Chrome and fails on any failed check,
// uncaught page error, console error or WebGL warning. Chrome reports a WebGL error as a console
// warning and stops after a per-context cap, so one stray warning type can hide every later one. Uses the system Chrome (preinstalled on GitHub's Ubuntu
// runners) through playwright-core, so no browser is downloaded. Set CHROME_PATH to override.
//
//   cd threejs-renderer && npm ci && npm run test:browser

import { createServer } from 'node:http'
import { readFile } from 'node:fs/promises'
import { extname, join, normalize, sep } from 'node:path'
import { fileURLToPath } from 'node:url'
import { chromium } from 'playwright-core'

const root = fileURLToPath(new URL('../../../', import.meta.url))
const types = {
  '.html': 'text/html', '.js': 'text/javascript', '.mjs': 'text/javascript', '.json': 'application/json',
  '.wasm': 'application/wasm', '.glb': 'model/gltf-binary', '.hdr': 'application/octet-stream', '.txt': 'text/plain',
}

const server = createServer(async (req, res) => {
  if (req.url === '/favicon.ico') { res.writeHead(204).end(); return }
  const path = normalize(join(root, decodeURIComponent(new URL(req.url, 'http://x').pathname)))
  if (!path.startsWith(root.endsWith(sep) ? root : root + sep)) { res.writeHead(403).end(); return }
  try {
    const body = await readFile(path)
    res.writeHead(200, { 'content-type': types[extname(path)] ?? 'application/octet-stream' }).end(body)
  } catch {
    res.writeHead(404).end()
  }
})
await new Promise(r => server.listen(0, '127.0.0.1', r))
const url = `http://127.0.0.1:${server.address().port}/threejs-renderer/test/browser/smoke.html`

const browser = await chromium.launch({
  ...(process.env.CHROME_PATH ? { executablePath: process.env.CHROME_PATH } : { channel: 'chrome' }),
  headless: true,
  // Software WebGL2, so the test does not depend on the runner having a GPU.
  args: ['--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--ignore-gpu-blocklist'],
})
let failed = false
try {
  const page = await browser.newPage()
  const problems = []
  let pageFailed
  const pageFailure = new Promise(resolve => { pageFailed = resolve })
  page.on('pageerror', e => { problems.push(`page error: ${e.message}`); pageFailed() })
  page.on('console', m => {
    const text = m.text()
    if (m.type() === 'error') problems.push(`console error: ${text}`)
    else if (m.type() === 'warning' && text.startsWith('WebGL:')) problems.push(`WebGL warning: ${text}`)
    else if (m.type() === 'warning' || m.type() === 'info') console.log(`  [page ${m.type()}] ${text}`)
  })
  await page.goto(url)
  await Promise.race([
    page.waitForFunction(() => window.smokeResults !== undefined, null, { timeout: 180_000 }),
    pageFailure,
  ])
  const results = (await page.evaluate(() => window.smokeResults)) ?? []
  for (const r of results) {
    console.log(`${r.ok ? 'ok  ' : 'FAIL'} ${r.name}${r.detail ? ` (${r.detail})` : ''}`)
    if (!r.ok) failed = true
  }
  for (const p of problems) { console.log(`FAIL ${p}`); failed = true }
  console.log(failed ? '\nbrowser smoke test failed' : `\nall ${results.length} checks passed`)
} finally {
  await browser.close()
  server.close()
}
process.exit(failed ? 1 : 0)
