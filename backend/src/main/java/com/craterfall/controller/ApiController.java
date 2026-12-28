package com.craterfall.controller;

import com.craterfall.model.GameModels.PublicRoomSummary;
import com.craterfall.model.GameModels.SessionResponse;
import com.craterfall.service.GameService;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping({"/api", "/craterfall/api"})
public class ApiController {
    private final GameService gameService;

    public ApiController(GameService gameService) {
        this.gameService = gameService;
    }

    public static final class CreateSessionRequest {
        private String nickname;

        public CreateSessionRequest() {}

        public CreateSessionRequest(String nickname) {
            this.nickname = nickname;
        }

        public String getNickname() { return nickname; }
        public void setNickname(String nickname) { this.nickname = nickname; }
        public String nickname() { return nickname; }
    }

    @GetMapping("/health")
    public Map<String, String> health() {
        return Collections.singletonMap("status", "ok");
    }

    @PostMapping("/session")
    public ResponseEntity<?> createSession(@RequestBody(required = false) CreateSessionRequest request) {
        String nickname = request != null ? request.getNickname() : null;
        SessionResponse session = gameService.createSession(nickname);
        if (session == null) {
            return ResponseEntity.badRequest()
                    .body(Collections.singletonMap("error", "Nickname must be between 2 and 20 characters."));
        }
        return ResponseEntity.ok(session);
    }

    @GetMapping("/rooms")
    public Map<String, List<PublicRoomSummary>> listRooms() {
        return Collections.singletonMap("rooms", gameService.listPublicRooms());
    }
}
