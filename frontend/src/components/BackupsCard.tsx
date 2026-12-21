import { useRef, useState } from 'react'
import { CopyButton } from './CopyButton'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { api } from '../api/client'
import type { BackupRestore, BackupResult, BackupSnapshot } from '../api/types'
import { Disclose } from './report/ReportParts'

const muted: React.CSSProperties = { color: 'var(--text-secondary)', fontSize: '0.78rem', lineHeight: 1.5 }
const cell: React.CSSProperties = { padding: '4px 8px', borderTop: '1px solid var(--hairline)' }

const REASON: Record<string, string> = {
  daily: 'daily',
  manual: 'Back up now',
  'before-reanalysis': 'before re-analysis',
  'before-restore': 'before a restore',
  'before-update': 'before an update',
  imported: 'older backup',
}

const SHOWN = 8

export function ago(iso: string | null): string {
  if (!iso) return 'never'
  const min = Math.max(0, Math.round((Date.now() - new Date(iso).getTime()) / 60000))
  if (min < 1) return 'just now'
  if (min < 60) return `${min} min ago`
  const h = Math.floor(min / 60)
  if (h < 48) return `${h} h ago`
  return `${Math.floor(h / 24)} days ago`
}

export function size(bytes: number): string {
  if (bytes < 1024 * 1024) return `${Math.max(1, Math.round(bytes / 1024))} KB`
  if (bytes < 1024 ** 3) return `${(bytes / 1024 ** 2).toFixed(1)} MB`
  return `${(bytes / 1024 ** 3).toFixed(2)} GB`
}

function resultText(r: BackupResult): string {
  if (!r.ok) return r.error ?? 'No backup was taken.'
  if (r.unchanged) return `Nothing has changed since ${r.file}, so that snapshot already holds this data.`
  return `Saved ${r.file}.`
}

/** Desktop app: how the last restore went, for a day after it. */
function RestoreNotice({ r }: { r: BackupRestore }) {
  return (
    <div role={r.ok ? 'status' : 'alert'} style={{
      margin: '4px 0 10px', padding: '10px 12px', ...muted,
      borderLeft: `2px solid ${r.ok ? 'var(--green)' : 'var(--loss-soft)'}`,
      background: r.ok ? 'rgba(127, 176, 140, 0.08)' : 'rgba(201, 129, 114, 0.08)',
    }}>
      {r.ok
        ? <>Restored <span className="mono">{r.file}</span> {ago(r.at)}. Your data from before is saved
            as <span className="mono">{r.undo}</span>: restoring it undoes this.</>
        : <>The restore of <span className="mono">{r.file}</span> did not happen: {r.error}. Your data is as it was.</>}
    </div>
  )
}

/** Desktop app: "Replace your current data with …?", inline, with the two choices. */
function Confirm({ what, busy, onYes, onNo }: { what: React.ReactNode; busy: boolean; onYes: () => void; onNo: () => void }) {
  // Tables set numbers in the mono face; a sentence is set in the page's own.
  return (
    <div role="group" aria-label="Confirm restore" style={{
      display: 'flex', flexDirection: 'column', gap: 8, padding: '8px 0', fontFamily: 'var(--font-display)',
    }}>
      <span style={muted}>
        Replace your current data with {what}? Praxis saves your current data as a snapshot first, then restarts
        with this one. It takes a minute or two.
      </span>
      <div style={{ display: 'flex', gap: 8 }}>
        <button className="solid" onClick={onYes} disabled={busy}>{busy ? 'Starting…' : 'Restore and restart'}</button>
        <button className="secondary" onClick={onNo} disabled={busy}>Cancel</button>
      </div>
    </div>
  )
}

function Command({ label, text }: { label: string; text: string }) {
  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 4 }}>
      <span style={muted}>{label}</span>
      <div style={{ display: 'flex', gap: 8, alignItems: 'center', minWidth: 0 }}>
        <code className="mono" style={{
          flex: 1, minWidth: 0, overflowX: 'auto', whiteSpace: 'nowrap', padding: '6px 8px',
          fontSize: '0.75rem', background: 'var(--surface-2, rgba(127,127,127,0.08))', borderRadius: 4,
        }}>{text}</code>
        <CopyButton text={text} label={`Copy: ${label}`} />
      </div>
    </div>
  )
}

/**
 * Settings → Backups. The backup service takes the snapshots; this shows what
 * it has done, asks for one now, and gives the restore commands. Nothing here
 * deletes a snapshot.
 */
export function BackupsCard() {
  const qc = useQueryClient()
  const { data: b } = useQuery({ queryKey: ['backups'], queryFn: api.backups.get, refetchInterval: 60_000 })
  const [all, setAll] = useState(false)
  const [result, setResult] = useState<BackupResult | null>(null)
  // desktop app: the snapshot or file waiting for "Restore and restart", and what happened
  const [asking, setAsking] = useState<string | null>(null)
  const [picked, setPicked] = useState<File | null>(null)
  const [restarting, setRestarting] = useState<string | null>(null)
  const [refused, setRefused] = useState<string | null>(null)
  const fileInput = useRef<HTMLInputElement>(null)

  const now = useMutation({
    mutationFn: api.backups.create,
    onSuccess: r => {
      setResult(r)
      qc.invalidateQueries({ queryKey: ['backups'] })
      qc.invalidateQueries({ queryKey: ['setup-status'] })
    },
    onError: e => setResult({ ok: false, file: null, unchanged: false, error: (e as Error).message }),
  })

  // Restore and import end with Praxis restarting: the window shows "Restoring your backup" and comes back here.
  const restore = useMutation({
    mutationFn: api.backups.restore,
    onSuccess: r => { setAsking(null); setRestarting(`Restarting Praxis to restore ${r.file}…`) },
    onError: e => setRefused((e as Error).message),
  })
  const importer = useMutation({
    mutationFn: api.backups.importFile,
    onSuccess: r => { setPicked(null); setRestarting(`Imported as ${r.file}. Restarting Praxis to restore it…`) },
    onError: e => setRefused((e as Error).message),
  })

  if (!b) return null
  // The desktop app takes its own backups and restores from here; the Docker installs give commands to copy.
  const desktop = b.install === 'desktop'
  const busy = restore.isPending || importer.isPending || restarting !== null
  const shown: BackupSnapshot[] = all ? b.snapshots : b.snapshots.slice(0, SHOWN)
  const target = b.latest?.file ?? 'praxis-YYYYMMDD-HHMMSS.sql.gz'
  const withFile = (c: string) => c.replace('{file}', target)
  const v = b.last_verification

  return (
    <section id="backups" className="card" aria-labelledby="backups-title">
      <h2 id="backups-title" style={{ fontSize: 'var(--fs-section)', marginBottom: 6 }}>Backups</h2>

      {desktop && b.last_restore && <RestoreNotice r={b.last_restore} />}
      {desktop && !b.service_running ? (
        <p style={muted}>Backups start a few minutes after Praxis opens: one a day, kept on this computer.</p>
      ) : !b.service_running ? (
        <div role="status" style={{
          margin: '4px 0 10px', padding: '10px 12px', borderLeft: '2px solid var(--loss-soft)',
          background: 'rgba(201, 129, 114, 0.08)', ...muted,
        }}>
          {b.count === 0 ? 'No backups yet: ' : `The last backup was ${ago(b.last_check_at)}, and `}
          the backup service is not running. Start it with{' '}
          <span className="mono">{b.docker ? 'docker compose -f docker/compose.yaml up -d backup' : 'docker compose up -d backup'}</span>.
        </div>
      ) : (
        <p style={muted}>
          Last backup <strong>{ago(b.last_check_at)}</strong>
          {b.last_check_result === 'unchanged' && b.latest && <> (no change since {ago(b.latest.taken_at)})</>}
          {' · '}<span className="mono">{b.count}</span> snapshot{b.count === 1 ? '' : 's'}
          {' · '}<span className="mono">{size(b.total_bytes)}</span>
          {v && (v.ok
            ? <> · test restore passed {ago(v.verified_at)}</>
            : <> · <span style={{ color: 'var(--red)' }}>test restore failed: {v.error}</span></>)}
        </p>
      )}
      {b.service_running && b.last_check_result === 'error' && (
        <p role="alert" style={{ ...muted, color: 'var(--red)', marginTop: 6 }}>The last backup failed: {b.last_error}</p>
      )}

      <div style={{ display: 'flex', gap: 8, alignItems: 'center', flexWrap: 'wrap', marginTop: 12 }}>
        <button className="secondary" onClick={() => { setResult(null); now.mutate() }}
                disabled={now.isPending || busy || (!desktop && !b.service_running)}>
          {now.isPending ? 'Backing up…' : 'Back up now'}
        </button>
        {desktop && (
          <>
            <button className="secondary" disabled={busy} onClick={() => fileInput.current?.click()}>
              Import a backup file
            </button>
            <input ref={fileInput} type="file" accept=".gz,application/gzip" hidden aria-label="Backup file to import"
                   onChange={e => {
                     const f = e.target.files?.[0] ?? null
                     e.target.value = ''
                     setRefused(null)
                     setAsking(null)
                     setPicked(f)
                   }} />
          </>
        )}
        {result && (
          <span role={result.ok ? 'status' : 'alert'} style={{ ...muted, color: result.ok ? undefined : 'var(--red)' }}>
            {resultText(result)}
          </span>
        )}
      </div>

      {picked && (
        <Confirm what={<span className="mono">{picked.name}</span>} busy={importer.isPending || restarting !== null}
                 onYes={() => { setRefused(null); importer.mutate(picked) }} onNo={() => setPicked(null)} />
      )}
      {restarting && <p role="status" style={{ ...muted, marginTop: 8 }}>{restarting}</p>}
      {refused && <p role="alert" style={{ ...muted, color: 'var(--red)', marginTop: 8 }}>{refused}</p>}

      <div style={{ marginTop: 10 }}>
        <Disclose summary="How backups work">
          {desktop
            ? <>Automatic once a day while Praxis is open, before every re-analysis, and before a new version first
                starts. A day with no changes adds no file. To bring your games over from a Docker install, import
                one of its snapshots (a <span className="mono">.sql.gz</span> file from its backups folder).</>
            : <>Automatic once a day while Docker is running, and before every re-analysis. A day with no changes
                adds no file.</>}
          {' '}Snapshots are never deleted, and they stay on this computer
          {b.dir && <>: <span className="mono">{b.dir}</span></>}.
        </Disclose>
      </div>

      {/* The status line above says how many, how big, how recent and whether a restore was
          tested; the list itself is one tap away. */}
      {b.snapshots.length > 0 && (
        <details data-disclose className="disclose" style={{ marginTop: 12 }}>
        <summary>Snapshots ({b.snapshots.length}), newest first</summary>
        <div style={{ overflowX: 'auto', marginTop: 8 }}>
          <table style={{ width: '100%', borderCollapse: 'collapse', fontSize: '0.78rem' }}>
            <thead>
              <tr style={{ color: 'var(--text-secondary)', textAlign: 'left' }}>
                <th scope="col" style={{ padding: '4px 8px', fontWeight: 500 }}>Taken</th>
                <th scope="col" style={{ padding: '4px 8px', fontWeight: 500 }}>Why</th>
                <th scope="col" style={{ padding: '4px 8px', fontWeight: 500, textAlign: 'right' }}>Size</th>
                <th scope="col" style={{ padding: '4px 8px', fontWeight: 500, textAlign: 'right' }}>Games</th>
                <th scope="col" style={{ padding: '4px 8px', fontWeight: 500 }}>Test restore</th>
                {desktop && <th scope="col" style={{ padding: '4px 8px' }}><span className="sr-only">Restore</span></th>}
              </tr>
            </thead>
            <tbody>
              {shown.map(s => (<FragmentRow key={s.file} open={asking === s.file} columns={desktop ? 6 : 5} confirm={
                  <Confirm what={s.taken_at ? <>the snapshot taken {new Date(s.taken_at).toLocaleString()}</>
                                          : <span className="mono">{s.file}</span>}
                           busy={restore.isPending || restarting !== null}
                           onYes={() => { setRefused(null); restore.mutate(s.file) }} onNo={() => setAsking(null)} />}>
                <tr data-scope={s.taken_at ? new Date(s.taken_at).toLocaleString() : s.file}>
                  <td style={cell} className="mono">
                    {s.taken_at ? new Date(s.taken_at).toLocaleString() : s.file}
                    {/* The file name was hover-only; the restore commands need it. */}
                    {s.taken_at && <div style={{ fontSize: '0.68rem', color: 'var(--text-tertiary)' }}>{s.file}</div>}
                  </td>
                  <td style={cell}>{REASON[s.reason] ?? s.reason}</td>
                  <td style={{ ...cell, textAlign: 'right' }} className="mono">{size(s.bytes)}</td>
                  <td style={{ ...cell, textAlign: 'right' }} className="mono">{s.games ?? '–'}</td>
                  <td style={cell}>{s.verified ? <span style={{ color: 'var(--green)' }}>✓ passed</span> : ''}</td>
                  {desktop && (
                    <td style={{ ...cell, textAlign: 'right' }}>
                      <button className="secondary" style={{ fontSize: '0.72rem', padding: '2px 10px' }} disabled={busy}
                              aria-label={`Restore ${s.file}`}
                              onClick={() => { setRefused(null); setPicked(null); setAsking(asking === s.file ? null : s.file) }}>
                        Restore
                      </button>
                    </td>
                  )}
                </tr>
              </FragmentRow>))}
            </tbody>
          </table>
          {b.snapshots.length > SHOWN && (
            <button className="secondary" onClick={() => setAll(!all)} style={{ marginTop: 8, fontSize: '0.75rem' }}>
              {all ? 'Show fewer' : `Show all ${b.snapshots.length}`}
            </button>
          )}
        </div>
        </details>
      )}

      {desktop ? (
        <div style={{ marginTop: 10 }}>
          <Disclose summary="How to restore">
            Open the list of snapshots and choose Restore beside one. Praxis first saves your current data as a new
            snapshot, loads the one you chose beside it and checks every table, and only then swaps it in and
            restarts. Restoring the snapshot it saved undoes it.
          </Disclose>
        </div>
      ) : (
      <details data-disclose className="disclose" style={{ marginTop: 10 }}>
        <summary>How to restore</summary>
        <div style={{ display: 'flex', flexDirection: 'column', gap: 10, marginTop: 10 }}>
          <p style={muted}>
            Run from the Praxis folder. A restore first saves the current data, checks every table of the snapshot,
            and prints the command that undoes it.{' '}
            {b.docker ? 'The script stops and restarts the app.' : 'Stop the backend in IntelliJ first, and start it afterwards.'}
            {b.latest && <> These use the newest snapshot; put another file name in its place.</>}
          </p>
          <Command label="Replace the current data (Git Bash, macOS, Linux)" text={withFile(b.commands.restore)} />
          <Command label="Look at an old snapshot without touching the current data (database praxis_restore)"
                   text={withFile(b.commands.restore_side)} />
          <Command label={`Windows PowerShell${b.docker ? ' (stop the app first)' : ''}`}
                   text={withFile(b.commands.restore_direct)} />
          <Command label="List every snapshot" text={b.commands.list} />
        </div>
      </details>
      )}
    </section>
  )
}

/** A snapshot's row, and below it, when open, the confirmation across the whole table. */
function FragmentRow({ open, columns, confirm, children }:
  { open: boolean; columns: number; confirm: React.ReactNode; children: React.ReactNode }) {
  return (
    <>
      {children}
      {open && <tr><td colSpan={columns} style={{ padding: '0 8px' }}>{confirm}</td></tr>}
    </>
  )
}
