import { useMutation, useQuery } from '@tanstack/react-query'
import { api } from '../api/client'

const muted: React.CSSProperties = { color: 'var(--text-secondary)', fontSize: '0.78rem', lineHeight: 1.5 }

/** Settings → Logs, desktop app only: what Praxis writes down to explain a problem, and the folder it is in. */
export function LogsCard() {
  const { data: setup } = useQuery({ queryKey: ['setup-status'], queryFn: api.setup.status })
  const open = useMutation({ mutationFn: api.setup.openLogs })
  if (setup?.install !== 'desktop') return null

  return (
    <section className="card" aria-labelledby="logs-title">
      <h2 id="logs-title" style={{ fontSize: 'var(--fs-section)', marginBottom: 10 }}>Logs</h2>
      <div style={{ display: 'flex', flexDirection: 'column', gap: 10, fontSize: '0.8rem' }}>
        <p style={{ margin: 0 }}>
          When something goes wrong, the reason is written here: errors in a page, actions that failed, the engine, the
          database and the AI.
        </p>
        <div>
          <button className="secondary" disabled={open.isPending} onClick={() => open.mutate()}>Open logs folder</button>
        </div>
        {open.isError && <p role="alert" style={{ ...muted, margin: 0 }}>{open.error.message}</p>}
        <p style={{ ...muted, margin: 0 }}>
          The logs stay on this computer; Praxis sends them to nobody. They can name your Chess.com user and folders, so
          look through a log before you share it.
        </p>
      </div>
    </section>
  )
}
