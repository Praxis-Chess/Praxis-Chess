import { Component, type ReactNode } from 'react'
import { useLocation } from 'react-router-dom'
import { logPageError } from '../lib/pageLog'
import { sampleOn } from '../sample/sampleMode'

/**
 * Keeps an error where it happened. Without one, React removes the whole app on
 * the first error in any component: a black window with no menu and no way back.
 *
 * `fallback` replaces what failed (null: nothing). Without it, a card says so.
 */
export class ErrorBoundary extends Component<
  { children: ReactNode; fallback?: ReactNode },
  { error: Error | null }
> {
  state: { error: Error | null } = { error: null }

  static getDerivedStateFromError(e: unknown) {
    return { error: e instanceof Error ? e : new Error(String(e)) }
  }

  componentDidCatch(error: unknown) {
    logPageError('page', error, sampleOn())
  }

  render() {
    const { error } = this.state
    if (!error) return this.props.children
    if (this.props.fallback !== undefined) return this.props.fallback
    return (
      <section role="alert" className="card" aria-labelledby="page-error-title"
               style={{ maxWidth: 540, margin: '32px auto', display: 'flex', flexDirection: 'column', gap: 10 }}>
        <h1 id="page-error-title" style={{ fontSize: 'var(--fs-section)' }}>This page could not be shown</h1>
        <p style={{ color: 'var(--text-secondary)', fontSize: '0.82rem', lineHeight: 1.5 }}>
          Something went wrong while drawing it. Your games and settings are not affected,
          and the details are in the log.
        </p>
        <p className="mono" style={{ color: 'var(--text-tertiary)', fontSize: '0.74rem', overflowWrap: 'anywhere' }}>
          {error.message}
        </p>
        <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap' }}>
          <button className="solid" onClick={() => this.setState({ error: null })}>Try again</button>
          {/* A full load, not a router link: it also works when the router itself is what failed. */}
          <button className="secondary" onClick={() => window.location.assign('/')}>Go to Today</button>
        </div>
      </section>
    )
  }
}

/** One page's boundary: going to another page starts afresh. */
export function PageBoundary({ children }: { children: ReactNode }) {
  const { pathname } = useLocation()
  return <ErrorBoundary key={pathname}>{children}</ErrorBoundary>
}
