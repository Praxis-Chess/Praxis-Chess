/**
 * Errors in the page, sent to the app's own log (`/api/client-log`), so that a
 * page that broke can be explained afterwards. It goes to the Praxis server on
 * this computer and no further, and holds the error and the page's path: never
 * the query, and nothing the player typed.
 */

// Taken before sample mode replaces fetch: its errors belong in the log too.
const send = window.fetch.bind(window)

const AGAIN_MS = 10_000
const last = new Map<string, number>()

/** Not errors of the app: a request it cancelled itself, and a layout notice of the browser's. */
function noise(e: { name?: string; message: string }): boolean {
  return e.name === 'AbortError' || e.message.startsWith('ResizeObserver loop')
}

/** `kind`: "page" for a page that could not be drawn, "script" for any other uncaught error. */
export function logPageError(kind: 'page' | 'script', thrown: unknown, sample: boolean): void {
  const e = thrown instanceof Error ? thrown : new Error(String(thrown))
  if (noise(e)) return
  // React reports one error more than once, and a failing loop reports it without end.
  const now = Date.now()
  const key = `${window.location.pathname} ${e.message}`
  if (now - (last.get(key) ?? 0) < AGAIN_MS) return
  last.set(key, now)
  send('/api/client-log', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    keepalive: true,   // also when the page is being left
    body: JSON.stringify({
      kind, message: (e.message || e.name).slice(0, 500), stack: e.stack?.slice(0, 4000) ?? null,
      page: window.location.pathname, sample,
    }),
  }).catch(() => { /* the server is gone: there is nobody to tell */ })
}

/** Every error nothing else caught. */
export function watchPageErrors(sample: () => boolean): void {
  window.addEventListener('error', e => logPageError('script', e.error ?? e.message, sample()))
  window.addEventListener('unhandledrejection', e => logPageError('script', e.reason, sample()))
}
