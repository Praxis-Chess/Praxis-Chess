package com.praxis.service.backup;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import jakarta.annotation.PreDestroy;
import java.time.Instant;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * The desktop app's backup schedule, what the Docker installs' backup service
 * does in its loop: a snapshot when the last one is a day old (none is written
 * if nothing changed), a test restore of the newest snapshot once a week, and
 * status.json kept fresh so the Backups card knows the schedule runs.
 *
 * Runs on its own thread, never on the analysis executor.
 */
@Component
@ConditionalOnProperty(prefix = "praxis-chess", name = "install", havingValue = "desktop")
public class DesktopBackupJob {

    private static final Logger log = LoggerFactory.getLogger(DesktopBackupJob.class);

    /** The first look after start: the app is busy enough in its first minutes. */
    static final long FIRST_DELAY_SECONDS = 180;
    static final long TICK_SECONDS = 60;
    static final long HEARTBEAT_SECONDS = 600;

    private final BackupService backups;
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "desktop-backups");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });
    private long lastHeartbeat;
    /** After a failed test restore: the next try a day later, not every minute. */
    private long nextVerify;

    public DesktopBackupJob(BackupService backups) {
        this.backups = backups;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        BackupEngine engine = backups.engine();
        if (engine == null) return;
        engine.writeStatus();
        lastHeartbeat = now();
        timer.scheduleWithFixedDelay(() -> tick(engine), FIRST_DELAY_SECONDS, TICK_SECONDS, TimeUnit.SECONDS);
        log.info("[backup] schedule running: a snapshot when the last is {} h old, a test restore every {} days",
                BackupEngine.INTERVAL_HOURS, BackupEngine.VERIFY_DAYS);
    }

    void tick(BackupEngine engine) {
        try {
            long now = now();
            if (now - engine.lastCheckEpoch() >= BackupEngine.INTERVAL_HOURS * 3600L) {
                engine.recordCheck(engine.snapshot("daily"));
                lastHeartbeat = now;
            }
            if (now >= nextVerify && backups.overview().count() > 0
                    && now - engine.lastVerifiedOk() >= BackupEngine.VERIFY_DAYS * 86400L) {
                if (!engine.verify(null)) nextVerify = now + 86400;
                lastHeartbeat = now;
            }
            if (now - lastHeartbeat >= HEARTBEAT_SECONDS) {
                engine.writeStatus();
                lastHeartbeat = now;
            }
        } catch (RuntimeException e) {
            // never let one failure stop the schedule
            log.warn("[backup] scheduled check failed: {}", e.getMessage(), e);
        }
    }

    @PreDestroy
    void stop() {
        timer.shutdownNow();
    }

    private static long now() {
        return Instant.now().getEpochSecond();
    }
}
