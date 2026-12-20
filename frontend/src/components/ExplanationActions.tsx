import { useState } from 'react'
import { GoLink } from './GoLink'
import { useLocation } from 'react-router-dom'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { api } from '../api/client'
import type { Card } from '../api/types'
import { uciToSan } from './san'
import { dayMonth } from './report/ReportParts'

/**
 * The question Ask Prax is handed for one drill position. It names the
 * position and both moves, and asks for the engine, so the answer is worked
 * out from the position itself rather than repeating the card's diagnosis.
 */
export function positionQuestion(card: Card): string {
  const best = card.better_move ? uciToSan(card.fen_position, card.better_move) : null
  return `In this position (FEN ${card.fen_position}), I played ${card.move_played}`
    + (best ? ` and the engine's best move was ${best}` : '')
    + `. Run analyze_position on this FEN with my move ${card.move_played}. What did ${card.move_played} allow,`
    + ` which pieces did it lose`
    + (best ? `, and why is ${best} better?` : '?')
}

/**
 * Below a revealed drill card: ask Prax to look at the position again, or say
 * the explanation is wrong. A dispute is recorded with the text that was shown
 * and an optional note, and listed on the Rule validation page for review.
 */
export function ExplanationActions({ card }: { card: Card }) {
  const [open, setOpen] = useState(false)
  const [note, setNote] = useState('')
  const location = useLocation()
  const qc = useQueryClient()
  const send = useMutation({
    mutationFn: () => api.disputes.create({
      game_id: card.game_id!, ply: card.ply!, move_played: card.move_played,
      explanation: card.explanation, note: note.trim() || null,
    }),
    onSuccess: () => { setOpen(false); qc.invalidateQueries({ queryKey: ['disputes'] }) },
  })
  const canDispute = !!card.game_id && card.ply != null && !!card.explanation

  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 8, alignItems: 'center', marginBottom: 18 }}>
      <div style={{ display: 'flex', gap: 16, flexWrap: 'wrap', justifyContent: 'center', fontSize: '0.78rem' }}>
        <GoLink to="/ask" state={{ question: positionQuestion(card), returnTo: location.pathname + location.search }}>
          Ask Prax about this position
        </GoLink>
        {canDispute && !send.isSuccess && (
          <button type="button" className="link" aria-expanded={open} onClick={() => setOpen(o => !o)}>
            This explanation is wrong
          </button>
        )}
        {send.isSuccess && <span role="status" style={{ color: 'var(--text-secondary)' }}>Saved for review</span>}
      </div>
      {open && (
        <form style={{ display: 'flex', flexDirection: 'column', gap: 8, width: '100%', maxWidth: 380 }}
              onSubmit={e => { e.preventDefault(); send.mutate() }}>
          <label htmlFor={`dispute-${card.id}`} style={{ fontSize: '0.75rem', color: 'var(--text-secondary)', textAlign: 'left' }}>
            What is wrong with it? (optional)
          </label>
          <textarea id={`dispute-${card.id}`} rows={3} value={note} onChange={e => setNote(e.target.value)} maxLength={4000}
                    placeholder="e.g. It is not a fork: the move lets White take the queen."
                    style={{ resize: 'vertical', background: 'var(--surface-2)', border: '1px solid var(--hairline-strong)',
                             borderRadius: 4, color: 'var(--text-primary)', padding: '8px 10px', fontFamily: 'inherit', fontSize: '0.8rem' }} />
          <div style={{ display: 'flex', gap: 8, justifyContent: 'flex-end' }}>
            <button type="button" className="secondary" onClick={() => setOpen(false)} style={{ fontSize: '0.75rem', padding: '4px 10px' }}>Cancel</button>
            <button type="submit" disabled={send.isPending} style={{ fontSize: '0.75rem', padding: '4px 10px' }}>
              {send.isPending ? 'Saving…' : 'Report it'}
            </button>
          </div>
          {send.isError && <p role="alert" style={{ margin: 0, fontSize: '0.75rem', color: 'var(--red)' }}>Could not save it: {(send.error as Error).message}</p>}
        </form>
      )}
    </div>
  )
}

/** Rule validation: the explanations you reported, newest first. */
export function Disputes() {
  const { data } = useQuery({ queryKey: ['disputes'], queryFn: api.disputes.list })
  if (!data || data.length === 0) return null
  return (
    <section className="card" aria-label="Explanations you reported" style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
      <h2 style={{ margin: 0 }}>Explanations you reported</h2>
      <p className="muted" style={{ margin: 0 }}>Each one is a place the rules or the commentary named the wrong reason. Open the game to check it against the engine.</p>
      <ul style={{ listStyle: 'none', margin: 0, padding: 0, display: 'flex', flexDirection: 'column', gap: 10 }}>
        {data.map(d => (
          <li key={d.id} style={{ borderTop: '1px solid var(--hairline)', paddingTop: 10, display: 'grid', gap: 4 }}>
            <span style={{ display: 'flex', gap: 12, flexWrap: 'wrap', alignItems: 'baseline', fontSize: '0.82rem' }}>
              <strong className="mono">{d.move_played ?? '—'}</strong>
              <span className="mono" style={{ color: 'var(--text-tertiary)', fontSize: '0.74rem' }}>{dayMonth(new Date(d.created_at))}</span>
              <GoLink to={`/games/${d.game_id}?ply=${d.ply}`} style={{ marginLeft: 'auto', fontSize: '0.75rem' }}>Open the game</GoLink>
            </span>
            {d.explanation && <span style={{ fontSize: '0.8rem', color: 'var(--text-secondary)' }}>Shown: {d.explanation}</span>}
            {d.note && <span style={{ fontSize: '0.8rem' }}>Your note: {d.note}</span>}
          </li>
        ))}
      </ul>
    </section>
  )
}
