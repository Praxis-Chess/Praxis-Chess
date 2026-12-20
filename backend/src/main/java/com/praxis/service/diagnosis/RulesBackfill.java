package com.praxis.service.diagnosis;

import com.praxis.service.settings.PlayerIdentity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * When the app starts, the current rules are re-applied to every stored evidence
 * graph (DiagnosisService.relabel). Rules only: no engine and no model runs, so
 * it takes seconds. It runs on every start, but a row is written only when the
 * rules now say something different about it.
 */
@Component
public class RulesBackfill {

    private static final Logger log = LoggerFactory.getLogger(RulesBackfill.class);

    private final DiagnosisService diagnosis;
    private final PlayerIdentity player;

    public RulesBackfill(DiagnosisService diagnosis, PlayerIdentity player) {
        this.diagnosis = diagnosis;
        this.player = player;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void backfill() {
        try {
            if (!player.isSet()) return;
            int n = diagnosis.relabel();
            if (n > 0) log.info("Rules backfill: {} diagnosis(es) updated to the current rules", n);
        } catch (Exception e) {
            log.warn("Rules backfill failed: {}", e.getMessage());
        }
    }
}
