package com.praxis.service.drills;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.praxis.config.AppProperties;
import com.praxis.config.PraxisClock;
import com.praxis.domain.Attempt;
import com.praxis.domain.Card;
import com.praxis.domain.DrillSession;
import com.praxis.domain.MetricSnapshot;
import com.praxis.domain.enums.AttemptRating;
import com.praxis.domain.enums.CardStatus;
import com.praxis.domain.enums.GamePhase;
import com.praxis.domain.enums.MeaningfulActivity;
import com.praxis.repository.*;
import com.praxis.service.diagnosis.VerifiedMistakes;
import com.praxis.service.practice.PracticeLedgerService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Session engine: composes, runs, resumes, and completes drill sessions.
 *
 * Session composition (per session, ~20 min / ~55 s per card ≈ 22 cards):
 *   60% due reviews  — overdue cards, oldest first
 *   30% new cards    — newest blunders first (from CardGeneratorService order)
 *   10% stretch      — cards due in next 3 days (early retrieval practice)
 *
 * Anti-memorisation (sibling rotation):
 *   Cards sharing the same (motif + phase) as the immediately previous card are
 *   deferred to the end of the queue so the user can't pattern-match across siblings.
 *
 * Resumption:
 *   An incomplete session is returned as-is from findOrCreate so the user picks up
 *   where they left off.
 */
@Service
public class SessionEngineService {

    private static final Logger log = LoggerFactory.getLogger(SessionEngineService.class);

    // Session budget
    private static final int BUDGET_MINUTES    = 20;
    private static final int SECONDS_PER_CARD  = 55;
    private static final int MAX_SESSION_CARDS = BUDGET_MINUTES * 60 / SECONDS_PER_CARD; // ≈ 21

    // Reviews take at most this share of a session; new cards (up to
    // DeckRule.NEW_PER_DAY) and cards due soon fill the rest.
    private static final double RATIO_DUE     = 0.60;

    private final CardRepository cardRepository;
    private final DrillSessionRepository sessionRepository;
    private final AttemptRepository attemptRepository;
    private final MetricSnapshotRepository snapshotRepository;
    private final SchedulerStrategy scheduler;
    private final AppProperties appProperties;
    private final ObjectMapper objectMapper;
    private final PracticeLedgerService practiceLedger;
    private final PraxisClock clock;
    private final VerifiedMistakes verified;

    public SessionEngineService(CardRepository cardRepository,
                                DrillSessionRepository sessionRepository,
                                AttemptRepository attemptRepository,
                                MetricSnapshotRepository snapshotRepository,
                                SchedulerStrategy scheduler,
                                AppProperties appProperties,
                                ObjectMapper objectMapper,
                                PracticeLedgerService practiceLedger,
                                PraxisClock clock,
                                VerifiedMistakes verified) {
        this.cardRepository = cardRepository;
        this.sessionRepository = sessionRepository;
        this.attemptRepository = attemptRepository;
        this.snapshotRepository = snapshotRepository;
        this.scheduler = scheduler;
        this.appProperties = appProperties;
        this.objectMapper = objectMapper;
        this.practiceLedger = practiceLedger;
        this.verified = verified;
        this.clock = clock;
    }

    // --- Session lifecycle ---

    /**
     * Resume today's unfinished session, or start a new one.
     *
     * An unfinished session is resumed only if it was started today and still
     * has a card to show. One left from an earlier day was built from that day's
     * due cards, and its cards may no longer exist: re-analysis and the deck
     * rule replace them. Resuming such a session served its first missing card
     * as "nothing next", which the page reads as "No cards due" while the deck
     * holds new cards. So an old or empty session is set aside, and missing
     * cards are dropped from one that is resumed.
     */
    @Transactional
    public DrillSession findOrCreateSession(String username) {
        DrillSession open = sessionRepository.findLatestIncomplete(username).orElse(null);
        if (open != null) {
            if (clock.today().equals(clock.dateOf(open.getStartedAt())) && dropMissingCards(open)) return open;
            setAside(open);
        }
        return createSession(username);
    }

    /**
     * Removes cards that no longer exist, or are suspended, from the part of the
     * queue not yet answered. True if a card is left to show.
     */
    private boolean dropMissingCards(DrillSession session) {
        List<UUID> queue = parseQueue(session.getCardQueue());
        int done = Math.min(session.getCardsCompleted(), queue.size());
        List<UUID> remaining = queue.subList(done, queue.size());
        java.util.Set<UUID> usable = new java.util.HashSet<>();
        for (Card c : cardRepository.findAllById(remaining)) {
            if (c.getStatus() != CardStatus.SUSPENDED) usable.add(c.getId());
        }
        List<UUID> kept = new ArrayList<>(queue.subList(0, done));
        remaining.stream().filter(usable::contains).forEach(kept::add);
        if (kept.size() != queue.size()) {
            session.setCardQueue(toJson(kept));
            session.setCardsTotal(kept.size());
            sessionRepository.save(session);
            log.info("Session {}: dropped {} card(s) that no longer exist", session.getId(), queue.size() - kept.size());
        }
        return kept.size() > done;
    }

    /**
     * Closes an unfinished session without finishing it: completed, with no
     * completion time, and nothing recorded in the practice ledger.
     */
    private void setAside(DrillSession session) {
        session.setCompleted(true);
        session.setCompletedAt(null);
        sessionRepository.save(session);
        log.info("Set aside unfinished session {} from {}", session.getId(), session.getStartedAt());
    }

    @Transactional
    public DrillSession createSession(String username) {
        LocalDate today = clock.today();
        // New cards are due the day they are made (DeckRule, D8): count them as new, not as due reviews.
        List<Card> due     = cardRepository.findDueCards(username, today).stream()
                .filter(c -> c.getStatus() != CardStatus.NEW)
                .toList();
        List<Card> newCards = cardRepository.findByUsernameAndStatusOrderByCreatedAtAsc(username, CardStatus.NEW);
        long introducedToday = cardRepository.countIntroducedSince(username,
                today.atStartOfDay(clock.zone()).toOffsetDateTime());
        int newLeftToday = (int) Math.max(0, DeckRule.NEW_PER_DAY - introducedToday);
        // Stretch: cards due in next 3 days
        LocalDate stretchHorizon = today.plusDays(3);
        List<Card> stretch = cardRepository.findDueCards(username, stretchHorizon).stream()
                .filter(c -> c.getDueDate() != null && c.getDueDate().isAfter(today))
                .toList();

        // Reviews first, up to their share. New cards then take the slots the
        // reviews left free, up to the day's allowance, so a day with nothing to
        // review still drills the new cards Today counts as due (DeckRule).
        // Cards due in the next three days fill whatever is left.
        int nDue     = Math.min(due.size(), (int) Math.round(MAX_SESSION_CARDS * RATIO_DUE));
        int nNew     = Math.min(newLeftToday, MAX_SESSION_CARDS - nDue);
        int nStretch = MAX_SESSION_CARDS - nDue - Math.min(nNew, newCards.size());

        List<Card> queue = new ArrayList<>();
        queue.addAll(take(due,      nDue));
        queue.addAll(take(newCards, nNew));
        queue.addAll(take(stretch,  nStretch));

        // Sibling rotation: shuffle so same (motif+phase) cards are not adjacent
        queue = siblingRotate(queue);

        List<UUID> ids = queue.stream().map(Card::getId).toList();
        String queueJson = toJson(ids);

        DrillSession session = DrillSession.builder()
                .username(username)
                .cardQueue(queueJson)
                .budgetMinutes(BUDGET_MINUTES)
                .cardsTotal(ids.size())
                .build();
        sessionRepository.save(session);
        log.info("Created session for {}: {} cards ({} due, {} new, {} stretch)",
                username, ids.size(),
                Math.min(due.size(), nDue),
                Math.min(newCards.size(), nNew),
                Math.min(stretch.size(), nStretch));
        return session;
    }

    /**
     * Record an attempt and advance the card's FSRS state.
     *
     * @param sessionId  the active session
     * @param cardId     the card being rated
     * @param movePlayed UCI move played by the user (null if answer was revealed)
     * @param correct    whether the move matched the engine's best move
     * @param rating     FSRS self-rating after seeing the answer
     * @param responseMs time from card display to first move, in milliseconds
     */
    @Transactional
    public Attempt recordAttempt(UUID sessionId, UUID cardId,
                                 String movePlayed, boolean correct,
                                 AttemptRating rating, Long responseMs) {
        DrillSession session = sessionRepository.findById(sessionId)
                .orElseThrow(() -> new IllegalArgumentException("Session not found: " + sessionId));
        Card card = cardRepository.findById(cardId)
                .orElseThrow(() -> new IllegalArgumentException("Card not found: " + cardId));

        // Persist attempt
        Attempt attempt = Attempt.builder()
                .card(card)
                .session(session)
                .movePlayed(movePlayed)
                .correct(correct)
                .rating(rating)
                .responseMs(responseMs)
                .build();
        attemptRepository.save(attempt);

        // Advance FSRS
        Card updated = scheduler.schedule(card, rating);
        cardRepository.save(updated);

        // The day is marked HERE, on the graded attempt — not at session
        // completion. updateDailySnapshot used to run only from completeSession,
        // so five cards of a twelve-card session that was never finished wrote no
        // row at all: the Progress page under-reported it and a streak would have
        // called it a day off.
        recordAttemptInSnapshot(session, attempt, updated);
        recordAfterCommit(session.getUsername(), MeaningfulActivity.DRILL_COMPLETED);

        // Advance session counter
        session.setCardsCompleted(session.getCardsCompleted() + 1);
        if (session.getCardsCompleted() >= session.getCardsTotal()) {
            completeSession(session);
        }
        sessionRepository.save(session);

        return attempt;
    }

    @Transactional
    public void completeSession(DrillSession session) {
        session.setCompleted(true);
        session.setCompletedAt(OffsetDateTime.now(ZoneOffset.UTC));
        recordAfterCommit(session.getUsername(), MeaningfulActivity.SESSION_COMPLETED);
    }

    /**
     * The practice ledger writes the same row of metric_snapshots as the
     * attempt, but in its own transaction (PracticeDayWriter, REQUIRES_NEW).
     * Called inside this one, it could not see the row the attempt had just
     * queued: on the day's first drill it inserted its own and committed, and
     * this transaction's insert then failed on (username, snapshot_date). Later
     * in the day this transaction's update would overwrite the ledger's change.
     * So the ledger records only once this transaction has committed, when the
     * row it reads is the one the attempt wrote.
     */
    private void recordAfterCommit(String username, MeaningfulActivity activity) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            practiceLedger.record(username, activity);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                practiceLedger.record(username, activity);
            }
        });
    }

    // --- Snapshot ---

    /**
     * Fold ONE graded attempt into today's row.
     *
     * Per attempt, not per session. The previous version re-read every attempt in
     * the session and added the totals, which is only correct if it runs exactly
     * once — moving that call to the attempt path would have counted attempt one
     * twice, attempt two three times, and so on.
     */
    private void recordAttemptInSnapshot(DrillSession session, Attempt attempt, Card card) {
        LocalDate today = clock.today();

        MetricSnapshot snap = snapshotRepository
                .findByUsernameAndSnapshotDate(session.getUsername(), today)
                .orElse(MetricSnapshot.builder()
                        .username(session.getUsername())
                        .snapshotDate(today)
                        .build());

        int before = snap.getCardsReviewed();
        snap.setCardsReviewed(before + 1);
        if (attempt.isCorrect()) snap.setCardsCorrect(snap.getCardsCorrect() + 1);
        if (attempt.getRating() == AttemptRating.AGAIN) snap.setCardsAgain(snap.getCardsAgain() + 1);

        GamePhase phase = card.getSourceError() == null ? null : card.getSourceError().getGamePhase();
        if (phase != null) {
            switch (phase) {
                case OPENING    -> { snap.setOpeningTotal(snap.getOpeningTotal() + 1);
                                    if (attempt.isCorrect()) snap.setOpeningCorrect(snap.getOpeningCorrect() + 1); }
                case MIDDLEGAME -> { snap.setMiddlegameTotal(snap.getMiddlegameTotal() + 1);
                                    if (attempt.isCorrect()) snap.setMiddlegameCorrect(snap.getMiddlegameCorrect() + 1); }
                case ENDGAME    -> { snap.setEndgameTotal(snap.getEndgameTotal() + 1);
                                    if (attempt.isCorrect()) snap.setEndgameCorrect(snap.getEndgameCorrect() + 1); }
            }
        }

        // Running mean, since the batch is no longer available to average over.
        double prev = snap.getAvgIntervalDays() == null ? 0.0 : snap.getAvgIntervalDays();
        double avg = (prev * before + card.getIntervalDays()) / (before + 1);
        snap.setAvgIntervalDays(Math.round(avg * 10.0) / 10.0);
        snap.setUpdatedAt(OffsetDateTime.now(ZoneOffset.UTC));

        snapshotRepository.save(snap);
    }

    // --- Helpers ---

    private List<Card> take(List<Card> list, int n) {
        return list.stream().limit(n).collect(Collectors.toList());
    }

    /**
     * Sibling rotation: reorder so that cards with identical (motif + phase) are not adjacent.
     * Uses a round-robin interleave across motif groups.
     */
    private List<Card> siblingRotate(List<Card> cards) {
        Map<String, List<Card>> groups = new LinkedHashMap<>();
        // The verified motif of each card's mistake (Phase 12), one lookup per game.
        Map<UUID, Map<Integer, VerifiedMistakes.Diagnosis>> byGame = new HashMap<>();
        for (Card c : cards) {
            String motif = "NONE";
            if (c.getSourceError() != null && c.getSourceError().getGame() != null) {
                var d = byGame.computeIfAbsent(c.getSourceError().getGame().getId(), verified::forGame)
                        .get(c.getSourceError().getMoveNumber());
                if (d != null && d.motif() != null) motif = d.motif();
            }
            String phase = c.getSourceError() != null && c.getSourceError().getGamePhase() != null
                    ? c.getSourceError().getGamePhase().name() : "NONE";
            groups.computeIfAbsent(motif + "_" + phase, k -> new ArrayList<>()).add(c);
        }
        List<List<Card>> lists = new ArrayList<>(groups.values());
        List<Card> result = new ArrayList<>(cards.size());
        boolean added = true;
        while (added) {
            added = false;
            for (List<Card> g : lists) {
                if (!g.isEmpty()) {
                    result.add(g.remove(0));
                    added = true;
                }
            }
        }
        return result;
    }

    private String toJson(List<UUID> ids) {
        try {
            return objectMapper.writeValueAsString(ids);
        } catch (Exception e) {
            throw new RuntimeException("Failed to serialize card queue", e);
        }
    }

    public List<UUID> parseQueue(String json) {
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (Exception e) {
            throw new RuntimeException("Failed to parse card queue", e);
        }
    }
}
