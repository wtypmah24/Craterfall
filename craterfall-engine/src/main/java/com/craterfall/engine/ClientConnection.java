package com.craterfall.engine;

/**
 * Framework-free bidirectional text socket abstraction used by {@link CraterfallRoomEngine}.
 * Implemented by Spring WebSocketSession on the server and by LocalSessionHandler on Android.
 */
public interface ClientConnection {
    String getId();
    boolean isOpen();
    void sendText(String json);
    void close();
}
