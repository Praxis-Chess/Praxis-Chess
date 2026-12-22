package com.praxis.service.settings;

import com.praxis.repository.GameRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Desktop app: a library brought over from another install (Settings →
 * Backups → Import) may hold games but no username, as the dev setup keeps it
 * in application.yml. Without one the app shows none of those games, so the
 * name most games were synced under is stored, as if typed in Settings.
 */
@Component
@ConditionalOnProperty(prefix = "praxis-chess", name = "install", havingValue = "desktop")
public class DesktopPlayerFallback {

    private static final Logger log = LoggerFactory.getLogger(DesktopPlayerFallback.class);

    private final PlayerIdentity identity;
    private final GameRepository games;

    public DesktopPlayerFallback(PlayerIdentity identity, GameRepository games) {
        this.identity = identity;
        this.games = games;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void fillIn() {
        try {
            if (identity.isSet()) return;
            List<String> names = games.findUsernamesByGameCount();
            if (names.isEmpty() || PlayerIdentity.invalidReason(names.getFirst()) != null) return;
            identity.save(names.getFirst());
            log.info("[identity] no username was stored; using '{}', whose games these are", names.getFirst());
        } catch (RuntimeException e) {
            log.warn("[identity] could not fill in the username: {}", e.getMessage());
        }
    }
}
