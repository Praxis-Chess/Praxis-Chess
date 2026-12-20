package com.praxis.domain;

import jakarta.persistence.*;
import lombok.*;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * The evidence graph for one of the player's mistakes, the rules' labels for it,
 * and — once someone has looked — a human label (§17.1).
 *
 * <p><b>Keyed on the position, not on {@code move_errors}.</b> The plan called for
 * a foreign key to {@link MoveError}; this deliberately has none. Re-analysing a
 * game writes new {@code move_errors} rows with new IDs (the old ones are kept,
 * superseded), and a label is about a position and a move: (game, ply)
 * identifies those across any number of re-analyses. {@code moveErrorId} is a
 * plain, unconstrained reference, refreshed to the current row after each
 * analysis ({@code MistakeEvidenceRepository.relinkToCurrentMistakes}).
 *
 * <p>Updated in place (a rebuild, new commentary, a relabel), but never without
 * first copying the old row to {@link MistakeEvidenceHistory}.
 *
 * <p>Every taxonomy value is a plain string column, never a Java enum, because
 * Hibernate would turn an enum into a CHECK constraint that {@code ddl-auto:
 * update} never alters (§7.4) — the trap this project has hit four times.
 */
@Entity
@Table(name = "mistake_evidence",
        uniqueConstraints = @UniqueConstraint(name = "uk_mistake_evidence_position",
                columnNames = {"game_id", "move_number"}),
        indexes = {
                @Index(name = "idx_mistake_evidence_user_sample", columnList = "username, sample_key"),
                @Index(name = "idx_mistake_evidence_labelled", columnList = "labelled_at")
        })
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MistakeEvidence {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(nullable = false, length = 64)
    private String username;

    @Column(name = "game_id", nullable = false)
    private UUID gameId;

    /** Ply index in the game, as {@code move_errors.move_number}. */
    @Column(name = "move_number", nullable = false)
    private int moveNumber;

    @Column(name = "fen_before", nullable = false, columnDefinition = "text")
    private String fenBefore;

    @Column(name = "played_san", nullable = false, length = 16)
    private String playedSan;

    @Column(length = 16)
    private String severity;

    /** The move_errors row this was built from. No foreign key — see the class comment. */
    @Column(name = "move_error_id")
    private UUID moveErrorId;

    @Column(name = "graph_json", nullable = false, columnDefinition = "text")
    private String graphJson;

    @Column(name = "graph_version", nullable = false)
    private int graphVersion;

    @Column(name = "engine_depth", nullable = false)
    private int engineDepth;

    /** The settings version the game was analysed under, for like-for-like comparison. */
    @Column(name = "analysis_settings_id")
    private Long analysisSettingsId;

    // ── rules ────────────────────────────────────────────────────────────────

    @Column(name = "rule_consequence", length = 24)
    private String ruleConsequence;

    /** Every mechanism rule that fired, comma-separated, in rule order. */
    @Column(name = "rule_mechanisms", length = 160)
    private String ruleMechanisms;

    @Column(name = "rule_mechanism", length = 24)
    private String ruleMechanism;

    @Column(name = "rule_composite")
    private boolean ruleComposite;

    @Column(name = "rule_motif", length = 24)
    private String ruleMotif;

    @Column(name = "rule_visibility", length = 16)
    private String ruleVisibility;

    @Column(name = "rule_diagnosis_json", columnDefinition = "text")
    private String ruleDiagnosisJson;

    /** Whether the rules' own diagnosis passed the verifier. It must; a false here is a bug. */
    @Column(name = "rule_diagnosis_verified")
    private boolean ruleDiagnosisVerified;

    // ── budget (§6.6) ────────────────────────────────────────────────────────

    @Column(name = "item_count")
    private int itemCount;

    @Column(name = "token_estimate")
    private int tokenEstimate;

    @Column(name = "within_budget")
    private boolean withinBudget;

    /**
     * A stable pseudo-random position in the labelling queue. Labelling in this
     * order makes "the first 100 labelled" a random sample of the library rather
     * than its most recent games.
     */
    @Column(name = "sample_key", nullable = false)
    private int sampleKey;

    @Column(name = "built_at", nullable = false)
    private OffsetDateTime builtAt;

    /**
     * Built because someone opened the mistake's "Why?", not by the sample build.
     *
     * Kept apart because the labelling queue must stay a random sample: a
     * mistake opened on Game Analysis would otherwise jump the queue whenever its
     * sample key happened to be low, and the next labels would lean towards the
     * games the player chose to look at. Nullable, and null means false: the
     * column was added after rows existed.
     */
    @Column(name = "on_demand")
    private Boolean onDemand;

    // ── trained-model commentary (Phase 9b) ──────────────────────────────────

    /**
     * The trained model's explanation for this mistake, written from the same
     * evidence (R3) it was trained on. Shown as "AI commentary" only when
     * commentaryVerified is true: every claim in the answer passed the verifier.
     * A failed answer is kept for the record, never shown.
     */
    @Column(name = "commentary", columnDefinition = "text")
    private String commentary;

    @Column(name = "commentary_model", length = 64)
    private String commentaryModel;

    @Column(name = "commentary_verified")
    private Boolean commentaryVerified;

    @Column(name = "commentary_at")
    private OffsetDateTime commentaryAt;

    /**
     * Whether the commentary names the queen or rook the critical reply takes at
     * once (CommentaryCoverage). A verified commentary that leaves it out is not
     * shown: every claim in it can be true and still miss the point. Null until
     * checked.
     */
    @Column(name = "commentary_covers")
    private Boolean commentaryCovers;

    /** The commentary is shown: every claim passed the verifier, and it names what was lost. */
    public boolean commentaryShown() {
        return Boolean.TRUE.equals(commentaryVerified) && !Boolean.FALSE.equals(commentaryCovers);
    }

    // ── human label ──────────────────────────────────────────────────────────

    @Column(name = "human_consequence", length = 24)
    private String humanConsequence;

    @Column(name = "human_mechanism", length = 24)
    private String humanMechanism;

    @Column(name = "human_note", columnDefinition = "text")
    private String humanNote;

    @Column(name = "labelled_at")
    private OffsetDateTime labelledAt;

    /**
     * When a label was last changed on review. labelled_at keeps the FIRST
     * labelling time, because it is what separates the labels the rules were
     * tuned on from fresh ones (the Phase 3 gap); a review must not move a label
     * into the fresh set.
     */
    @Column(name = "relabelled_at")
    private OffsetDateTime relabelledAt;
}
