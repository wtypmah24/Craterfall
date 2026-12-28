package com.craterfall.service;

import com.craterfall.engine.ClientConnection;
import com.craterfall.engine.CraterfallRoomEngine;
import com.craterfall.model.GameModels.PublicRoomSummary;
import com.craterfall.model.GameModels.SessionResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

/**
 * Thin Spring Boot adapter around the shared pure-Java {@link CraterfallRoomEngine}.
 */
@Service
public class GameService {
    private final CraterfallRoomEngine engine;
    private final ConcurrentHashMap<String, ClientConnection> adaptersBySocketId = new ConcurrentHashMap<>();

    @Autowired
    public GameService(CraterfallRoomEngine engine) {
        this.engine = engine;
    }

    /** Convenience constructor retained for direct unit tests. */
    public GameService(ObjectMapper objectMapper) {
        this(new CraterfallRoomEngine(objectMapper));
    }

    @PreDestroy
    public void shutdown() {
        adaptersBySocketId.clear();
        engine.shutdown();
    }

    public String sanitizeNickname(String raw) {
        return engine.sanitizeNickname(raw);
    }

    public SessionResponse createSession(String rawNickname) {
        return engine.createSession(rawNickname);
    }

    public List<PublicRoomSummary> listPublicRooms() {
        return engine.listPublicRooms();
    }

    public void handleTextMessage(WebSocketSession ws, String payload) {
        ClientConnection conn = adaptersBySocketId.computeIfAbsent(ws.getId(), id -> new SpringClientConnection(ws));
        engine.handleTextMessage(conn, payload);
    }

    public void handleSocketClose(WebSocketSession ws) {
        ClientConnection conn = adaptersBySocketId.remove(ws.getId());
        engine.handleSocketClose(conn != null ? conn : new SpringClientConnection(ws));
    }

    private static final class SpringClientConnection implements ClientConnection {
        private final WebSocketSession ws;

        SpringClientConnection(WebSocketSession ws) {
            this.ws = ws;
        }

        @Override
        public String getId() {
            return ws.getId();
        }

        @Override
        public boolean isOpen() {
            return ws.isOpen();
        }

        @Override
        public void sendText(String json) {
            if (!ws.isOpen()) return;
            try {
                synchronized (ws) {
                    if (ws.isOpen()) {
                        ws.sendMessage(new TextMessage(json));
                    }
                }
            } catch (Exception ignored) {
            }
        }

        @Override
        public void close() {
            try {
                ws.close();
            } catch (IOException ignored) {
            }
        }
    }
}
