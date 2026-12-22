import { useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { api } from '../api/client'
import type { AiPlan } from '../api/types'
import { gb, ModelRow } from './SetupChecklist'

const muted: React.CSSProperties = { color: 'var(--text-secondary)', fontSize: '0.78rem', lineHeight: 1.5 }

const SOURCE: Record<AiPlan['ollama']['source'], string> = {
  SHARED: 'the Ollama already running on this PC',
  INSTALLED: 'the Ollama installed on this PC, with its models',
  PRIVATE: "Praxis's own copy of Ollama",
  NONE: '',
}

/** "2.5 GB", or "size unknown" for a model Ollama has not sized yet. */
function size(bytes: number): string {
  return bytes > 0 ? `${gb(bytes)} GB` : 'size unknown'
}

/**
 * The desktop app's AI: Ollama and the models, set up with buttons and real sizes.
 * Nothing downloads until "Set up AI" is clicked.
 *
 * "today": a card on Today while the question is open (not answered with Later or
 * Not on this PC) or while the downloads run.
 * "settings": a section of Settings → AI models, always there: the same choices,
 * the progress, and "Remove AI files" for Praxis's own copy.
 */
export function AiSetupCard({ place }: { place: 'today' | 'settings' }) {
  const qc = useQueryClient()
  const { data: setup } = useQuery({ queryKey: ['setup-status'], queryFn: api.setup.status })
  const desktop = setup?.install === 'desktop'
  const { data: plan } = useQuery({
    queryKey: ['setup-ai'],
    queryFn: api.setup.ai.get,
    enabled: desktop,
    refetchInterval: q => (q.state.data?.state === 'working' ? 2000 : 30_000),
  })
  const [removing, setRemoving] = useState(false)
  const [problem, setProblem] = useState<string | null>(null)

  const refresh = (p?: AiPlan) => {
    if (p) qc.setQueryData(['setup-ai'], p)
    qc.invalidateQueries({ queryKey: ['setup-ai'] })
    qc.invalidateQueries({ queryKey: ['setup-status'] })
    qc.invalidateQueries({ queryKey: ['settings-ai'] })
  }
  const start = useMutation({ mutationFn: api.setup.ai.start, onSuccess: refresh, onError: e => setProblem((e as Error).message) })
  const choose = useMutation({ mutationFn: api.setup.ai.choose, onSuccess: refresh })
  const remove = useMutation({
    mutationFn: api.setup.ai.remove,
    onSuccess: () => { setRemoving(false); refresh() },
    onError: e => setProblem((e as Error).message),
  })

  if (!desktop || !plan) return null
  const open = plan.state === 'needed' && plan.choice === 'ASK'
  if (place === 'today' && !open && plan.state !== 'working') return null

  const short = plan.free_bytes >= 0 && plan.free_bytes < plan.need_bytes
  const failed = plan.rows.some(r => r.state === 'failed')
  const busy = start.isPending || choose.isPending || remove.isPending

  const body = (
    <>
      {plan.state === 'working' && (
        <>
          <p style={muted}>You can go on using Praxis meanwhile. Closing it pauses the downloads; they resume next time.</p>
          <ul style={{ listStyle: 'none', padding: 0, margin: '10px 0 0', display: 'flex', flexDirection: 'column', gap: 10 }}>
            {plan.rows.map(m => <ModelRow key={m.name} m={m} />)}
          </ul>
        </>
      )}

      {plan.state === 'needed' && (
        <>
          <p style={muted}>
            Explanations, the pattern report, Ask Prax and checked commentary run on AI models on this computer.
            Engine analysis, sync and drills work without them.
            {plan.ollama.running && <> Praxis uses {SOURCE[plan.ollama.source]}.</>}
            {plan.ollama.too_old && !plan.ollama.running && <> The Ollama on this PC is older than Praxis needs, so it brings its own.</>}
          </p>
          <ul style={{ listStyle: 'none', padding: 0, margin: '10px 0 0', display: 'flex', flexDirection: 'column', gap: 6 }}>
            {plan.downloads.map(d => (
              <li key={d.name} style={{ display: 'flex', justifyContent: 'space-between', gap: 12, fontSize: '0.8rem', flexWrap: 'wrap' }}>
                <span style={{ minWidth: 0 }}>
                  <span className="mono">{d.name}</span>
                  <span style={{ color: 'var(--text-tertiary)' }}> · {d.role}</span>
                </span>
                <span className="mono" style={{ color: 'var(--text-secondary)', whiteSpace: 'nowrap' }}>{size(d.bytes)}</span>
              </li>
            ))}
          </ul>
          <p style={{ ...muted, marginTop: 8 }}>
            <span className="mono">{gb(plan.total_bytes)} GB</span> to download.
            {plan.free_bytes >= 0 && <> Needs <span className="mono">{gb(plan.need_bytes)} GB</span> free;
              this drive has <span className="mono">{gb(plan.free_bytes)} GB</span>.</>}
          </p>
          {short && (
            <p role="alert" style={{ ...muted, color: 'var(--red)', marginTop: 4 }}>
              Not enough free space. Free some up, then set up AI.
            </p>
          )}
          {failed && (
            <ul style={{ listStyle: 'none', padding: 0, margin: '10px 0 0', display: 'flex', flexDirection: 'column', gap: 10 }}>
              {plan.rows.filter(r => r.state === 'failed').map(m => <ModelRow key={m.name} m={m} />)}
            </ul>
          )}
          <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap', marginTop: 12 }}>
            <button className="solid" disabled={busy || short} onClick={() => { setProblem(null); start.mutate() }}>
              {failed ? 'Try again' : 'Set up AI'}
            </button>
            {place === 'today' && (
              <button className="secondary" disabled={busy} onClick={() => choose.mutate('later')}>Later</button>
            )}
            <button className="secondary" disabled={busy} onClick={() => choose.mutate('never')}>Not on this PC</button>
          </div>
        </>
      )}

      {plan.state === 'off' && (
        <div style={{ display: 'flex', gap: 12, alignItems: 'center', flexWrap: 'wrap' }}>
          <span style={muted}>AI is off on this PC. Engine analysis, sync and drills work as usual.</span>
          <button className="secondary" disabled={busy} onClick={() => choose.mutate('ask')}>Set up AI…</button>
        </div>
      )}

      {plan.state === 'ready' && (
        <p style={muted}>
          Ready: {SOURCE[plan.ollama.source]}
          {plan.ollama.version && <>, version <span className="mono">{plan.ollama.version}</span></>}.
        </p>
      )}

      {place === 'settings' && plan.removable > 0 && plan.state !== 'working' && (
        <div style={{ marginTop: 10, display: 'flex', flexDirection: 'column', gap: 8 }}>
          {!removing ? (
            <button className="secondary" style={{ alignSelf: 'flex-start' }} disabled={busy} onClick={() => setRemoving(true)}>
              Remove AI files ({gb(plan.removable)} GB)
            </button>
          ) : (
            <div role="group" aria-label="Confirm removing AI files" style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
              <span style={muted}>
                Delete Praxis's own Ollama and its models ({gb(plan.removable)} GB)? An Ollama you installed yourself is not
                touched. AI features stop until you set them up again.
              </span>
              <div style={{ display: 'flex', gap: 8 }}>
                <button className="solid" disabled={busy} onClick={() => remove.mutate()}>
                  {remove.isPending ? 'Removing…' : 'Remove'}
                </button>
                <button className="secondary" disabled={busy} onClick={() => setRemoving(false)}>Cancel</button>
              </div>
            </div>
          )}
        </div>
      )}

      {(problem || (plan.error && plan.state !== 'working')) && (
        <p role="alert" style={{ ...muted, color: 'var(--red)', marginTop: 8 }}>{problem ?? plan.error}</p>
      )}
    </>
  )

  if (place === 'settings') {
    return (
      <div aria-label="AI on this PC" role="region" style={{ marginTop: 14, borderTop: '1px solid var(--hairline)', paddingTop: 12 }}>
        {body}
      </div>
    )
  }
  return (
    <section className="card" aria-labelledby="ai-setup-title" style={{ maxWidth: 540, marginBottom: 28 }}>
      <h2 id="ai-setup-title" style={{ fontSize: 'var(--fs-section)', marginBottom: 10 }}>
        {plan.state === 'working' ? 'Setting up AI' : 'Set up AI on this PC'}
      </h2>
      {body}
    </section>
  )
}
