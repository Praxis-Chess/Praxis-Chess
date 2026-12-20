package com.praxis.domain;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Game kind: what statistics count")
class GameKindTest {

    static final String COACH = "[Event \"Play vs Coach\"]\n[White \"Coach-David\"]\n[BlackElo \"400\"]\n[TimeControl \"-\"]\n\n1. e4 e5";
    static final String CHESS960 = "[Event \"Let's Play! - Chess960\"]\n[Variant \"Chess960\"]\n[SetUp \"1\"]\n\n1. e4 e5";
    static final String DAILY = "[Event \"Let's Play!\"]\n[WhiteElo \"1300\"]\n[TimeControl \"1/259200\"]\n\n1. e4 e5";

    /** The disputed rating line: coach games put 400 between real daily games. */
    @Test
    void aCoachGameIsUnratedFromItsPgn() {
        assertThat(GameKind.rated(null, COACH)).isFalse();
        assertThat(GameKind.rules(null, COACH)).isEqualTo("chess");
        assertThat(GameKind.countsInStats(GameKind.rated(null, COACH), GameKind.rules(null, COACH))).isFalse();
    }

    @Test
    void chess960IsAVariantFromItsPgn() {
        assertThat(GameKind.rules(null, CHESS960)).isEqualTo("chess960");
        assertThat(GameKind.countsInStats(GameKind.rated(null, CHESS960), "chess960")).isFalse();
    }

    /** A PGN cannot say whether a standard game was rated: unknown, and unknown counts. */
    @Test
    void anOrdinaryGameCounts() {
        assertThat(GameKind.rated(null, DAILY)).isNull();
        assertThat(GameKind.rules(null, DAILY)).isEqualTo("chess");
        assertThat(GameKind.countsInStats(null, "chess")).isTrue();
        assertThat(GameKind.countsInStats(null, null)).as("not judged yet").isTrue();
    }

    /** The archive's own fields win over anything read from the PGN. */
    @Test
    void theArchiveSaysFirst() {
        assertThat(GameKind.rated(false, DAILY)).isFalse();
        assertThat(GameKind.rated(true, COACH)).isTrue();
        assertThat(GameKind.rules("chess960", DAILY)).isEqualTo("chess960");
        assertThat(GameKind.rules("threecheck", null)).isEqualTo("threecheck");
        assertThat(GameKind.normalise("Three-check")).isEqualTo("threecheck");
    }
}
