package com.praxis.domain;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Whether a Chess.com game is rated standard chess, which is what statistics are about.
 *
 * <p>Coach games ("Play vs Coach") are unrated, and Chess.com records the
 * player's rating in them as a placeholder 400. Chess960 has a rating of its
 * own. Folded into the daily rating line, both made it dive to 400 and back
 * between real games. Such games are still analysed, and their mistakes still
 * become drills; they are left out of ratings, win rates, openings and patterns.
 *
 * <p>Chess.com's archive says {@code rated} and {@code rules} on each game. Games
 * synced before those were read are judged from their PGN: a {@code Variant}
 * header gives the rules, and a coach game says so in its {@code Event}. A PGN
 * cannot say whether a standard game was rated, so that stays unknown, and
 * unknown counts.
 */
public final class GameKind {

    private GameKind() {}

    /** Standard chess, as Chess.com names it in {@code rules}. */
    public static final String CHESS = "chess";

    private static final Pattern VARIANT = Pattern.compile("\\[Variant \"([^\"]+)\"\\]");
    private static final Pattern EVENT = Pattern.compile("\\[Event \"([^\"]*)\"\\]");

    /** True unless the game is known to be unrated, or is not standard chess. */
    public static boolean countsInStats(Boolean rated, String rules) {
        return !Boolean.FALSE.equals(rated) && (rules == null || CHESS.equals(rules));
    }

    /** The rules from the archive when it says, else from the PGN: "chess", "chess960", … */
    public static String rules(String fromArchive, String pgn) {
        if (fromArchive != null && !fromArchive.isBlank()) return normalise(fromArchive);
        if (pgn == null) return null;
        Matcher m = VARIANT.matcher(pgn);
        return m.find() ? normalise(m.group(1)) : CHESS;
    }

    /** Rated from the archive when it says; false for a coach game; else unknown (null). */
    public static Boolean rated(Boolean fromArchive, String pgn) {
        if (fromArchive != null) return fromArchive;
        if (pgn == null) return null;
        Matcher m = EVENT.matcher(pgn);
        if (m.find() && m.group(1).toLowerCase(Locale.ROOT).contains("vs coach")) return false;
        return null;
    }

    /** "Chess960" and "chess960" alike; "Three-check" as Chess.com's "threecheck". */
    static String normalise(String rules) {
        return rules.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }
}
