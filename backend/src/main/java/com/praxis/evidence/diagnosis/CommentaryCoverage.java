package com.praxis.evidence.diagnosis;

import com.praxis.evidence.graph.EvidenceGraph;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Whether a commentary says what mattered, not only things that are true.
 *
 * <p>The verifier checks every claim a commentary makes. It cannot see a claim
 * left out. On a disputed drill card, 21...Nh5, the commentary said "allows
 * Qxe7, a fork on d6, a7, and f7": every claim true, and the queen Qxe7 took
 * never mentioned. A player read it as a fork that wins pawns.
 *
 * <p>The check is deliberately narrow: when the critical reply takes a queen or a
 * rook at once, the commentary has to name that piece. Otherwise the card shows
 * the rules' explanation, which always names it.
 */
public final class CommentaryCoverage {

    private CommentaryCoverage() {}

    /** A rook or more: losing one is the point of the mistake, and has to be said. */
    static final int MAJOR = 5;

    /** The piece the critical reply takes at once that the text must name, or null when none must be. */
    public static String mustName(EvidenceGraph g) {
        var r = g.reply();
        if (r == null || r.losses() == null) return null;
        return r.losses().stream()
                .filter(l -> l.ply() == 1 && l.value() >= MAJOR && l.piece() != null)
                .map(EvidenceGraph.Taken::piece)
                .findFirst().orElse(null);
    }

    /** True when the text names the piece R1 takes at once, or no such piece is taken. */
    public static boolean covers(EvidenceGraph g, String text) {
        String piece = mustName(g);
        if (piece == null) return true;
        if (text == null) return false;
        return Pattern.compile("\\b" + Pattern.quote(piece.toLowerCase(Locale.ROOT)) + "s?\\b")
                .matcher(text.toLowerCase(Locale.ROOT)).find();
    }
}
