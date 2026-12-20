package com.praxis.domain;

import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.CreationTimestamp;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * A mistake explanation the player says is wrong or misleading.
 *
 * <p>The verifier checks that every claim in an explanation is true; it cannot
 * check that the explanation names the reason that matters most. A player who
 * reads "a fork" where the queen was simply lost has found exactly that gap.
 * Kept as a list to review against the rules, never acted on automatically.
 *
 * <p>The position is named by (game, ply), as plan answers are: re-analysis
 * supersedes mistake rows, but the game and the ply stay the same. The text
 * that was shown is kept too, since a rebuild may change it.
 */
@Entity
@Table(name = "explanation_disputes", indexes = {
        @Index(name = "idx_explanation_disputes_user", columnList = "username, created_at"),
        @Index(name = "idx_explanation_disputes_position", columnList = "game_id, ply")
})
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
public class ExplanationDispute {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(nullable = false, length = 64)
    private String username;

    @Column(name = "game_id", nullable = false)
    private UUID gameId;

    @Column(name = "ply", nullable = false)
    private int ply;

    /** The move the explanation is about, as written ("Nh5"). */
    @Column(name = "move_played", length = 16)
    private String movePlayed;

    /** The explanation as the player read it. */
    @Column(name = "explanation", columnDefinition = "TEXT")
    private String explanation;

    /** What the player says is wrong, in their words. Optional. */
    @Column(name = "note", columnDefinition = "TEXT")
    private String note;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt;
}
