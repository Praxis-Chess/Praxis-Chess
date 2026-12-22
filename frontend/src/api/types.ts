export type AnalysisStatus = 'PENDING' | 'ANALYZING' | 'ANALYZED' | 'FAILED'
export type Severity = 'BLUNDER' | 'MISTAKE' | 'INACCURACY'
export type TacticalMotif = 'FORK' | 'PIN' | 'SKEWER' | 'BACK_RANK' | 'DISCOVERED_ATTACK' | 'HANGING_PIECE' | 'POSITIONAL' | 'OTHER'
export type GamePhase = 'OPENING' | 'MIDDLEGAME' | 'ENDGAME'

export interface GameSummary {
  id: string
  chess_com_id: string
  played_at: string
  time_class: string
  time_control: string
  player_color: string
  result: string
  opening_eco: string | null
  opening_name: string | null
  analysis_status: AnalysisStatus
  player_rating: number
  accuracy: number | null
  mistake_count: number
  /** Inside the analysis scope (time control, date range). Absent from older servers: treat as true. */
  in_analysis_scope?: boolean
  /** Why it is left out of statistics ("unrated", "Chess960"); absent or null when it counts. */
  not_in_stats?: string | null
}

export type AnalysisState = 'EXPLAINED' | 'SKIPPED' | 'LLM_FAILED'

export interface MoveError {
  id: string
  move_number: number
  move_played: string
  better_move: string | null   // UCI format from engine (e.g. "e2e4") or null
  fen_position: string
  severity: Severity
  tactical_motif: TacticalMotif | null
  explanation: string | null
  game_phase: GamePhase | null
  clock_remaining: number | null
  analysis_state: AnalysisState | null  // null for legacy rows before migration
  /** The rules' verified diagnosis (Phase 9). Null until the mistake has a current one. */
  verified?: VerifiedDiagnosis | null
  /** Winning chance this move lost (U4). Absent from older servers. */
  win_pct_drop?: number | null
}

/** What the rules concluded from the evidence, every claim checked against it. */
export interface VerifiedDiagnosis {
  consequence: string
  mechanism: string
  motif: string | null
  explanation: string
  passed: boolean
  /** Phase 9b: the trained model's commentary, present only when every claim of it passed the verifier. */
  commentary: string | null
  commentary_model: string | null
}

export interface ReviewMove {
  /** 1-indexed half-move — the same numbering `MoveError.move_number` uses. */
  ply: number
  /** Full move number, for display. */
  move_number: number
  san: string
  color: 'white' | 'black'
  /** False for the opponent's moves — shown for continuity, never annotated. */
  by_player: boolean
  fen_before: string
  fen_after: string
  /**
   * Null unless the move was flagged. Absent means the move cost less than the
   * inaccuracy threshold — examined and unremarkable, not unexamined.
   */
  mistake: MoveError | null
}

export interface GameReview {
  game_id: string
  player_color: string
  opening_eco: string | null
  opening_name: string | null
  result: string
  accuracy: number | null
  analysis_status: AnalysisStatus
  moves: ReviewMove[]
  /** Evaluation after each half-move, White's side, pawns (mate ±100), aligned with moves. Null before curves were kept (U5). */
  evals?: (number | null)[] | null
}

export interface SyncStatus {
  state: 'IDLE' | 'SYNCING' | 'ANALYZING'
  games_fetched: number
  games_analyzed: number
  games_pending: number
  last_synced_at: string
}

export interface AnalysisProgress {
  running: boolean
  pattern_generating: boolean
  queued: boolean
  /** Stop requested; ends after the game currently in flight. */
  stopping: boolean
  completed: number
  total: number
  percent_complete: number
  eta_seconds: number
}

export interface RatingPoint {
  date: string
  rating: number
}

export interface OpeningStat {
  eco: string
  name: string | null
  games: number
  wins: number
  win_pct: number
}

export interface RecentGame {
  id: string
  played_at: string | null
  time_class: string | null
  player_color: string
  result: string
  opening_eco: string | null
  opening_name: string | null
  accuracy: number | null
}

export interface TimeControlStat {
  time_class: string
  games: number
  wins: number
  win_pct: number
}

export interface DashboardStats {
  total_games: number
  wins: number
  losses: number
  draws: number
  games_analyzed: number
  current_rating: number
  rating_delta: number
  avg_accuracy: number | null
  best_accuracy: number | null
  blunder_count: number
  opening_stats: OpeningStat[]
  rating_history: RatingPoint[]
  recent_games: RecentGame[]
  // Coach additions
  white_games: number
  white_win_pct: number
  black_games: number
  black_win_pct: number
  form_streak: number
  time_control_stats: TimeControlStat[]
}

export interface Pattern {
  id: string
  games_analyzed: number
  computed_at: string
  mistakes_moves1to10: number
  mistakes_moves11to20: number
  mistakes_moves21to30: number
  mistakes_moves31_plus: number
  mistakes_opening: number
  mistakes_middlegame: number
  mistakes_endgame: number
  motif_frequency: string | null
  opening_accuracy: string | null
  primary_weakness: string | null
  secondary_weakness: string | null
  tertiary_weakness: string | null
  critical_move_range: string | null
  dominant_motif: string | null
  opening_assessment: string | null
  /** Phase 12: every figure, computed in code. Null on reports made before. */
  facts?: ReportFacts | null
  /** The model's paragraphs, present only when they passed the number checker. */
  prose?: { summary?: string; weaknesses?: string[]; openings?: string } | null
  prose_status?: ProseStatus | null
  prose_model?: string | null
  /** Each drill as an imperative of at most eight words, by cause or tactic key. */
  drill_short?: Record<string, string> | null
}

/** checked: every paragraph passed the number checker; rejected: still wrong after a retry; unavailable: no model answer. */
export type ProseStatus = 'checked' | 'rejected' | 'unavailable'

/** A share of diagnosed serious mistakes. */
export interface ReportCount {
  key: string
  label: string
  count: number
  blunders: number
  pct: number
}

/** Serious mistakes in a group, and the player's own moves in it. */
export interface ReportRate {
  key: string
  label: string
  count: number
  blunders: number
  moves: number
  /** Serious mistakes per 100 of those moves. */
  per_hundred: number
  /** At least min_sample mistakes behind it. */
  enough: boolean
}

export interface ReportExample {
  game_id: string
  ply: number
  /** "12...Nf6" */
  move: string
  severity: string
  fen: string
  better_move: string | null
  played_on: string | null
  opening: string | null
  /** Winning-chance points this move lost. */
  lost: number
}

export interface ReportWeakness {
  kind: 'CAUSE' | 'TIME_PRESSURE' | 'TACTIC'
  key: string
  title: string
  count: number
  /** What count is a share of: diagnosed serious mistakes, or those with a clock. */
  base: number
  pct: number
  blunders: number
  /** Winning-chance points lost in total: the ranking. */
  lost: number
  /** Lost per mistake. */
  avg_lost: number
  drill: string
  /** Every position behind it, costliest first. */
  positions: ReportExample[]
}

export interface ReportOpening {
  eco: string | null
  name: string
  games: number
  serious: number
  blunders: number
  serious_per_game: number
  /** serious_per_game divided by the player's own rate. */
  vs_average: number
}

/**
 * Serious = blunders and mistakes. Causes and tactics are separate axes: one
 * mistake can have both. Rates are per 100 of the player's own moves.
 */
export interface ReportFacts {
  games_analysed: number
  mistakes: number
  blunders: number
  serious_mistakes: number
  inaccuracies: number
  serious: number
  diagnosed: number
  diagnosed_serious: number
  player_moves: number
  by_phase: ReportRate[]
  by_move_range: ReportRate[]
  causes: ReportCount[]
  tactics: ReportCount[]
  no_named_tactic: number
  /** Diagnosed serious mistakes the rules found no cause for. */
  no_cause: number
  /** The one threshold: fewer mistakes than this, and a figure is not ranked or is marked too few. */
  min_sample: number
  time_pressure: { with_clock: number; under_thirty: number; blunders_under_thirty: number; pct: number; enough: boolean }
  top_causes: ReportWeakness[]
  top_tactics: ReportWeakness[]
  per_game: number
  openings: ReportOpening[]
  worst_phase: string | null
  worst_range: string | null
}

export interface PlanPriority {
  rank: number
  kind: string
  key: string
  focus: string
  /** The evidence, one sentence written in code from the facts. */
  why: string
  drill: string
  /** How many of the player's own positions there are for it. */
  positions: number
  count: number
  base: number
  pct: number
  blunders: number
  avg_lost: number
}

export interface PlanSession {
  number: number
  /** One line: what the session trains. */
  goal: string
  /** The priorities its positions come from. */
  focus: string[]
  positions: ReportExample[]
}

export interface PlanFacts {
  based_on_games: number
  sessions_per_week: number
  minutes_per_session: number
  per_game: number
  priorities: PlanPriority[]
  pattern: PlanPriority | null
  sessions: PlanSession[]
  openings_to_review: ReportOpening[]
}

export interface TrainingPlan {
  id: string
  generated_at: string
  based_on_games: number
  plan_json: string
  openings_to_drill: string | null
  tactical_patterns: string | null
  /** Phase 12: the plan decided in code. Null for plans made before. */
  plan?: PlanFacts | null
  prose?: { intro?: string; priorities?: string[] } | null
  prose_status?: ProseStatus | null
  prose_model?: string | null
  /** Sessions done, by number. */
  progress?: Record<string, { done_at: string; solved: number; total: number }> | null
  /** Each drill as an imperative of at most eight words, by cause or tactic key. */
  drill_short?: Record<string, string> | null
}

// --- Insights (practical analytics) ---

export interface OpponentBucket {
  bucket: string
  games: number
  wins: number
  win_pct: number
  avg_accuracy: number | null
}

export interface AccuracyTrendPoint {
  date: string
  /** The exact moment the game was played (ISO-8601). Older servers send only `date`. */
  played_at?: string
  accuracy: number
  moving_avg: number
  /** Your rating in that game; null when Chess.com did not record one. */
  rating: number | null
}

export interface TimeBucket {
  label: string
  games: number
  wins: number
  win_pct: number
}

export interface PhaseAccuracy {
  opening: number
  middlegame: number
  endgame: number
}

export interface TimeManagement {
  avg_move_seconds: number | null
  total_blunders: number
  blunders_in_time_pressure: number
  time_trouble_rate: number
}

export interface BlownGame {
  game_id: string
  opening_name: string | null
  max_advantage: number
  result: string
  played_at: string | null
  /** Ply of the move that let the win go; Game Analysis opens on it. Null if the game has no recorded mistakes. */
  turning_ply: number | null
  /** The position before the turning move, for its board (U4). Absent from older servers. */
  turning_fen?: string | null
  /** That move as written, e.g. "24.f3". */
  turning_move: string | null
}

export interface Conversion {
  winning_games: number
  converted: number
  conversion_pct: number
  blown_games: BlownGame[]
}

export interface MotifCount {
  motif: string
  count: number
}

export interface Tilt {
  after_win_games: number
  after_win_win_pct: number
  after_loss_games: number
  after_loss_win_pct: number
}

export interface OpeningInsight {
  eco: string
  name: string | null
  games: number
  win_pct: number
  avg_accuracy: number | null
}

export interface Insights {
  opponent_strength: OpponentBucket[]
  accuracy_trend: AccuracyTrendPoint[]
  time_of_day: TimeBucket[]
  day_of_week: TimeBucket[]
  phase_accuracy: PhaseAccuracy
  time_management: TimeManagement
  conversion: Conversion
  missed_tactics: MotifCount[]
  tilt: Tilt
  openings: OpeningInsight[]
  /** The time class these insights cover; null = every game. */
  time_class: string | null
  /** Time classes in the library, in speed order, for the selector. */
  time_classes: TimeClassCount[]
}

export interface TimeClassCount {
  time_class: string
  games: number
  analysed: boolean
}

// --- Drills ---

export interface Drill {
  id: string
  fen: string
  best_move: string
  move_played: string
  severity: Severity
  tactical_motif: TacticalMotif | null
  game_phase: GamePhase | null
  explanation: string | null
  player_color: string
  game_id: string | null
  /** The mistake's ply in its game: with game_id, the position's stable name. */
  ply?: number
}

/** F10: one side of a "since this plan" comparison. Rates are per 100 of your moves. */
export interface SinceWindow { games: number; moves: number; count: number; per_hundred: number }

/** F10: each plan focus in games since the plan, against before. Silent (enough: false) on too little play. */
export interface SincePlan {
  since: string
  serious_after: number
  min_sample: number
  enough: boolean
  foci: { key: string; kind: string; before: SinceWindow; after: SinceWindow }[]
}

/** F11: reviews since the plan, for plan positions that are also cards in the review deck. */
export interface PlanRecall {
  since: string
  sessions: {
    number: number; positions: number; tracked: number; reviews: number; correct: number
    detail: { game_id: string; ply: number; tracked: boolean; reviews: number; correct: number }[]
  }[]
}

/** One position answered in a Training Plan session (F12). */
export interface PlanAnswer {
  game_id: string
  ply: number
  move_error_id: string | null
  correct: boolean
  wrong_tries: number
  revealed: boolean
  response_ms: number | null
}

// --- Drill sessions (FSRS) ---

export type CardStatus = 'NEW' | 'LEARNING' | 'REVIEW' | 'SUSPENDED'
export type AttemptRating = 'AGAIN' | 'HARD' | 'GOOD' | 'EASY'

export interface Card {
  id: string
  fen_position: string
  /** The mistake move, SAN. */
  move_played: string | null
  /** Engine best move, UCI. */
  better_move: string | null
  severity: Severity | null
  tactical_motif: TacticalMotif | null
  game_phase: GamePhase | null
  player_color: string | null
  explanation: string | null
  status: CardStatus
  interval_days: number
  due_date: string
  review_count: number
  lapse_count: number
  game_id: string | null
  /** The mistake's ply in its game. Absent from older servers. */
  ply?: number | null
}

/** An explanation the player marked as wrong (POST/GET /api/disputes). */
export interface ExplanationDispute {
  id: string
  game_id: string
  ply: number
  move_played: string | null
  explanation: string | null
  note: string | null
  created_at: string
}

export interface Session {
  id: string
  cards_total: number
  cards_completed: number
  budget_minutes: number
  completed: boolean
  started_at: string
  completed_at: string | null
  /** Cards whose first attempt in this session was correct (F4). */
  cards_solved?: number | null
}

export interface AttemptRequest {
  card_id: string
  /** UCI, or null when the answer was revealed. */
  move_played: string | null
  correct: boolean
  rating: AttemptRating
  response_ms: number | null
}

// --- Progress ---

export interface DeckSummary {
  total_cards: number
  new_cards: number
  learning_cards: number
  review_cards: number
  suspended_cards: number
  /** Reviews due today or overdue, plus the new cards still to introduce today (at most 10 a day). Absent from older servers. */
  due_today?: number
}

export interface PhaseBreakdown {
  opening_correct: number
  opening_total: number
  middlegame_correct: number
  middlegame_total: number
  endgame_correct: number
  endgame_total: number
}

export interface DailyStat {
  date: string
  reviewed: number
  correct: number
  again: number
  accuracy: number
  avg_interval_days: number | null
  phases: PhaseBreakdown
}

export interface Progress {
  deck_summary: DeckSummary
  /** Last 30 days, ascending. */
  history: DailyStat[]
}

// --- Today page (LLM insight) ---

export interface TodayEvidence {
  metric: string
  value: string
  sample_size: number
}

export interface TodayInsight {
  title: string
  evidence: TodayEvidence
  action: string
  expected_minutes: number
}

// --- Practice streak ---

/**
 * Days on which real work happened. Named practice_streak, not streak —
 * DashboardStats.form_streak already means consecutive wins/losses.
 */
export interface PracticeStreak {
  current_streak: number
  longest_streak: number
  total_days_practiced: number
  last_practice_date: string | null
  practiced_today: boolean
  /** The SERVER's date, in the user's zone. Use this, never `new Date()`. */
  today: string
  /** Every day ever practised, ascending. Both views are slices of it. */
  practice_days: string[]
}

// --- Play & Improve ---

export type PracticeStatus = 'IN_PROGRESS' | 'FINISHED' | 'ABANDONED'

/**
 * The opponent Praxis built from your history. `personalised` is false when
 * there are not enough analysed games to shape anything — in which case the
 * rationale says so rather than inventing a reason.
 */
export interface OpponentProfile {
  skill_level: number
  target_eco: string | null
  target_opening: string | null
  target_phase: string | null
  target_motif: string | null
  targeted_weakness: string | null
  rationale: string[]
  personalised: boolean
  /** The report's first opening above your average; null when none qualifies. Optional: older servers lack it. */
  opening?: OpponentOpening | null
  skill?: OpponentSkill
  colour?: OpponentColour
  /** What the Pattern Report found; the opponent does not aim at these. Null without a report. */
  watch_for?: WatchFor | null
}

/** The report's figures for the opening: serious mistakes per game, against your average. */
export interface OpponentOpening {
  eco: string
  name: string
  games: number
  serious: number
  serious_per_game: number
  average: number
  vs_average: number
}

export interface OpponentSkill {
  level: number
  /** Stockfish's skill scale: 20. */
  scale: number
  min: number
  max: number
  /** The level your accuracy maps to before the clamp; null without accuracy. */
  calibrated: number | null
  /** The clamp changed it: the level is a limit, not the calibration. */
  capped: boolean
  requested: boolean
  accuracy: number | null
}

export interface ColourStats { games: number; accuracy: number | null; win_pct: number }

export interface OpponentColour {
  weaker: 'white' | 'black'
  /** "accuracy", "win rate", or "too few games" (then White, and nothing is claimed). */
  basis: string
  min_games: number
  white: ColourStats
  black: ColourStats
}

export interface WatchFor {
  phase: { key: string; label: string; count: number; moves: number; per_hundred: number; overall: number } | null
  cause: { key: string; title: string; count: number; base: number; pct: number } | null
  tactic: { key: string; title: string; count: number; base: number; pct: number } | null
}

export interface PlaySession {
  session_id: string
  fen: string
  san_moves: string
  player_color: 'white' | 'black'
  skill_level: number
  target_eco: string | null
  target_opening: string | null
  status: PracticeStatus
  result: string | null
  end_reason: string | null
  rated: boolean
}

export interface MoveResult {
  fen: string
  /** SAN, or null when the game ended on your move. */
  opponent_move: string | null
  san_moves: string
  status: PracticeStatus
  result: string | null
  end_reason: string | null
  player_to_move: boolean
}

export type ImprovementDirection = 'BETTER' | 'WORSE' | 'UNCHANGED' | 'UNKNOWN'

export interface Comparison {
  label: string
  value: string
  baseline: string
  direction: ImprovementDirection
  note: string
}

export type AnalysisStage = 'SWEEPING' | 'ENRICHING' | 'EXPLAINING'

export interface GameAnalysisProgress {
  stage: AnalysisStage
  done: number
  /** Always a counted total, never an estimate. */
  total: number
}

export interface ImprovementReport {
  practice_game_id: string
  /**
   * The archived Game row — the id `/analysis/{id}` and `/games/{id}` take.
   * Null before the game is archived, and set well before it is measured, so
   * gate the analysis link on `analysed`, never on this being present.
   */
  game_id: string | null
  /**
   * Live stage counts while `analysed` is false; null once finished, and also
   * null while the game waits its turn on the executor. Null means "no counts",
   * which must render as an indeterminate wait — not as zero progress.
   */
  progress: GameAnalysisProgress | null
  analysed: boolean
  rated: boolean
  verdict: string
  comparisons: Comparison[]
  improved: string[]
  still_to_work: string[]
  /** Rated practice games backing the baseline. */
  sample_size: number
  /** False when the sample is too small to claim a direction at all. */
  trend_claimable: boolean
  caveat: string | null
  /** This game's mistakes that have an engine move: what "Drill this game's mistakes" opens. */
  drill_plies?: number[]
}

/** Whether the sample supports stating a tendency plainly, or only hedging at it. */
export type PatternStrength = 'EMERGING' | 'ESTABLISHED'

export interface PatternOccurrence {
  game_id: string
  /** Null when the finding is about the game, not a move — "never castled". */
  ply: number | null
  label: string
}

export interface PracticePattern {
  id: string
  title: string
  finding: string
  /** Authored constant: what this costs. Not about this player. */
  why: string
  /** Authored constant: the corrective principle, not a move. */
  what_to_do: string
  /** The same, as an imperative of at most eight words: shown by default. */
  do_now?: string
  strength: PatternStrength
  games_affected: number
  games_considered: number
  /**
   * The motif to practise, or null when no position's best move is the lesson.
   * Habit patterns carry null on purpose — see PRACTICE_PATTERNS_PLAN.md §12 Q5.
   */
  drill_motif: string | null
  evidence: PatternOccurrence[]
}

export interface PracticePatternReport {
  games_considered: number
  claimable: boolean
  caveat: string | null
  /** Set when every game in the window is one opening. Qualifies everything below it. */
  opening_caveat: string | null
  patterns: PracticePattern[]
  /** What this report does not look at, and why. */
  not_measured: string[]
  /** The games threshold: patterns are named from this many analysed practice games. */
  min_games?: number
  /** The one opening every game in the window was aimed at, or null. */
  aimed_at?: string | null
}

export interface PracticeGameSummary {
  id: string
  /** The archived Game — what the review route needs. Null until archived. */
  game_id: string | null
  started_at: string
  finished_at: string | null
  status: PracticeStatus
  result: string | null
  skill_level: number
  target_opening: string | null
  rated: boolean
  analysed: boolean
  /** The measured game's accuracy; null until analysed. */
  accuracy?: number | null
  /** Flagged moves by severity, as the review counts them; null until analysed. */
  blunders?: number | null
  mistakes?: number | null
  inaccuracies?: number | null
}

// ── Settings ─────────────────────────────────────────────────────────────────
// Snake_case to match the backend records (Jackson SNAKE_CASE). Dates are ISO
// `YYYY-MM-DD` strings.

export interface EngineConfig {
  sweep_move_time_ms: number
  multi_pv_depth: number
  multi_pv_lines: number
  /** Written explanations per game; null means every flagged move. */
  max_explanations: number | null
}

/** A saved, immutable engine configuration — the "ruler" games record. */
export interface EngineVersion extends EngineConfig {
  id: number
  label: string
  created_at: string | null
}

export interface SettingsBounds {
  sweep_min: number
  sweep_max: number
  depth_min: number
  depth_max: number
  lines_min: number
  lines_max: number
  explanations_max: number
  earliest_date: string
  practice_budget_ms: number
}

export interface AppSettingsView {
  sync_from: string | null
  sync_to: string | null
  analysis_from: string | null
  analysis_to: string | null
  /** Chess.com time classes that get analysed, in speed order. Rapid only by default. */
  analysis_time_classes: string[]
  library: EngineVersion
  practice: EngineVersion
  bounds: SettingsBounds
}

export interface SettingsUpdate {
  sync_from: string | null
  sync_to: string | null
  analysis_from: string | null
  analysis_to: string | null
  /** Omit (or null) to leave the choice unchanged. */
  analysis_time_classes?: string[] | null
  library: EngineConfig | null
  practice: EngineConfig | null
}

/** Where one AI feature runs (GET /api/settings/ai). */
export interface AiFeature {
  feature: string
  label: string
  /** Sent to the cloud provider rather than Ollama on this machine. */
  cloud: boolean
  model: string | null
  /** Listed for the cloud in application.yml (it stays local until a provider is configured). */
  requested: boolean
  /** Runs only on Ollama: the trained commentary model. */
  always_local: boolean
}

export interface AiStatus {
  features: AiFeature[]
  cloud_configured: boolean
  key_set: boolean
  cloud_host: string | null
}

/** GET /api/setup/status — what this install needs, and what is missing. */
export type SetupState = 'OK' | 'WARN' | 'FAIL' | 'SKIP'

export interface SetupCheck {
  key: string
  label: string
  state: SetupState
  detail: string | null
  /** The exact thing to do when it is not OK. */
  fix: string | null
}

export interface SetupModel {
  name: string
  role: string
  state: 'present' | 'missing' | 'waiting' | 'downloading' | 'creating' | 'failed'
  /** Bytes, from the Docker models service; 0 when unknown. */
  completed: number
  total: number
  message: string | null
}

export interface SetupStatus {
  /** Nothing failed: syncing and engine analysis work. */
  ready: boolean
  docker: boolean
  /** How Praxis was installed; the desktop app shows no commands. Absent from older servers. */
  install?: 'dev' | 'docker' | 'desktop'
  stockfish: string | null
  checks: SetupCheck[]
  models: SetupModel[]
}

/** GET /api/backups — read from the files the backup service writes. */
export interface BackupSnapshot {
  file: string
  taken_at: string | null
  /** daily, manual, before-reanalysis, before-restore, imported */
  reason: string
  bytes: number
  rows: number
  games: number | null
  /** A test restore of this file passed. */
  verified: boolean
}

export interface BackupOverview {
  configured: boolean
  service_running: boolean
  docker: boolean
  /** How Praxis was installed. Absent from older servers. */
  install?: 'dev' | 'docker' | 'desktop'
  dir: string | null
  /** Last time the data was captured: a new snapshot, or "unchanged". */
  last_check_at: string | null
  last_check_result: 'created' | 'unchanged' | 'error' | null
  last_error: string | null
  count: number
  total_bytes: number
  latest: BackupSnapshot | null
  last_verification: { file: string; verified_at: string | null; ok: boolean; error: string | null } | null
  /** Newest first. */
  snapshots: BackupSnapshot[]
  /** `{file}` marks where a snapshot name goes. */
  commands: { list: string; snapshot: string; restore: string; restore_side: string; restore_direct: string }
  /** Desktop app: the last restore of the past day. Absent from older servers. */
  last_restore?: BackupRestore | null
}

export interface BackupRestore {
  ok: boolean
  file: string | null
  /** The snapshot of the data as it was before: restoring it undoes this one. */
  undo: string | null
  error: string | null
  at: string | null
}

/** Praxis is restarting to restore `file`. */
export interface BackupRestarting {
  file: string
  restarting: true
}

export interface BackupResult {
  ok: boolean
  /** The new snapshot, or the newest one when nothing changed. */
  file: string | null
  unchanged: boolean
  error: string | null
}

/** Desktop app: where Ollama comes from. Shared: the player's own, running; installed: theirs, started by Praxis. */
export interface AiOllama {
  source: 'SHARED' | 'INSTALLED' | 'PRIVATE' | 'NONE'
  running: boolean
  version: string | null
  /** The Ollama found is older than the oldest version tested with Praxis's models. */
  too_old: boolean
  error: string | null
}

/** Desktop app: what "Set up AI" would download, and how far it has got. Nothing downloads without the click. */
export interface AiPlan {
  state: 'ready' | 'needed' | 'working' | 'off'
  choice: 'ASK' | 'LATER' | 'NEVER'
  ollama: AiOllama
  downloads: { name: string; role: string; bytes: number }[]
  total_bytes: number
  /** -1 when unknown. */
  free_bytes: number
  need_bytes: number
  rows: SetupModel[]
  error: string | null
  /** Bytes "Remove AI files" would free: Praxis's own Ollama and models. 0 when there are none. */
  removable: number
}

/** Desktop app: the newest release with the Windows installer. */
export interface UpdateRelease {
  version: string
  /** The release page on GitHub. */
  url: string
  published: string | null
}

/** Desktop app: Settings → Updates. GitHub is asked at most once a day, and only while Settings is open. */
export interface UpdateStatus {
  /** This install's version; null in a development build. */
  current: string | null
  /** "Check for new versions" is on. */
  check: boolean
  checking: boolean
  checked_at: string | null
  latest: UpdateRelease | null
  newer: boolean
  error: string | null
}

/** The player whose games this install reads. */
export interface PlayerView {
  username: string
  source: 'settings' | 'config' | 'none'
}

export interface PlayerSaved {
  player: PlayerView
  warning: string | null
}

export interface SettingsSaved {
  settings: AppSettingsView
  library_version_created: boolean
  practice_version_created: boolean
}

export interface SettingsCount {
  settings_id: number | null
  label: string
  games: number
}

export interface DayCoverage {
  date: string
  synced: number
  analyzed: number
  pending: number
  failed: number
}

export interface MonthCoverage {
  month: string
  synced: number
  analyzed: number
  pending: number
  failed: number
  analyzed_with: SettingsCount[]
  days: DayCoverage[]
}

export interface Coverage {
  first_game: string | null
  last_game: string | null
  synced: number
  analyzed: number
  pending: number
  failed: number
  months: MonthCoverage[]
  practice: { played: number; analyzed: number }
  active_library_settings_id: number | null
  /** Analysed library games span more than one settings version. */
  mixed_settings: boolean
  analyzed_with: SettingsCount[]
  /** Analysed games inside the analysis range not analysed with the active version. */
  outdated_in_range: number
}

export interface KindEstimate {
  /** False until enough games have timings — then no number is shown. */
  measured: boolean
  samples: number
  basis_label: string | null
  per_game_ms: number | null
  explanations_measured: boolean
}

export interface SettingsEstimate {
  library: KindEstimate
  games_in_range: number
  library_total_ms: number | null
  practice: KindEstimate
  practice_budget_ms: number
  practice_within_budget: boolean | null
}


// ── Evidence lab (Phase 2) ───────────────────────────────────────────────────
// One game re-diagnosed from an evidence block the BACKEND rendered, rather
// than from the pipeline's stored explanation. Read-only: nothing here is saved.
//
// snake_case throughout, because Jackson's naming strategy applies to Java
// records too. The first version of these types was camelCase, the mocks agreed
// with it, every test passed — and against the real backend every field was
// undefined.

export interface ThreatProbeResult {
  probed: boolean
  skip_reason: string | null
  move_uci: string | null
  /** Pawns, White's point of view, with the opponent given a free move. */
  score: number | null
}

export interface ExplainedMistake {
  /** A ply index, as everywhere else in the API — odd is White. */
  move_number: number
  played_san: string
  severity: string
  /** Exactly what the model was shown. Displayed so a claim can be checked. */
  block: string
  explanation: string | null
  model_error: string | null
  threat: ThreatProbeResult
  /** Pawns the player would lose by passing. Null when the probe could not run. */
  threat_cost: number | null
  /** The free move was worth at least a pawn — a real threat, not just a move. */
  threatened: boolean
  /** What the refutation itself would have won with a free move. Null when it
      was not even legal before the move (a recapture, say). */
  reply_threat_cost: number | null
  /** The refutation WAS the threat: about as strong as the best free move. */
  threat_is_reply: boolean
  reply_uci: string | null
  tactics: string[]
  visibility_depth: number | null
  visibility: string
  engine_ms: number
  model_ms: number
}

export interface EvidenceReport {
  game_id: string
  player_color: string
  opening: string
  played_at: string
  model: string
  flagged_total: number
  explained: ExplainedMistake[]
  engine_ms_total: number
  model_ms_total: number
  engine_ms_per_mistake: number
  model_ms_per_mistake: number
}

// ── Rule validation (Phase 3) ────────────────────────────────────────────────
// Hand labels for the player's own mistakes, and how the rules score against
// them. snake_case: the backend serialises records through Jackson's naming
// strategy, and the Phase 2 lab shipped camelCase types once already.

/** The whole-library diagnosis job (Phase 9). Counts are fresh whenever no job is in flight. */
export interface LibraryStatus {
  state: 'IDLE' | 'QUEUED' | 'RUNNING' | 'DONE' | 'STOPPED' | 'FAILED'
  built: number
  rebuilt: number
  failed: number
  missing: number
  stale: number
  /** Phase 9b: commentary written by the trained model this run, and diagnoses still without it. */
  commented: number
  uncommented: number
  commentary_enabled: boolean
  started_at: string | null
  finished_at: string | null
  error: string | null
}

export interface BuildResult {
  built: number
  failed: number
  total_built: number
  remaining: number
  millis: number
}

/** A mistake to label. Deliberately carries no rule verdict. */
export interface LabelCard {
  id: string
  fen: string
  player: string
  move_label: string
  played_san: string
  played_uci: string
  best_san: string
  best_uci: string
  severity: string | null
  phase: string
  played_line: string[]
  best_line: string[]
  /** The R3 evidence graph, as text — facts only. */
  evidence: string
  labelled: number
  built: number
  target: number
}

export interface MechanismScore {
  mechanism: string
  true_positives: number
  false_positives: number
  false_negatives: number
  precision: number | null
  precision_ci: [number, number] | null
  recall: number | null
  recall_ci: [number, number] | null
}

// ── "Why?" (Phase 4) ─────────────────────────────────────────────────────────
// One mistake's verified diagnosis: the rules' explanation, its claims as steps,
// and the board that shows each step. snake_case, as the backend sends it; the
// `boards` keys (P0, PP, PB, PC) are map keys and keep their case.

export interface WhyArrow {
  from: string
  to: string
  /** What the arrow is. The page picks the colour. */
  kind: 'PLAYED' | 'BEST' | 'REPLY' | 'THREAT'
}

export interface WhyStep {
  type: string
  text: string
  /** A key of `boards`. */
  board: string
  arrows: WhyArrow[]
}

export interface WhyBoard {
  id: string
  title: string
  fen: string
}

export interface MistakeDiagnosis {
  player: string
  played_san: string
  played_uci: string
  best_san: string
  best_uci: string
  eval_before: number | null
  eval_after: number | null
  consequence: string
  mechanism: string
  motif: string
  visibility: string
  composite: boolean
  explanation: string
  verified: boolean
  diagnosed_by: string
  critical_reply: string | null
  /** Half-move of the played line where the loss is complete (0: nothing lost). */
  lands_at_ply: number
  played_line: string[]
  best_line: string[]
  steps: WhyStep[]
  boards: Record<string, WhyBoard>
}

export interface MistakeWhy {
  game_id: string
  ply: number
  move_label: string
  diagnosis: MistakeDiagnosis
  facts: string[]
}

export interface FreshScores {
  labelled: number
  consequence_agreement: number | null
  consequence_ci: [number, number] | null
  single_cause_accuracy: number | null
  single_cause_labelled: number
  single_cause_ci: [number, number] | null
}

/** A labelled mistake reopened for review: the card, plus your own saved label. */
export interface LabelReview {
  card: LabelCard
  consequence: string
  mechanism: string
  note: string | null
}

export interface RuleReport {
  built: number
  labelled: number
  target: number
  /** Graphs from an older builder: their verdicts predate the current rules. */
  stale: number
  consequence_agreement: number | null
  consequence_ci: [number, number] | null
  single_cause_accuracy: number | null
  single_cause_labelled: number
  mechanisms: MechanismScore[]
  composite_rate: number
  not_concrete_rate: number
  rule_diagnoses_failing_verification: number
  budget: {
    graphs: number
    over_budget: number
    max_items: number
    median_tokens: number
    p95_tokens: number
    max_tokens: number
  }
  disagreements: {
    id: string
    move_label: string
    human_consequence: string
    rule_consequence: string
    human_mechanism: string
    rule_mechanisms: string
    note: string | null
  }[]
  /** Scores on the labels given after the first 100, the ones the rules were not tuned on. */
  fresh: FreshScores
}
