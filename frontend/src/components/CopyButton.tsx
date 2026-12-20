import { useState } from 'react'

/**
 * Copies a command to the clipboard, and says so for a moment. Where the
 * clipboard API is refused (an insecure origin, some embedded views), it falls
 * back to a hidden textarea and the browser's copy command; the command beside
 * it also stays selectable by hand.
 */
export function CopyButton({ text, label }: { text: string; label?: string }) {
  const [state, setState] = useState<'idle' | 'copied' | 'failed'>('idle')
  const done = (ok: boolean) => {
    setState(ok ? 'copied' : 'failed')
    window.setTimeout(() => setState('idle'), 1500)
  }
  const fallback = () => {
    const area = document.createElement('textarea')
    area.value = text
    area.setAttribute('readonly', '')
    area.style.position = 'fixed'
    area.style.opacity = '0'
    document.body.appendChild(area)
    area.select()
    let ok = false
    try { ok = document.execCommand('copy') } catch { ok = false }
    area.remove()
    done(ok)
  }
  const copy = () => {
    if (navigator.clipboard?.writeText) navigator.clipboard.writeText(text).then(() => done(true), fallback)
    else fallback()
  }
  return (
    <button type="button" className="secondary" onClick={copy} aria-label={label ?? `Copy: ${text}`}
            style={{ fontSize: '0.72rem', padding: '2px 9px', flexShrink: 0 }}>
      <span aria-live="polite">{state === 'copied' ? 'Copied' : state === 'failed' ? 'Select it' : 'Copy'}</span>
    </button>
  )
}
