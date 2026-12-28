package com.craterfall.config;

import com.craterfall.ws.GameWebSocketHandler;
import java.util.Arrays;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

@Configuration
@EnableWebSocket
public class WebSocketConfig implements WebSocketConfigurer {
    private final GameWebSocketHandler gameWebSocketHandler;
    private final String[] allowedOrigins;

    public WebSocketConfig(
            GameWebSocketHandler gameWebSocketHandler,
            @Value("${CRATERFALL_ALLOWED_ORIGINS:*}") String allowedOriginsRaw
    ) {
        this.gameWebSocketHandler = gameWebSocketHandler;
        this.allowedOrigins = Arrays.stream(allowedOriginsRaw.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toArray(String[]::new);
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        String[] origins = allowedOrigins.length > 0 ? allowedOrigins : new String[]{"*"};
        registry.addHandler(gameWebSocketHandler, "/ws", "/craterfall/ws")
                .setAllowedOriginPatterns(origins);
    }
}
