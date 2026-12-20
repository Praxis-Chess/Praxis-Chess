package com.praxis.api;

import com.praxis.domain.ExplanationDispute;
import com.praxis.repository.ExplanationDisputeRepository;
import com.praxis.service.settings.PlayerIdentity;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Explanations the player marks as wrong (the drill card's "This explanation is
 * wrong"). A list to review against the diagnosis rules; nothing is changed
 * automatically when one is recorded.
 */
@RestController
@RequestMapping("/api/disputes")
public class ExplanationDisputeController {

    /** A note longer than this is cut: it is a remark, not a document. */
    static final int MAX_NOTE = 4000;

    public record DisputeRequest(UUID gameId, Integer ply, String movePlayed, String explanation, String note) {}

    public record DisputeDto(UUID id, UUID gameId, int ply, String movePlayed, String explanation,
                             String note, OffsetDateTime createdAt) {
        static DisputeDto from(ExplanationDispute d) {
            return new DisputeDto(d.getId(), d.getGameId(), d.getPly(), d.getMovePlayed(), d.getExplanation(),
                    d.getNote(), d.getCreatedAt());
        }
    }

    private final ExplanationDisputeRepository disputes;
    private final PlayerIdentity player;

    public ExplanationDisputeController(ExplanationDisputeRepository disputes, PlayerIdentity player) {
        this.disputes = disputes;
        this.player = player;
    }

    @PostMapping
    public ResponseEntity<?> record(@RequestBody DisputeRequest req) {
        if (req == null || req.gameId() == null || req.ply() == null || req.ply() < 0) {
            return ResponseEntity.badRequest().body(Map.of("error", "A dispute needs the game and the move's ply."));
        }
        String note = req.note() == null || req.note().isBlank() ? null : req.note().trim();
        if (note != null && note.length() > MAX_NOTE) note = note.substring(0, MAX_NOTE);
        ExplanationDispute saved = disputes.save(ExplanationDispute.builder()
                .username(player.username())
                .gameId(req.gameId())
                .ply(req.ply())
                .movePlayed(req.movePlayed())
                .explanation(req.explanation())
                .note(note)
                .build());
        return ResponseEntity.status(201).body(DisputeDto.from(saved));
    }

    @GetMapping
    public List<DisputeDto> list() {
        return disputes.findByUsernameOrderByCreatedAtDesc(player.username()).stream().map(DisputeDto::from).toList();
    }
}
