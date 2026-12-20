package com.praxis.service;

import com.praxis.domain.Game;
import com.praxis.domain.GameKind;
import com.praxis.repository.GameRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Judges, from the PGN, what kind of game each stored Chess.com game is (GameKind):
 * standard or a variant, and a coach game or not. Games synced before
 * {@code rules} and {@code rated} were read would otherwise all count as rated
 * standard chess, and a coach game's placeholder 400 would stay in the rating line.
 *
 * <p>Runs on every start; after the first, its work list is empty. Nothing is
 * deleted: a game judged unrated or a variant is still in the library, still
 * analysed and still drilled, and only leaves the statistics.
 */
@Component
@Order(2)   // after GameSourceBackfill, before anything that reads games
public class GameKindBackfill implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(GameKindBackfill.class);

    private final GameRepository games;

    public GameKindBackfill(GameRepository games) {
        this.games = games;
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            List<Game> unknown = games.findKindUnknown();
            if (unknown.isEmpty()) return;
            int left = 0;
            for (Game g : unknown) {
                g.setRules(GameKind.rules(null, g.getRawPgn()));
                if (g.getRated() == null) g.setRated(GameKind.rated(null, g.getRawPgn()));
                if (!g.countsInStats()) left++;
            }
            games.saveAll(unknown);
            log.info("[games] judged {} game(s) from their PGN; {} unrated or a variant, left out of statistics",
                    unknown.size(), left);
        } catch (Exception e) {
            log.warn("[games] kind backfill skipped: {}", e.getMessage());
        }
    }
}
