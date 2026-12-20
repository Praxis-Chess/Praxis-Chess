import type { ReactNode } from 'react'

/** The neutral outline a locked thing shows under the frost: its shape, never its figures. */
export type FrostShape = 'bars' | 'line' | 'tiles' | 'answer'

const BARS = [46, 70, 38, 84, 58, 66, 50]

function Shape({ shape }: { shape: FrostShape }) {
  if (shape === 'bars') {
    return (
      <div style={{ display: 'flex', alignItems: 'flex-end', gap: 12, height: 150 }}>
        {BARS.map((h, i) => <div key={i} className="frost-block" style={{ flex: 1, height: `${h}%` }} />)}
      </div>
    )
  }
  if (shape === 'line') {
    return (
      <svg viewBox="0 0 400 140" preserveAspectRatio="none" style={{ width: '100%', height: 170, display: 'block' }}>
        <polyline points="0,96 40,88 80,100 120,70 160,78 200,52 240,64 280,40 320,58 360,36 400,44"
                  fill="none" stroke="rgba(255,255,255,0.28)" strokeWidth="5" strokeLinejoin="round" />
      </svg>
    )
  }
  if (shape === 'tiles') {
    return (
      <div style={{ display: 'grid', gridTemplateColumns: 'repeat(3, minmax(0, 1fr))', gap: 12 }}>
        {[0, 1, 2].map(i => (
          <div key={i} style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
            <div className="frost-block" style={{ height: 10, width: '45%' }} />
            <div className="frost-block" style={{ height: 16, width: '85%' }} />
            <div className="frost-block" style={{ height: 64 }} />
          </div>
        ))}
      </div>
    )
  }
  // 'answer': a move, two lines of explanation, the four ratings.
  return (
    <div style={{ display: 'flex', flexDirection: 'column', alignItems: 'center', gap: 10 }}>
      <div className="frost-block" style={{ height: 18, width: 120 }} />
      <div className="frost-block" style={{ height: 10, width: '92%' }} />
      <div className="frost-block" style={{ height: 10, width: '78%' }} />
      <div style={{ display: 'flex', gap: 10, width: '100%', marginTop: 8 }}>
        {[0, 1, 2, 3].map(i => <div key={i} className="frost-block" style={{ flex: 1, height: 44 }} />)}
      </div>
    </div>
  )
}

/**
 * Something not open yet, under frosted glass (calm refresh, step 3).
 *
 * Locked, it shows a neutral outline of what will be here, blurred, with what
 * opens it on top. The outline is a shape only: never the real figures or the
 * answer, which would be readable through the frost, by a screen reader, or in
 * the page source. Open, the children clear in from the frost.
 *
 * @param progress how far along the unlock is, e.g. 3 of 5 games
 * @param action   a control on the frost (the drill's Show answer)
 */
export function Frosted({ locked, shape, label, title, detail, progress, action, children }: {
  locked: boolean
  shape: FrostShape
  label: string
  title?: ReactNode
  detail?: ReactNode
  /** @param quiet the page already says the count: the bar alone, its count for screen readers */
  progress?: { done: number; of: number; unit: string; quiet?: boolean }
  action?: ReactNode
  children?: ReactNode
}) {
  if (!locked) return <div className="unfrost">{children}</div>
  const pct = progress ? Math.min(100, Math.round((progress.done / Math.max(1, progress.of)) * 100)) : 0
  return (
    <div className="frost" role="group" aria-label={label}>
      <div className="frost-shape" aria-hidden="true"><Shape shape={shape} /></div>
      <div className="frost-veil">
        {title && <span style={{ fontSize: '0.95rem', fontWeight: 600, color: 'var(--text-primary)' }}>{title}</span>}
        {detail && <span style={{ fontSize: '0.8rem', color: 'var(--text-secondary)', maxWidth: 420, lineHeight: 1.5 }}>{detail}</span>}
        {progress && (
          <span style={{ display: 'flex', flexDirection: 'column', alignItems: 'center', gap: 6, width: 220, marginTop: 4 }}>
            <span className="frost-track" role="progressbar" aria-valuemin={0} aria-valuemax={progress.of}
                  aria-valuenow={Math.min(progress.done, progress.of)} aria-label={`${progress.done} of ${progress.of} ${progress.unit}`}>
              <span style={{ width: `${pct}%` }} />
            </span>
            {!progress.quiet && (
              <span className="mono" style={{ fontSize: '0.7rem', color: 'var(--text-tertiary)' }}>
                {progress.done} of {progress.of} {progress.unit}
              </span>
            )}
          </span>
        )}
        {action}
      </div>
    </div>
  )
}
