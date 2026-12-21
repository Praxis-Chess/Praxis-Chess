package com.praxis.api;

import com.praxis.config.DesktopLifecycle;
import com.praxis.dto.BackupDto.Overview;
import com.praxis.dto.BackupDto.Result;
import com.praxis.service.backup.BackupService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.Duration;
import java.util.Map;

/**
 * Settings → Backups: what the backups have done, "Back up now", and in the
 * desktop app "Restore" and "Import a backup file". Those two restart the app:
 * the restore runs before it starts again, with the database to itself.
 */
@RestController
@RequestMapping("/api/backups")
public class BackupController {

    private final BackupService backups;
    private final ObjectProvider<DesktopLifecycle> desktop;

    public BackupController(BackupService backups, ObjectProvider<DesktopLifecycle> desktop) {
        this.backups = backups;
        this.desktop = desktop;
    }

    @GetMapping
    public Overview overview() {
        return backups.overview();
    }

    /** 200 with the result, or 503 with the reason when no snapshot could be taken. */
    @PostMapping
    public ResponseEntity<Result> backUpNow() {
        Result r = backups.snapshot("manual", Duration.ofMinutes(5));
        return r.ok() ? ResponseEntity.ok(r) : ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(r);
    }

    public record RestoreRequest(String file) {}

    /** Desktop app: 202, then the app restarts to restore {@code file}; 409 with the reason when it cannot. */
    @PostMapping("/restore")
    public ResponseEntity<Map<String, Object>> restore(@RequestBody RestoreRequest body) {
        DesktopLifecycle lifecycle = desktop.getIfAvailable();
        if (lifecycle == null) return refused("Restoring from Settings is only in the desktop app.");
        try {
            backups.requestRestore(body == null ? null : body.file());
        } catch (BackupService.Refused e) {
            return refused(e.getMessage());
        }
        lifecycle.restartSoon("restore " + body.file());
        return ResponseEntity.accepted().body(Map.of("file", body.file(), "restarting", true));
    }

    /** Desktop app: adds an uploaded snapshot to the backups, then restarts to restore it. */
    @PostMapping("/import")
    public ResponseEntity<Map<String, Object>> importFile(@RequestParam("file") MultipartFile file) {
        DesktopLifecycle lifecycle = desktop.getIfAvailable();
        if (lifecycle == null) return refused("Importing a backup is only in the desktop app.");
        String name;
        try {
            name = backups.importFile(file.getInputStream(), file.getOriginalFilename());
            backups.requestRestore(name);
        } catch (BackupService.Refused e) {
            return refused(e.getMessage());
        } catch (IOException e) {
            return refused("Could not read the file: " + e.getMessage());
        }
        lifecycle.restartSoon("import " + name);
        return ResponseEntity.accepted().body(Map.of("file", name, "restarting", true));
    }

    private static ResponseEntity<Map<String, Object>> refused(String why) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", why));
    }
}
