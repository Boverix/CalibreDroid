// Calibredroid's in-browser reader: a small interface around foliate-js (MIT,
// https://github.com/johnfactotum/foliate-js). The page gives the book in data-* attributes.
import './foliate/view.js'

const $ = id => document.getElementById(id)
const cfg = document.body.dataset
const positionUrl = `/reader-position/${cfg.book}/${cfg.format}`
const prefsKey = 'calibredroid-reader'
const prefs = Object.assign({ size: 100, dark: matchMedia('(prefers-color-scheme: dark)').matches },
    JSON.parse(localStorage.getItem(prefsKey) || '{}'))
const localKey = `calibredroid-pos:${cfg.library}:${cfg.book}:${cfg.format}`

const message = (text, error) => {
    const m = $('msg')
    m.textContent = text
    m.className = error ? 'e' : ''
    m.hidden = !text
}

const css = () => `
    html { color-scheme: ${prefs.dark ? 'dark' : 'light'}; }
    ${prefs.dark ? 'html, body { background: #1b1c1e !important; color: #ddd !important; } a:link { color: #a9c7e8 !important; }' : ''}
    html { font-size: ${prefs.size}% !important; }
    p, li, blockquote, dd { line-height: 1.5; }
`

async function loadPosition() {
    let local = null
    try { local = JSON.parse(localStorage.getItem(localKey) || 'null') } catch (e) { /* ignore */ }
    try {
        const r = await fetch(positionUrl, { headers: { Accept: 'application/json' } })
        if (r.ok) {
            const remote = await r.json()
            if (remote.cfi && (!local || (remote.timestamp || 0) > (local.timestamp || 0))) return remote
        }
    } catch (e) { /* offline or no permission: use the local position */ }
    return local
}

let saveTimer = null
let canSave = cfg.canSave === 'true'
function savePosition(cfi, fraction) {
    const p = { cfi, fraction, timestamp: Math.floor(Date.now() / 1000) }
    localStorage.setItem(localKey, JSON.stringify(p))
    if (!canSave) return
    clearTimeout(saveTimer)
    saveTimer = setTimeout(() => {
        fetch(positionUrl, { method: 'PUT', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(p) })
            .then(r => { if (r.status === 403) canSave = false })
            .catch(() => {})
    }, 1500)
}

function buildToc(view, toc) {
    const box = $('toc')
    const links = []
    const add = (items, level) => {
        for (const item of items || []) {
            const a = document.createElement('a')
            a.href = '#'
            a.textContent = item.label?.trim() || '…'
            a.className = 'l' + Math.min(level, 3)
            a.dataset.href = item.href || ''
            a.addEventListener('click', e => {
                e.preventDefault()
                box.classList.remove('show')
                if (item.href) view.goTo(item.href).catch(console.error)
            })
            box.append(a)
            links.push(a)
            add(item.subitems, level + 1)
        }
    }
    add(toc, 0)
    $('toc-button').hidden = links.length === 0
    return href => links.forEach(a => a.classList.toggle('cur', a.dataset.href === href))
}

async function main() {
    document.body.classList.toggle('dark', prefs.dark)
    message('Loading the book…')
    const response = await fetch(cfg.src)
    if (!response.ok) throw new Error(`The book could not be loaded (${response.status})`)
    const blob = await response.blob()
    const file = new File([blob], cfg.filename, { type: blob.type })

    const view = document.createElement('foliate-view')
    $('view').append(view)
    await view.open(file)
    message('')
    const { book } = view
    // A broken resource in the book should not stop the reader.
    book.transformTarget?.addEventListener('data', ({ detail }) => {
        detail.data = Promise.resolve(detail.data).catch(() => '')
    })
    const title = (typeof book.metadata?.title === 'string' ? book.metadata.title : null) || cfg.title
    document.title = title
    $('title').textContent = title
    const applyStyles = () => {
        document.body.classList.toggle('dark', prefs.dark)
        view.renderer.setStyles?.(css())
        localStorage.setItem(prefsKey, JSON.stringify(prefs))
    }
    applyStyles()

    const markToc = buildToc(view, book.toc)
    const slider = $('progress')
    slider.dir = book.dir || 'ltr'
    slider.addEventListener('change', e => view.goToFraction(parseFloat(e.target.value)))
    view.addEventListener('relocate', ({ detail }) => {
        const { fraction, tocItem, cfi } = detail
        slider.value = fraction
        $('where').textContent = `${Math.round(fraction * 100)}%` + (tocItem?.label ? ` · ${tocItem.label.trim()}` : '')
        if (tocItem?.href) markToc(tocItem.href)
        if (cfi) savePosition(cfi, fraction)
    })

    const keys = e => {
        if (e.target?.tagName === 'INPUT') return
        if (e.key === 'ArrowLeft' || e.key === 'PageUp') view.goLeft()
        else if (e.key === 'ArrowRight' || e.key === 'PageDown' || e.key === ' ') view.goRight()
    }
    document.addEventListener('keydown', keys)
    view.addEventListener('load', ({ detail: { doc } }) => doc.addEventListener('keydown', keys))

    $('prev').addEventListener('click', () => view.goLeft())
    $('next').addEventListener('click', () => view.goRight())
    $('toc-button').addEventListener('click', () => $('toc').classList.toggle('show'))
    $('smaller').addEventListener('click', () => { prefs.size = Math.max(60, prefs.size - 10); applyStyles() })
    $('larger').addEventListener('click', () => { prefs.size = Math.min(250, prefs.size + 10); applyStyles() })
    $('theme').addEventListener('click', () => { prefs.dark = !prefs.dark; applyStyles() })

    const saved = await loadPosition()
    await view.init({ lastLocation: saved?.cfi || null, showTextStart: !saved })
    window.calibredroidReader = view
}

main().catch(e => { console.error(e); message(e.message || String(e), true) })
