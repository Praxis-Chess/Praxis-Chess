package com.praxis.service.chesscom;

import com.praxis.service.OpeningFromPgn;
import com.praxis.service.EcoTable;
import com.praxis.service.settings.PlayerIdentity;
import com.praxis.service.settings.SyncWindow;
import com.praxis.service.settings.SettingsService;
import com.praxis.config.PraxisClock;
import com.praxis.domain.Game;
import com.praxis.domain.GameKind;
import com.praxis.domain.SyncHistory;
import com.praxis.domain.enums.AnalysisStatus;
import com.praxis.pipeline.AnalysisPipelineOrchestrator;
import com.praxis.pipeline.AnalysisProgressTracker;
import com.praxis.repository.GameRepository;
import com.praxis.repository.SyncHistoryRepository;
import com.praxis.service.chesscom.dto.ChessComGame;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

@Service
public class SyncService {

    private static final Logger log = LoggerFactory.getLogger(SyncService.class);

    private final ChessComApiClient apiClient;
    private final GameRepository gameRepository;
    private final SyncHistoryRepository syncHistoryRepository;
    private final AnalysisPipelineOrchestrator pipelineOrchestrator;
    private final AnalysisProgressTracker progressTracker;
    private final PlayerIdentity player;
    private final SettingsService settings;
    private final PraxisClock clock;
    private final EcoTable ecoTable;

    // In-memory sync state
    private volatile boolean syncing = false;
    private volatile boolean syncQueued = false;

    // Cached Chess.com game ids for the current month — avoids hammering the API.
    // The ids are cached, not the count: "new" is worked out against the database
    // on every call, so a game stops counting the moment it is synced.
    private volatile Set<String> cachedRemoteIds = Set.of();
    private volatile long newGamesCacheTimestamp = 0L;
    /** Whose games the cache above holds: a username changed in Settings must not reuse it. */
    private volatile String cachedRemoteUser = "";
    private static final long NEW_GAMES_CACHE_TTL_MS = 10 * 60 * 60 * 1000L; // 10 hours
    private final AtomicInteger gamesFetched  = new AtomicInteger(0);
    private final AtomicInteger gamesQueued   = new AtomicInteger(0);
    private final AtomicReference<String> lastSyncedAt = new AtomicReference<>("Never");

    public SyncService(ChessComApiClient apiClient,
                       GameRepository gameRepository,
                       SyncHistoryRepository syncHistoryRepository,
                       AnalysisPipelineOrchestrator pipelineOrchestrator,
                       AnalysisProgressTracker progressTracker,
                       PlayerIdentity player,
                       SettingsService settings,
                       PraxisClock clock,
                       EcoTable ecoTable) {
        this.apiClient = apiClient;
        this.gameRepository = gameRepository;
        this.syncHistoryRepository = syncHistoryRepository;
        this.pipelineOrchestrator = pipelineOrchestrator;
        this.progressTracker = progressTracker;
        this.player = player;
        this.settings = settings;
        this.clock = clock;
        this.ecoTable = ecoTable;
    }

    @Transactional
    public int sync(String username, int months) {
        if (syncing) {
            log.info("Sync already in progress, skipping");
            return 0;
        }

        String effectiveUsername = username != null ? username : player.username();
        syncQueued = false;
        syncing = true;
        gamesFetched.set(0);
        gamesQueued.set(0);

        try {
            List<Game> newGames = new ArrayList<>();
            YearMonth current = YearMonth.from(clock.today());

            // The configured sync range when one is set; otherwise the previous
            // behaviour, the last `months` months (Sync Now 1, Re-Sync 3).
            SyncWindow window = settings.syncWindow(months);
            List<YearMonth> archives = window.months(clock.today());
            log.info("Syncing {} to {} ({} monthly archive{})", window.from(), window.to(),
                    archives.size(), archives.size() == 1 ? "" : "s");

            for (YearMonth ym : archives) {

                // A completed month is immutable — once synced it can never gain
                // games, so the history record is a valid cache. The CURRENT month
                // is still accumulating, so it must be re-fetched every time.
                // Skipping it made "Sync Now" a no-op for exactly the games the
                // user just played, which is the only reason to press it.
                boolean isCurrentMonth = ym.equals(current);
                if (!isCurrentMonth
                        && syncHistoryRepository.existsByUsernameAndYearAndMonth(
                                effectiveUsername, ym.getYear(), ym.getMonthValue())) {
                    log.debug("Month {}/{} already synced, skipping", ym.getYear(), ym.getMonthValue());
                    continue;
                }

                List<ChessComGame> fetched = apiClient.fetchGames(effectiveUsername, ym.getYear(), ym.getMonthValue());
                int persisted = 0;

                for (ChessComGame cg : fetched) {
                    if (cg.uuid() == null) continue;
                    if (gameRepository.existsByChessComId(cg.uuid())) {
                        // Backfill accuracy for games synced before the accuracy field was added
                        gameRepository.findByChessComId(cg.uuid()).ifPresent(existing -> {
                            // What kind of game it is, from the archive, for games synced before it was read.
                            if (cg.rated() != null && !cg.rated().equals(existing.getRated())
                                    || existing.getRules() == null && cg.rules() != null) {
                                existing.setRated(GameKind.rated(cg.rated(), existing.getRawPgn()));
                                existing.setRules(GameKind.rules(cg.rules(), existing.getRawPgn()));
                                gameRepository.save(existing);
                            }
                            if (existing.getAccuracy() == null) {
                                boolean piw = effectiveUsername.equalsIgnoreCase(cg.white().username());
                                Double acc = piw ? cg.white().accuracy() : cg.black().accuracy();
                                if (acc != null) {
                                    existing.setAccuracy(acc);
                                    gameRepository.save(existing);
                                }
                            }
                        });
                        continue;
                    }
                    Game game = toEntity(cg, effectiveUsername);
                    // A range starting mid-month still fetches the whole archive;
                    // games outside the range are left for a later, wider sync.
                    if (!window.contains(clock.dateOf(game.getPlayedAt()))) continue;
                    gameRepository.save(game);
                    newGames.add(game);
                    persisted++;
                }

                // Upsert, not insert. The current month is now re-synced on every
                // press, so a blind insert would add a duplicate row each time.
                // Only a month the window covers from its first day to its last may
                // be cached as synced (SyncWindow.coversWholeMonth). A partial month is
                // re-fetched next time: one extra API call, and the only way the rest
                // of it ever gets synced.
                if (window.coversWholeMonth(ym)) {
                    final int persistedCount = persisted;
                    syncHistoryRepository
                            .findByUsernameAndYearAndMonth(effectiveUsername, ym.getYear(), ym.getMonthValue())
                            .ifPresentOrElse(
                                    existing -> {
                                        existing.setGamesFetched(existing.getGamesFetched() + persistedCount);
                                        syncHistoryRepository.save(existing);
                                    },
                                    () -> syncHistoryRepository.save(SyncHistory.builder()
                                            .username(effectiveUsername)
                                            .year(ym.getYear())
                                            .month(ym.getMonthValue())
                                            .gamesFetched(persistedCount)
                                            .build()));
                }

                gamesFetched.addAndGet(persisted);
                log.info("Synced {}/{}: {} new games", ym.getYear(), ym.getMonthValue(), persisted);
            }

            lastSyncedAt.set(OffsetDateTime.now(ZoneOffset.UTC).toString());
            // Every time class is synced; only games inside the analysis range and
            // the analysed time classes (rapid by default) are analysed automatically.
            // The rest are stored as PENDING and show up on the Settings coverage view.
            List<Game> toAnalyse = newGames.stream()
                    .filter(settings::inAnalysisScope)
                    .toList();
            gamesQueued.set(toAnalyse.size());

            if (!toAnalyse.isEmpty()) {
                progressTracker.setQueued(true);
                pipelineOrchestrator.analyzeGames(toAnalyse, effectiveUsername);
            }

            return newGames.size();
        } finally {
            syncing = false;
            // A finished sync may have fetched games Chess.com added since the last
            // check; look again next time rather than trusting a stale id list.
            newGamesCacheTimestamp = 0L;
        }
    }

    /** A sync is running or waiting to; no database call. */
    public boolean busy() {
        return syncing || syncQueued;
    }

    public SyncStatus getStatus() {
        String username = player.username();
        long pending  = gameRepository.countByUsernameAndAnalysisStatusInTimeClasses(username, AnalysisStatus.PENDING,
                settings.analysisTimeClasses(), SettingsService.TIME_CLASSES);
        long analyzed = gameRepository.countByUsernameAndAnalysisStatus(username, AnalysisStatus.ANALYZED);
        // Always read from DB so it survives server restarts
        String lastSync = syncHistoryRepository
                .findTopByUsernameOrderBySyncedAtDesc(username)
                .map(sh -> sh.getSyncedAt().toString())
                .orElse("Never");
        return new SyncStatus((syncing || syncQueued) ? "SYNCING" : (pending > 0 ? "ANALYZING" : "IDLE"),
                gamesFetched.get(), (int) analyzed, (int) pending, lastSync);
    }

    public void enqueueSyncFlag() {
        this.syncQueued = true;
        // Invalidate the cache so next check sees fresh data after a sync
        this.newGamesCacheTimestamp = 0L;
    }

    /**
     * Checks Chess.com for games in the current month that aren't in our DB yet.
     * Result is cached for {@link #NEW_GAMES_CACHE_TTL_MS} to stay well within rate limits.
     */
    public int countNewGamesAvailable() {
        long now = System.currentTimeMillis();
        String username = player.username();
        if (username.isEmpty()) return 0;
        if (now - newGamesCacheTimestamp >= NEW_GAMES_CACHE_TTL_MS || !username.equals(cachedRemoteUser)) {
            LocalDate today = clock.today();
            try {
                Set<String> remote = new HashSet<>();
                for (ChessComGame g : apiClient.fetchGames(username, today.getYear(), today.getMonthValue())) {
                    if (g.uuid() != null) remote.add(g.uuid());
                }
                cachedRemoteIds = remote;
                cachedRemoteUser = username;
                newGamesCacheTimestamp = now;
            } catch (Exception e) {
                log.warn("Failed to check for new Chess.com games: {}", e.getMessage());
                return 0;
            }
        }
        Set<String> knownIds = new HashSet<>(gameRepository.findAllChessComIdsByUsername(username));
        return (int) cachedRemoteIds.stream().filter(id -> !knownIds.contains(id)).count();
    }

    public void clearSyncHistory(String username, int months) {
        for (YearMonth ym : settings.syncWindow(months).months(clock.today())) {
            syncHistoryRepository.deleteByUsernameAndYearAndMonth(username, ym.getYear(), ym.getMonthValue());
        }
    }

    public int forceResync(String username, int months) {
        String effectiveUsername = username != null ? username : player.username();
        clearSyncHistory(effectiveUsername, months);
        return sync(username, months);
    }

    private Game toEntity(ChessComGame cg, String username) {
        boolean playerIsWhite = username.equalsIgnoreCase(cg.white().username());
        String playerColor = playerIsWhite ? "white" : "black";
        String rawResult = playerIsWhite ? cg.white().result() : cg.black().result();
        String result = normalizeResult(rawResult);
        OffsetDateTime playedAt = OffsetDateTime.ofInstant(Instant.ofEpochSecond(cg.endTime()), ZoneOffset.UTC);

        Double accuracy = playerIsWhite ? cg.white().accuracy() : cg.black().accuracy();
        // The opening from the PGN header now, not only after analysis (N11).
        String eco = OpeningFromPgn.eco(cg.pgn());

        return Game.builder()
                .chessComId(cg.uuid())
                .username(username)
                .playedAt(playedAt)
                .timeControl(cg.timeControl())
                .timeClass(cg.timeClass())
                .playerColor(playerColor)
                .result(result)
                .rawPgn(cg.pgn())
                .rated(GameKind.rated(cg.rated(), cg.pgn()))
                .rules(GameKind.rules(cg.rules(), cg.pgn()))
                .whiteRating(cg.white().rating())
                .blackRating(cg.black().rating())
                .accuracy(accuracy)
                .openingEco(eco)
                .openingName(ecoTable.lookup(eco))
                .analysisStatus(AnalysisStatus.PENDING)
                .build();
    }

    private String normalizeResult(String chessComResult) {
        if (chessComResult == null) return "draw";
        return switch (chessComResult) {
            case "win" -> "win";
            case "resigned", "checkmated", "timeout", "abandoned", "lose" -> "loss";
            default -> "draw";
        };
    }

    public record SyncStatus(String state, int gamesFetched, int gamesAnalyzed, int gamesPending, String lastSyncedAt) {}
}
