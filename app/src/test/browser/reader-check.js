// node reader-check.js <reader url> <position url> [expected text] [screenshot]
const { chromium } = require('playwright')
const [url, positionUrl, expected, shotArg] = process.argv.slice(2)
const shot = shotArg || (process.env.READER_SHOT ? process.env.READER_SHOT + '-' + url.split('/').pop() + '.png' : '')
;(async () => {
  const browser = await chromium.launch()
  const page = await browser.newPage({ viewport: { width: 800, height: 900 } })
  const errors = []
  page.on('pageerror', e => errors.push(String(e)))
  page.on('console', m => { if (m.type() === 'error') errors.push(m.text()) })
  await page.goto(url)
  const want = expected || ''
  let found = false
  for (let i = 0; i < 100 && !found; i++) {
    await page.waitForTimeout(200)
    for (const f of page.frames()) {
      if (f === page.mainFrame()) continue
      try {
        const t = await f.evaluate(() => document.body ? document.body.innerText : '')
        if (t.trim().length > 0 && t.includes(want)) found = true
      } catch (e) {}
    }
  }
  const msg = await page.$eval('#msg', m => m.hidden ? '' : m.textContent)
  if (!found) { console.log('no book text shown; message:', msg, 'errors:', errors); process.exit(1) }
  const where = await page.$eval('#where', e => e.textContent)
  await page.waitForTimeout(2500)
  const r = await page.request.get(positionUrl)
  const body = await r.text()
  if (shot) await page.screenshot({ path: shot })
  console.log('shown; where=', where, 'position', r.status(), body, 'errors', errors)
  await browser.close()
  if (r.status() !== 200 || !body.includes('epubcfi(')) process.exit(2)
  if (errors.length) process.exit(3)
})().catch(e => { console.log(e); process.exit(4) })
