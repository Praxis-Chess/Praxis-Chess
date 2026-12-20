package com.praxis.evidence.diagnosis;

import com.praxis.domain.MistakeEvidence;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Commentary coverage")
class CommentaryCoverageTest {

    /** The disputed card's stored commentary: every claim true, and the queen never named. */
    static final String FORK_ONLY = "Nh5 blunders because it allows Qxe7, a fork on d6, a7, and f7 that costs "
            + "Black six pawns net. The better move Ng4+ would have made Qxe7 illegal, preventing this disaster.";

    @Test
    void aCommentaryThatLeavesOutTheQueenDoesNotCover() {
        var g = TestGraphs.openedLineToTheQueen();
        assertThat(CommentaryCoverage.mustName(g)).isEqualTo("queen");
        assertThat(CommentaryCoverage.covers(g, FORK_ONLY)).isFalse();
        assertThat(CommentaryCoverage.covers(g, "Nh5 lets Qxe7 take the Queen.")).isTrue();
    }

    /** The rules' own explanation always names it. */
    @Test
    void theRulesExplanationCovers() {
        var g = TestGraphs.openedLineToTheQueen();
        assertThat(CommentaryCoverage.covers(g, DiagnosisRules.diagnose(g).explanation())).isTrue();
    }

    /** Nothing major taken at once: nothing has to be named. */
    @Test
    void aSmallLossNeedsNoName() {
        var g = TestGraphs.differentThreat();
        assertThat(CommentaryCoverage.mustName(g)).isNull();
        assertThat(CommentaryCoverage.covers(g, "anything")).isTrue();
    }

    @Test
    void aCommentaryThatDoesNotCoverIsNotShown() {
        var e = new MistakeEvidence();
        e.setCommentaryVerified(true);
        assertThat(e.commentaryShown()).as("not checked yet").isTrue();
        e.setCommentaryCovers(false);
        assertThat(e.commentaryShown()).isFalse();
        e.setCommentaryCovers(true);
        e.setCommentaryVerified(false);
        assertThat(e.commentaryShown()).isFalse();
    }
}
