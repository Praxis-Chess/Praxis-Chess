package com.praxis.api;

import com.praxis.service.setup.DesktopAiSetup;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.Map;

/**
 * The desktop app's AI card: what is on this PC, what "Set up AI" would download
 * and how far it has got, the player's choice (Later, Not on this PC), and
 * "Remove AI files". Nothing downloads unless /start is called.
 */
@RestController
@RequestMapping("/api/setup/ai")
@ConditionalOnProperty(prefix = "praxis-chess", name = "install", havingValue = "desktop")
public class DesktopAiController {

    private final DesktopAiSetup ai;

    public DesktopAiController(DesktopAiSetup ai) {
        this.ai = ai;
    }

    @GetMapping
    public DesktopAiSetup.Plan plan() {
        return ai.plan();
    }

    /** 202 when it starts, 409 when it already runs. */
    @PostMapping("/start")
    public ResponseEntity<DesktopAiSetup.Plan> start() {
        boolean started = ai.start();
        return ResponseEntity.status(started ? HttpStatus.ACCEPTED : HttpStatus.CONFLICT).body(ai.plan());
    }

    public record ChoiceRequest(String choice) {}

    /** "later" or "never" (Not on this PC); "ask" undoes either. */
    @PostMapping("/choice")
    public ResponseEntity<DesktopAiSetup.Plan> choose(@RequestBody ChoiceRequest body) {
        DesktopAiSetup.Choice c = switch (body == null || body.choice() == null ? "" : body.choice()) {
            case "later" -> DesktopAiSetup.Choice.LATER;
            case "never" -> DesktopAiSetup.Choice.NEVER;
            case "ask" -> DesktopAiSetup.Choice.ASK;
            default -> null;
        };
        if (c == null) return ResponseEntity.badRequest().build();
        ai.choose(c);
        return ResponseEntity.ok(ai.plan());
    }

    @PostMapping("/remove")
    public ResponseEntity<Map<String, Object>> remove() {
        try {
            ai.removePrivate();
            return ResponseEntity.ok(Map.of("removed", true));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", e.getMessage()));
        } catch (IOException e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Map.of("error", "Some files could not be removed: " + e.getMessage()));
        }
    }
}
