import type { AiPlan, AiStatus, UpdateStatus,
  ExplanationDispute,
  PlanAnswer,
  PlanRecall,
  SincePlan,
  BackupOverview,
  BackupRestarting,
  BackupResult,
  PlayerSaved,
  PlayerView,
  SetupStatus,
  AnalysisProgress,
  MistakeWhy,
  LabelReview,
  AppSettingsView,
  Coverage,
  EngineConfig,
  SettingsEstimate,
  SettingsSaved,
  SettingsUpdate,
  AttemptRequest,
  Card,
  DashboardStats,
  Drill,
  GameReview,
  GameSummary,
  Insights,
  MoveError,
  ImprovementReport,
  MoveResult,
  OpponentProfile,
  Pattern,
  PlaySession,
  PracticeGameSummary,
  PracticePatternReport,
  PracticeStreak,
  Progress,
  Session,
  SyncStatus,
  TodayInsight,
  TrainingPlan,
  EvidenceReport,
  BuildResult,
  LibraryStatus,
  LabelCard,
  RuleReport,
} from './types'


const BASE = '/api'

async function request<T>(path: string, options?: RequestInit): Promise<T> {
  const res = await fetch(`${BASE}${path}`, {
    headers: { 'Content-Type': 'application/json' },
    ...options,
  })
  if (!res.ok) {
    const text = await res.text()
    throw new Error(`API error ${res.status}: ${text}`)
  }
  if (res.status === 204) return null as T
  return res.json() as Promise<T>
}

/**
 * Re-analysis was refused because no backup could be taken first. The UI shows
 * the reason and offers to go ahead without one.
 */
/** The answer to a restore or import: 202 while Praxis restarts, else the reason it would not. */
async function restarting(res: Response): Promise<BackupRestarting> {
  const body = await res.json().catch(() => ({}))
  if (res.status === 202) return body as BackupRestarting
  throw new Error(body.error ?? `API error ${res.status}`)
}

export class BackupFailedError extends Error {
  constructor(message: string) {
    super(message)
    this.name = 'BackupFailedError'
  }
}

export const api = {
  sync: {
    trigger: (months = 1) =>
      request<{ message: string; new_games: number }>('/sync', {
        method: 'POST',
        body: JSON.stringify({ months }),
      }),
    forceResync: (months = 3) =>
      request<{ message: string; gamesUpdated: number }>('/sync/force-resync', {
        method: 'POST',
        body: JSON.stringify({ months }),
      }),
    status: () => request<SyncStatus>('/sync/status'),
    /** One Chess.com call per 10 min (server-cached). Returns games played but not yet in DB. */
    newCount: () => request<{ count: number }>('/sync/new-count'),
  },

  games: {
    list: () => request<GameSummary[]>('/games'),
    get: (id: string) => request<GameSummary>(`/games/${id}`),
    /** Every move in order, with the engine's findings attached to the flagged ones. */
    review: (id: string) => request<GameReview>(`/games/${id}/review`),
    reanalyze: (id: string) =>
      request<{ message: string }>(`/games/${id}/analyze`, { method: 'POST' }),
  },

  dashboard: {
    stats: () => request<DashboardStats>('/dashboard/stats'),
  },

  analysis: {
    moveErrors: (gameId: string) => request<MoveError[]>(`/analysis/${gameId}`),
    analyzePending: () =>
      request<{ message: string; games_queued: number }>('/analysis/analyze-pending', { method: 'POST' }),
    /**
     * Re-analyse the games inside the analysis range (every game when no range
     * is set). `outdatedOnly` limits it to games not yet analysed with the
     * current engine settings.
     */
    reanalyzeAll: async (outdatedOnly = false, skipBackup = false) => {
      // A backup is taken first (it can take a little while); a 409 means none
      // could be, and nothing was deleted.
      const q = new URLSearchParams()
      if (outdatedOnly) q.set('outdated_only', 'true')
      if (skipBackup) q.set('skip_backup', 'true')
      const qs = q.toString()
      const res = await fetch(`${BASE}/analysis/reanalyze${qs ? `?${qs}` : ''}`, {
        method: 'POST', headers: { 'Content-Type': 'application/json' },
      })
      if (res.status === 409) {
        const j = await res.json().catch(() => ({}))
        if (j.backup_failed) throw new BackupFailedError(j.error ?? 'No backup could be taken first.')
      }
      if (!res.ok) throw new Error(`API error ${res.status}: ${await res.text()}`)
      return (await res.json()) as { message: string; games_queued: number; backup?: string | null }
    },
    progress: () => request<AnalysisProgress>('/analysis/progress'),
    /** Honoured between games — the run ends after the one in flight. */
    stop: () =>
      request<{ stopping: boolean; completed: number; total: number }>('/analysis/stop', {
        method: 'POST',
      }),
  },

  insights: {
    /** No time class: the server's default (the analysed one); 'all' for every game. */
    get: (timeClass?: string) =>
      request<Insights>(timeClass ? `/insights?time_class=${encodeURIComponent(timeClass)}` : '/insights'),
  },

  drills: {
    list: (limit = 20) => request<Drill[]>(`/drills?limit=${limit}`),
    /** A Training Plan session: exactly these positions ("gameId:ply"), in order. */
    positions: (positions: string[]) =>
      request<Drill[]>(`/drills?positions=${encodeURIComponent(positions.join(','))}`),
  },

  patterns: {
    latest: () => request<Pattern | null>('/patterns'),
    /** Rebuild from the current diagnoses; one checked model call for the prose (up to a minute). */
    recompute: () => request<Pattern | null>('/patterns/recompute', { method: 'POST' }),
  },

  trainingPlan: {
    latest: () => request<TrainingPlan | null>('/training-plan'),
    generate: () =>
      request<TrainingPlan>('/training-plan/generate', { method: 'POST' }),
    /** A session finished in Drills. */
    sessionDone: (planId: string, session: number, solved: number, total: number) =>
      request<TrainingPlan>(`/training-plan/${planId}/sessions/${session}`, {
        method: 'POST', body: JSON.stringify({ solved, total }),
      }),
    /** F10: each focus since the plan was made, against before. */
    since: (planId: string) => request<SincePlan>(`/training-plan/${planId}/since`),
    /** F11: reviews since the plan, for its positions that are review cards. */
    recall: (planId: string) => request<PlanRecall>(`/training-plan/${planId}/recall`),
    /** One position answered in a plan session: kept per position, not only as a total. */
    answer: (planId: string, session: number, answer: PlanAnswer) =>
      request<void>(`/training-plan/${planId}/sessions/${session}/answers`, {
        method: 'POST', body: JSON.stringify(answer),
      }),
  },

  today: {
    insight: () => request<TodayInsight>('/today'),
  },

  sessions: {
    start: () => request<Session>('/sessions', { method: 'POST' }),
    get: (id: string) => request<Session>(`/sessions/${id}`),
    nextCard: (id: string) => request<Card | null>(`/sessions/${id}/next`),
    recordAttempt: (id: string, req: AttemptRequest) =>
      request<Session>(`/sessions/${id}/attempt`, {
        method: 'POST',
        body: JSON.stringify(req),
      }),
  },

  progress: {
    get: () => request<Progress>('/progress'),
  },

  practice: {
    streak: () => request<PracticeStreak>('/practice/streak'),
  },

  play: {
    status: () => request<{ available: boolean }>('/play/status'),
    preview: (skill?: number) =>
      request<OpponentProfile>(`/play/preview${skill != null ? `?skill=${skill}` : ''}`),
    start: (body: { color?: string; skill?: number }) =>
      request<PlaySession>('/play/session', { method: 'POST', body: JSON.stringify(body) }),
    get: (id: string) => request<PlaySession>(`/play/session/${id}`),
    move: (id: string, uci: string) =>
      request<MoveResult>(`/play/session/${id}/move`, {
        method: 'POST', body: JSON.stringify({ uci }),
      }),
    undo: (id: string) => request<MoveResult>(`/play/session/${id}/undo`, { method: 'POST' }),
    resign: (id: string) => request<MoveResult>(`/play/session/${id}/resign`, { method: 'POST' }),
    report: (id: string) => request<ImprovementReport>(`/play/report/${id}`),
    /** Recurring tendencies across recent practice games. Always 200. */
    patterns: () => request<PracticePatternReport>('/play/patterns'),
    history: () => request<PracticeGameSummary[]>('/play/history'),
  },

  settings: {
    get: () => request<AppSettingsView>('/settings'),
    /**
     * A 400 carries a message per invalid field. It's RETURNED, not thrown, so
     * the form can put each message under its own input instead of showing one
     * opaque "API error 400".
     */
    save: async (
      body: SettingsUpdate,
    ): Promise<{ ok: true; saved: SettingsSaved } | { ok: false; errors: Record<string, string> }> => {
      const res = await fetch(`${BASE}/settings`, {
        method: 'PUT',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(body),
      })
      if (res.status === 400) {
        const j = await res.json().catch(() => ({}))
        return { ok: false, errors: j.errors ?? { body: 'The settings were rejected.' } }
      }
      if (!res.ok) throw new Error(`API error ${res.status}: ${await res.text()}`)
      return { ok: true, saved: (await res.json()) as SettingsSaved }
    },
    coverage: () => request<Coverage>('/settings/coverage'),
    player: () => request<PlayerView>('/settings/player'),
    /** Like save(): a 400 (bad name, or no such Chess.com player) is returned, not thrown. */
    savePlayer: async (
      username: string,
    ): Promise<{ ok: true; saved: PlayerSaved } | { ok: false; error: string }> => {
      const res = await fetch(`${BASE}/settings/player`, {
        method: 'PUT',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ username }),
      })
      if (res.status === 400) {
        const j = await res.json().catch(() => ({}))
        return { ok: false, error: j.errors?.username ?? 'That username was rejected.' }
      }
      if (!res.ok) throw new Error(`API error ${res.status}: ${await res.text()}`)
      return { ok: true, saved: (await res.json()) as PlayerSaved }
    },
    /** Where each AI feature runs. Read-only: the provider and key live in application.yml. */
    ai: () => request<AiStatus>('/settings/ai'),
    /** Measured time estimate for a PROPOSED configuration. Changes nothing. */
    estimate: (body: { library: EngineConfig | null; practice: EngineConfig | null }) =>
      request<SettingsEstimate>('/settings/estimate', { method: 'POST', body: JSON.stringify(body) }),
  },

  backups: {
    /** What the backup service has done: from the files it writes. */
    get: () => request<BackupOverview>('/backups'),
    /** "Back up now". A refusal (service not running) is returned, not thrown. */
    create: async (): Promise<BackupResult> => {
      const res = await fetch(`${BASE}/backups`, { method: 'POST', headers: { 'Content-Type': 'application/json' } })
      if (res.ok || res.status === 503) return (await res.json()) as BackupResult
      throw new Error(`API error ${res.status}: ${await res.text()}`)
    },
    /** Desktop app: restore a snapshot. Praxis restarts to do it; a refusal is thrown with its reason. */
    restore: async (file: string): Promise<BackupRestarting> => {
      const res = await fetch(`${BASE}/backups/restore`, {
        method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ file }),
      })
      return restarting(res)
    },
    /** Desktop app: add a backup file from another install and restore it. Praxis restarts to do it. */
    importFile: async (file: File): Promise<BackupRestarting> => {
      const form = new FormData()
      form.append('file', file)
      const res = await fetch(`${BASE}/backups/import`, { method: 'POST', body: form })
      return restarting(res)
    },
  },

  setup: {
    /** What this install needs and what is missing; polled while models download. */
    status: () => request<SetupStatus>('/setup/status'),
    /** Desktop app: the AI card. */
    ai: {
      get: () => request<AiPlan>('/setup/ai'),
      /** "Set up AI": starts the downloads; a second click while they run changes nothing. */
      start: async (): Promise<AiPlan> => {
        const res = await fetch(`${BASE}/setup/ai/start`, { method: 'POST' })
        if (res.status === 202 || res.status === 409) return (await res.json()) as AiPlan
        throw new Error(`API error ${res.status}`)
      },
      choose: (choice: 'later' | 'never' | 'ask') =>
        request<AiPlan>('/setup/ai/choice', { method: 'POST', body: JSON.stringify({ choice }) }),
      remove: async (): Promise<void> => {
        const res = await fetch(`${BASE}/setup/ai/remove`, { method: 'POST' })
        if (!res.ok) throw new Error((await res.json().catch(() => ({}))).error ?? `API error ${res.status}`)
      },
    },
    /** Desktop app: shows the logs folder in Explorer. */
    openLogs: async (): Promise<void> => {
      const res = await fetch(`${BASE}/setup/logs/open`, { method: 'POST' })
      if (!res.ok) throw new Error((await res.json().catch(() => ({}))).error ?? `API error ${res.status}`)
    },
    /** Desktop app: Settings → Updates. */
    update: {
      get: () => request<UpdateStatus>('/setup/update'),
      check: () => request<UpdateStatus>('/setup/update/check', { method: 'POST' }),
      auto: (check: boolean) =>
        request<UpdateStatus>('/setup/update/auto', { method: 'POST', body: JSON.stringify({ check }) }),
    },
  },

  /** Explanations the player marks as wrong: a list to review against the rules. */
  disputes: {
    create: (body: { game_id: string; ply: number; move_played: string | null; explanation: string | null; note: string | null }) =>
      request<ExplanationDispute>('/disputes', { method: 'POST', body: JSON.stringify(body) }),
    list: () => request<ExplanationDispute[]>('/disputes'),
  },

  diagnosis: {
    /** Build evidence graphs for up to `limit` more mistakes. Slow: one engine run each. */
    build: (limit = 25) => request<BuildResult>(`/diagnosis/build?limit=${limit}`, { method: 'POST' }),
    /** Rebuild graphs from an older builder in place; hand labels are kept. */
    rebuild: (limit = 100) => request<BuildResult>(`/diagnosis/rebuild?limit=${limit}`, { method: 'POST' }),
    /** Null when every built mistake has been labelled (the server answers 204). */
    next: () => request<LabelCard | null>('/diagnosis/next'),
    label: (id: string, body: { consequence: string; mechanism: string; note: string | null }) =>
      request<{ saved: boolean }>(`/diagnosis/label/${id}`, { method: 'POST', body: JSON.stringify(body) }),
    report: () => request<RuleReport>('/diagnosis/report'),
    /** A labelled mistake reopened for a second look, with your own label. */
    review: (id: string) => request<LabelReview>(`/diagnosis/review/${id}`),
    /** Why one mistake was a mistake. Built on first view (about a second), stored after. */
    why: (gameId: string, ply: number) => request<MistakeWhy>(`/diagnosis/why/${gameId}/${ply}`),
    /** Whole-library diagnosis: what is left, and the background job's progress. */
    library: () => request<LibraryStatus>('/diagnosis/library'),
    libraryStart: () => request<LibraryStatus>('/diagnosis/library', { method: 'POST' }),
    libraryStop: () => request<LibraryStatus>('/diagnosis/library/stop', { method: 'POST' }),
  },

  evidence: {
    /**
     * Re-diagnose one game from backend-rendered evidence. Slow by nature:
     * it runs a fresh engine search per mistake, which is the cost being
     * measured.
     */
    forGame: (gameId: string, limit = 3, model = 'praxis-phase1') =>
      request<EvidenceReport>(
        `/evidence/${gameId}?limit=${limit}&model=${encodeURIComponent(model)}`,
      ),
  },
}
