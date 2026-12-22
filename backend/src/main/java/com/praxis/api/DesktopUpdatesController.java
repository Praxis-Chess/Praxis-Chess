package com.praxis.api;

import com.praxis.service.setup.DesktopUpdates;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Settings → Updates in the desktop app: is a newer version out, and "Check for new versions" on or off. */
@RestController
@RequestMapping("/api/setup/update")
@ConditionalOnProperty(prefix = "praxis-chess", name = "install", havingValue = "desktop")
public class DesktopUpdatesController {

    private final DesktopUpdates updates;

    public DesktopUpdatesController(DesktopUpdates updates) {
        this.updates = updates;
    }

    @GetMapping
    public DesktopUpdates.Status status() {
        return updates.status();
    }

    @PostMapping("/check")
    public DesktopUpdates.Status checkNow() {
        return updates.checkNow();
    }

    public record AutoRequest(Boolean check) {}

    @PostMapping("/auto")
    public ResponseEntity<DesktopUpdates.Status> auto(@RequestBody AutoRequest body) {
        if (body == null || body.check() == null) return ResponseEntity.badRequest().build();
        return ResponseEntity.ok(updates.setEnabled(body.check()));
    }
}
