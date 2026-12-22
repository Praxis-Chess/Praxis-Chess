import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { api } from '../api/client'
import type { UpdateStatus } from '../api/types'

const muted: React.CSSProperties = { color: 'var(--text-secondary)', fontSize: '0.78rem', lineHeight: 1.5 }

function day(iso: string): string {
  return new Date(iso).toLocaleDateString(undefined, { day: 'numeric', month: 'long', year: 'numeric' })
}

function when(iso: string): string {
  return new Date(iso).toLocaleString(undefined, { dateStyle: 'medium', timeStyle: 'short' })
}

/**
 * Settings → Updates, desktop app only: whether a newer Praxis Chess is out. The
 * app asks GitHub's public releases list at most once a day while Settings is
 * open; nothing downloads or installs by itself, the button opens the release page.
 */
export function UpdatesCard() {
  const qc = useQueryClient()
  const { data: setup } = useQuery({ queryKey: ['setup-status'], queryFn: api.setup.status })
  const { data: u } = useQuery({
    queryKey: ['setup-update'],
    queryFn: api.setup.update.get,
    enabled: setup?.install === 'desktop',
    refetchInterval: q => (q.state.data?.checking ? 1500 : false),
  })
  const keep = (s: UpdateStatus) => qc.setQueryData(['setup-update'], s)
  const check = useMutation({ mutationFn: api.setup.update.check, onSuccess: keep })
  const auto = useMutation({ mutationFn: api.setup.update.auto, onSuccess: keep })
  if (setup?.install !== 'desktop' || !u) return null

  const busy = u.checking || check.isPending || auto.isPending
  const newer = u.newer && u.latest

  return (
    <section className="card" aria-labelledby="updates-title">
      <h2 id="updates-title" style={{ fontSize: 'var(--fs-section)', marginBottom: 10 }}>Updates</h2>

      <div style={{ display: 'flex', flexDirection: 'column', gap: 10, fontSize: '0.8rem' }}>
        <p style={{ margin: 0 }}>
          {u.current ? `This is Praxis Chess ${u.current}.` : 'This is a development build.'}
          {!newer && u.latest && u.current && !u.error && ' It is the latest version.'}
        </p>

        {newer && (
          <div role="status" style={{ display: 'flex', flexDirection: 'column', gap: 8, padding: '10px 12px',
                                      border: '1px solid var(--border)', borderRadius: 6 }}>
            <p style={{ margin: 0 }}>
              <strong>Praxis Chess {newer.version} is out</strong>
              {newer.published && <> (published {day(newer.published)})</>}.
            </p>
            <p style={{ ...muted, margin: 0 }}>
              Download the installer from the release page and run it: it stops Praxis, installs over this version and
              keeps your games, settings and backups.
            </p>
            <div>
              <button className="solid" onClick={() => window.open(newer.url, '_blank', 'noopener,noreferrer')}>
                Open the release page
              </button>
            </div>
          </div>
        )}

        {u.checking && <p style={{ ...muted, margin: 0 }}>Checking…</p>}
        {!u.checking && u.error && <p style={{ ...muted, margin: 0 }}>Could not check: {u.error}.</p>}
        {!u.checking && !u.error && u.checked_at && !u.latest && (
          <p style={{ ...muted, margin: 0 }}>No release with the Windows installer yet.</p>
        )}

        <div style={{ display: 'flex', gap: 14, flexWrap: 'wrap', alignItems: 'center' }}>
          <label style={{ display: 'flex', gap: 8, alignItems: 'center' }}>
            <input type="checkbox" checked={u.check} disabled={auto.isPending}
                   onChange={e => auto.mutate(e.target.checked)} />
            Check for new versions once a day
          </label>
          <button className="secondary" disabled={busy} onClick={() => check.mutate()}>
            {u.checking ? 'Checking…' : 'Check now'}
          </button>
          {u.checked_at && !u.checking && <span style={muted}>Last checked {when(u.checked_at)}</span>}
        </div>

        <p style={{ ...muted, margin: 0 }}>
          Praxis reads the public list of releases on GitHub; nothing about you or your games is sent. Updates never
          install by themselves.
        </p>
      </div>
    </section>
  )
}
