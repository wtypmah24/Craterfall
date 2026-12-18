package com.craterfall.controller;

import com.craterfall.model.GameModels.PublicRoomSummary;
import com.craterfall.model.GameModels.SessionResponse;
import com.craterfall.service.GameService;
import java.util.List;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class ApiController {
    private final GameService gameService;

    public ApiController(GameService gameService) {
        this.gameService = gameService;
    }

    public record CreateSessionRequest(String nickname) {}

    @GetMapping("/health")
    public Map<String, String> health() {
        return Map.of("status", "ok");
    }

    @PostMapping("/session")
    public ResponseEntity<?> createSession(@RequestBody(required = false) CreateSessionRequest request) {
        String nickname = request != null ? request.nickname() : null;
        SessionResponse session = gameService.createSession(nickname);
        if (session == null) {
            return ResponseEntity.badRequest()
                    .body(Map.of("error", "Nickname must be between 2 and 20 characters."));
        }
        return ResponseEntity.ok(session);
    }

    @GetMapping("/rooms")
    public Map<String, List<PublicRoomSummary>> listRooms() {
        return Map.of("rooms", gameService.listPublicRooms());
    }
}
