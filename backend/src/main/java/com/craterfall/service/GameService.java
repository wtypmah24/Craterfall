package com.craterfall.service;

import com.craterfall.engine.BotAiSolver;
import com.craterfall.engine.DestructibleTerrain;
import com.craterfall.engine.PhysicsEngine;
import com.craterfall.model.GameEnums.*;
import com.craterfall.model.GameModels.*;
import com.craterfall.model.WeaponSpec;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

@Service
public class GameService {
    private static final Logger log = LoggerFactory.getLogger(GameService.class);

    private static final long RECONNECT_GRACE_MS = 90_000L;
    private static final long CLEANUP_INTERVAL_MS = 15_000L;
    private static final long PHYSICS_TICK_MS = 33L;

    private static final String[] PLAYER_PALETTE = {
        "#EF4444", "#38BDF8", "#F59E0B", "#10B981", "#A78BFA", "#FB7185"
    };
    private static final String[] RED_PALETTE = {"#EF4444", "#F97316", "#FB7185"};
    private static final String[] BLUE_PALETTE = {"#38BDF8", "#60A5FA", "#34D399"};
    private static final String CODE_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";

    private final ObjectMapper objectMapper;
    private final SecureRandom secureRandom = new SecureRandom();

    // In-memory thread-safe stores (no external database)
    private final ConcurrentHashMap<String, PlayerSession> sessionsByToken = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, PlayerSession> sessionsById = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, WebSocketSession> socketsByPlayerId = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, String> playerIdBySocketId = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, InternalRoom> roomsById = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, String> roomIdByCode = new ConcurrentHashMap<>();

    private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(2);
    private volatile long lastPhysicsTimeMs = System.currentTimeMillis();

    private static final class InternalMatch {
        int round;
        int turnIndex;
        String activePlayerId;
        MatchPhase phase;
        double turnTimeRemaining;
        double wind;
        DestructibleTerrain terrain;
        List<UnitState> units;
        List<ProjectileState> projectiles;
        Map<String, MatchPlayerStats> statsMap;
        TeamId winnerTeam;
        String winnerPlayerId;
        String winnerLabel;
        ScheduledFuture<?> aiActionFuture;
        int settleTicksRemaining;
        int projectileCounter;
    }

    private static final class InternalRoom {
        final ReentrantLock lock = new ReentrantLock();
        final String roomId;
        final String code;
        RoomConfig config;
        RoomStatus status;
        String hostId;
        final List<RoomPlayer> players = new ArrayList<>();
        InternalMatch match;
        int tickCounter;

        InternalRoom(String roomId, String code, RoomConfig config, String hostId) {
            this.roomId = roomId;
            this.code = code;
            this.config = config;
            this.status = RoomStatus.LOBBY;
            this.hostId = hostId;
        }
    }

    public GameService(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
        this.scheduler.scheduleAtFixedRate(this::cleanupExpiredSafe, CLEANUP_INTERVAL_MS, CLEANUP_INTERVAL_MS, TimeUnit.MILLISECONDS);
        this.scheduler.scheduleAtFixedRate(this::tickAllMatchesSafe, PHYSICS_TICK_MS, PHYSICS_TICK_MS, TimeUnit.MILLISECONDS);
    }

    @PreDestroy
    public void shutdown() {
        scheduler.shutdownNow();
    }

    public String sanitizeNickname(String raw) {
        if (raw == null) return null;
        String cleaned = raw.replaceAll("[\\u0000-\\u001F\\u007F]", "").replaceAll("\\s+", " ").trim();
        if (cleaned.length() < 2 || cleaned.length() > 20) return null;
        return cleaned;
    }

    public SessionResponse createSession(String rawNickname) {
        String nickname = sanitizeNickname(rawNickname);
        if (nickname == null) return null;

        String playerId = UUID.randomUUID().toString();
        byte[] bytes = new byte[24];
        secureRandom.nextBytes(bytes);
        String token = HexFormat.of().formatHex(bytes);

        PlayerSession session = new PlayerSession(playerId, nickname, token);
        sessionsByToken.put(token, session);
        sessionsById.put(playerId, session);
        return new SessionResponse(playerId, nickname, token);
    }

    public List<PublicRoomSummary> listPublicRooms() {
        List<PublicRoomSummary> list = new ArrayList<>();
        for (InternalRoom room : roomsById.values()) {
            room.lock.lock();
            try {
                if (room.config.visibility != RoomVisibility.PUBLIC) continue;
                if (room.config.mode == GameMode.SOLO_VS_AI) continue;
                int humanCount = (int) room.players.stream().filter(p -> !p.isBot).count();
                if (humanCount == 0) continue;
                String hostName = room.players.stream()
                        .filter(p -> p.playerId.equals(room.hostId))
                        .map(p -> p.nickname)
                        .findFirst()
                        .orElse("Host");
                list.add(new PublicRoomSummary(
                        room.roomId,
                        room.code,
                        room.config.name,
                        room.config.mode,
                        room.config.mapPreset,
                        room.status,
                        room.players.size(),
                        humanCount,
                        room.config.maxPlayers,
                        hostName
                ));
            } finally {
                room.lock.unlock();
            }
        }
        return list;
    }

    public void handleSocketClose(WebSocketSession ws) {
        String playerId = playerIdBySocketId.remove(ws.getId());
        if (playerId == null) return;

        socketsByPlayerId.remove(playerId, ws);
        PlayerSession session = sessionsById.get(playerId);
        if (session == null) return;

        session.connected = false;
        session.lastSeenAt = System.currentTimeMillis();

        String roomId = session.roomId;
        if (roomId != null) {
            InternalRoom room = roomsById.get(roomId);
            if (room != null) {
                room.lock.lock();
                try {
                    room.players.stream()
                            .filter(p -> p.playerId.equals(playerId))
                            .findFirst()
                            .ifPresent(rp -> {
                                rp.connected = false;
                                broadcastRoomUpdateLocked(room, null);
                            });
                } finally {
                    room.lock.unlock();
                }
            }
        }
    }

    public void handleTextMessage(WebSocketSession ws, String payload) {
        JsonNode root;
        try {
            root = objectMapper.readTree(payload);
        } catch (Exception e) {
            sendError(ws, "Invalid message format.");
            return;
        }

        if (root == null || !root.hasNonNull("type")) {
            sendError(ws, "Malformed message.");
            return;
        }

        String type = root.get("type").asText();
        if ("auth".equals(type)) {
            handleAuth(ws, root.path("sessionToken").asText(null));
            return;
        }

        String playerId = playerIdBySocketId.get(ws.getId());
        if (playerId == null) {
            sendError(ws, "Session not authenticated. Please enter a nickname first.");
            return;
        }

        PlayerSession session = sessionsById.get(playerId);
        if (session == null) {
            sendError(ws, "Session expired. Please re-enter your nickname.");
            return;
        }
        session.lastSeenAt = System.currentTimeMillis();

        switch (type) {
            case "list_rooms" -> sendPayload(ws, Map.of("type", "public_rooms", "rooms", listPublicRooms()));
            case "create_room" -> handleCreateRoom(session, ws, root.path("config"));
            case "create_solo" -> handleCreateSolo(
                    session,
                    parseMapPreset(root.path("mapPreset").asText(null)),
                    parseDifficulty(root.path("aiDifficulty").asText(null)),
                    root.path("enemyCount").asInt(1)
            );
            case "join_room" -> handleJoinRoom(session, ws, root.path("codeOrId").asText(null));
            case "leave_room" -> handleLeaveRoom(session, ws);
            case "toggle_ready" -> handleToggleReady(session, ws);
            case "switch_team" -> handleSwitchTeam(session, ws, parseTeam(root.path("team").asText(null)));
            case "update_config" -> handleUpdateConfig(session, ws, root.path("config"));
            case "add_bot" -> handleAddBot(session, ws, root.hasNonNull("difficulty") ? parseDifficulty(root.get("difficulty").asText()) : null);
            case "remove_bot" -> handleRemoveBot(session, ws, root.path("botId").asText(""));
            case "start_match" -> handleStartMatch(session, ws);
            case "return_to_lobby" -> handleReturnToLobby(session, ws);
            case "rematch" -> handleRematch(session, ws);
            case "game_move" -> handleGameMove(session, root.path("direction").asInt(0));
            case "game_aim" -> handleGameAim(session, root.path("angle").asInt(45), root.path("power").asInt(55));
            case "game_weapon" -> handleGameWeapon(session, parseWeapon(root.path("weapon").asText(null)));
            case "game_fire" -> handleGameFire(
                    session,
                    root.path("angle").asInt(45),
                    root.path("power").asInt(55),
                    parseWeapon(root.path("weapon").asText(null))
            );
            default -> sendError(ws, "Unknown action.");
        }
    }

    private void handleAuth(WebSocketSession ws, String token) {
        if (token == null || token.isBlank()) {
            sendError(ws, "Missing session token.");
            return;
        }
        PlayerSession session = sessionsByToken.get(token);
        if (session == null) {
            sendError(ws, "Session expired or invalid. Enter a nickname to continue.");
            return;
        }

        WebSocketSession oldWs = socketsByPlayerId.put(session.playerId, ws);
        if (oldWs != null && !oldWs.getId().equals(ws.getId())) {
            playerIdBySocketId.remove(oldWs.getId());
            try {
                oldWs.close();
            } catch (IOException ignored) {
            }
        }
        playerIdBySocketId.put(ws.getId(), session.playerId);
        session.connected = true;
        session.lastSeenAt = System.currentTimeMillis();

        RoomSnapshot roomSnap = null;
        String roomId = session.roomId;
        if (roomId != null) {
            InternalRoom room = roomsById.get(roomId);
            if (room != null) {
                room.lock.lock();
                try {
                    RoomPlayer rp = room.players.stream()
                            .filter(p -> p.playerId.equals(session.playerId))
                            .findFirst()
                            .orElse(null);
                    if (rp != null) {
                        rp.connected = true;
                        roomSnap = buildRoomSnapshotLocked(room, true);
                        broadcastRoomUpdateLocked(room, session.playerId);
                    } else {
                        session.roomId = null;
                    }
                } finally {
                    room.lock.unlock();
                }
            } else {
                session.roomId = null;
            }
        }

        Map<String, Object> readyMsg = new LinkedHashMap<>();
        readyMsg.put("type", "session_ready");
        readyMsg.put("playerId", session.playerId);
        readyMsg.put("nickname", session.nickname);
        readyMsg.put("room", roomSnap);
        sendPayload(ws, readyMsg);
        sendPayload(ws, Map.of("type", "public_rooms", "rooms", listPublicRooms()));
    }

    private String generateRoomCode() {
        for (int attempt = 0; attempt < 25; attempt++) {
            StringBuilder sb = new StringBuilder(6);
            for (int i = 0; i < 6; i++) {
                sb.append(CODE_CHARS.charAt(secureRandom.nextInt(CODE_CHARS.length())));
            }
            String code = sb.toString();
            if (!roomIdByCode.containsKey(code)) {
                return code;
            }
        }
        return UUID.randomUUID().toString().substring(0, 6).toUpperCase(Locale.ROOT);
    }

    private RoomConfig sanitizeRoomConfig(JsonNode node, RoomConfig base, String fallbackName) {
        RoomConfig cfg = new RoomConfig();
        GameMode mode = node != null && node.hasNonNull("mode")
                ? parseGameMode(node.get("mode").asText())
                : (base != null ? base.mode : GameMode.DUEL_1V1);
        if (mode == GameMode.SOLO_VS_AI) mode = GameMode.DUEL_1V1;

        MapPreset mapPreset = node != null && node.hasNonNull("mapPreset")
                ? parseMapPreset(node.get("mapPreset").asText())
                : (base != null ? base.mapPreset : MapPreset.ALPINE_RIDGE);

        RoomVisibility visibility = (node != null && node.hasNonNull("visibility")
                ? "PRIVATE".equalsIgnoreCase(node.get("visibility").asText())
                : (base != null && base.visibility == RoomVisibility.PRIVATE))
                ? RoomVisibility.PRIVATE : RoomVisibility.PUBLIC;

        AIDifficulty diff = node != null && node.hasNonNull("aiDifficulty")
                ? parseDifficulty(node.get("aiDifficulty").asText())
                : (base != null ? base.aiDifficulty : AIDifficulty.MEDIUM);

        int defaultMax = mode == GameMode.DUEL_1V1 ? 2 : 4;
        int rawMax = node != null && node.hasNonNull("maxPlayers")
                ? node.get("maxPlayers").asInt(defaultMax)
                : (base != null ? base.maxPlayers : defaultMax);
        int maxPlayers = mode == GameMode.DUEL_1V1 ? 2 : Math.max(2, Math.min(6, rawMax));

        int rawTurn = node != null && node.hasNonNull("turnSeconds")
                ? node.get("turnSeconds").asInt(30)
                : (base != null ? base.turnSeconds : 30);
        int turnSeconds = Math.max(15, Math.min(60, rawTurn));

        String rawName = node != null && node.hasNonNull("name")
                ? node.get("name").asText("")
                : (base != null ? base.name : "");
        String cleanedName = rawName.replaceAll("[\\u0000-\\u001F\\u007F]", "").trim();
        String name = (cleanedName.length() >= 2 ? cleanedName : fallbackName);
        if (name.length() > 32) name = name.substring(0, 32);

        cfg.name = name;
        cfg.visibility = visibility;
        cfg.mode = mode;
        cfg.mapPreset = mapPreset;
        cfg.maxPlayers = maxPlayers;
        cfg.turnSeconds = turnSeconds;
        cfg.aiDifficulty = diff;
        return cfg;
    }

    private TeamId assignTeamLocked(InternalRoom room) {
        if (room.config.mode == GameMode.FFA) return TeamId.NONE;
        long redCount = room.players.stream().filter(p -> p.team == TeamId.RED).count();
        long blueCount = room.players.stream().filter(p -> p.team == TeamId.BLUE).count();
        return redCount <= blueCount ? TeamId.RED : TeamId.BLUE;
    }

    private String pickPlayerColorLocked(InternalRoom room, TeamId team) {
        Set<String> used = new HashSet<>();
        for (RoomPlayer p : room.players) used.add(p.color);
        String[] palette = team == TeamId.RED ? RED_PALETTE : team == TeamId.BLUE ? BLUE_PALETTE : PLAYER_PALETTE;
        for (String c : palette) {
            if (!used.contains(c)) return c;
        }
        for (String c : PLAYER_PALETTE) {
            if (!used.contains(c)) return c;
        }
        return palette[room.players.size() % palette.length];
    }

    private void handleCreateRoom(PlayerSession session, WebSocketSession ws, JsonNode configNode) {
        if (session.roomId != null) {
            removePlayerFromRoom(session.playerId, session.roomId);
        }

        RoomConfig config = sanitizeRoomConfig(configNode, null, session.nickname + "'s Room");
        String roomId = UUID.randomUUID().toString();
        String code = generateRoomCode();
        TeamId team = config.mode == GameMode.FFA ? TeamId.NONE : TeamId.RED;

        InternalRoom room = new InternalRoom(roomId, code, config, session.playerId);
        RoomPlayer host = new RoomPlayer();
        host.playerId = session.playerId;
        host.nickname = session.nickname;
        host.isBot = false;
        host.team = team;
        host.ready = true;
        host.connected = true;
        host.isHost = true;
        host.color = team == TeamId.RED ? RED_PALETTE[0] : PLAYER_PALETTE[0];
        room.players.add(host);

        roomsById.put(roomId, room);
        roomIdByCode.put(code, roomId);
        session.roomId = roomId;

        sendPayload(ws, Map.of("type", "room_joined", "room", buildRoomSnapshotLocked(room, true)));
        broadcastPublicRooms();
    }

    private void handleCreateSolo(PlayerSession session, MapPreset mapPreset, AIDifficulty difficulty, int enemyCount) {
        if (session.roomId != null) {
            removePlayerFromRoom(session.playerId, session.roomId);
        }

        int count = Math.max(1, Math.min(3, enemyCount));
        RoomConfig config = new RoomConfig();
        config.name = "Solo Skirmish";
        config.visibility = RoomVisibility.PRIVATE;
        config.mode = GameMode.SOLO_VS_AI;
        config.mapPreset = mapPreset;
        config.maxPlayers = count + 1;
        config.turnSeconds = 35;
        config.aiDifficulty = difficulty;

        String roomId = UUID.randomUUID().toString();
        String code = generateRoomCode();
        InternalRoom room = new InternalRoom(roomId, code, config, session.playerId);

        RoomPlayer human = new RoomPlayer();
        human.playerId = session.playerId;
        human.nickname = session.nickname;
        human.isBot = false;
        human.team = TeamId.RED;
        human.ready = true;
        human.connected = true;
        human.isHost = true;
        human.color = RED_PALETTE[0];
        room.players.add(human);

        String[] botCallsigns = {"Vanguard AI", "Bastion AI", "Kestrel AI"};
        for (int i = 0; i < count; i++) {
            RoomPlayer bot = new RoomPlayer();
            bot.playerId = "bot-" + UUID.randomUUID().toString().substring(0, 8);
            bot.nickname = botCallsigns[i % botCallsigns.length];
            bot.isBot = true;
            bot.botDifficulty = difficulty;
            bot.team = TeamId.BLUE;
            bot.ready = true;
            bot.connected = true;
            bot.isHost = false;
            bot.color = BLUE_PALETTE[i % BLUE_PALETTE.length];
            room.players.add(bot);
        }

        roomsById.put(roomId, room);
        roomIdByCode.put(code, roomId);
        session.roomId = roomId;

        room.lock.lock();
        try {
            startMatchInRoomLocked(room);
        } finally {
            room.lock.unlock();
        }
    }

    private void handleJoinRoom(PlayerSession session, WebSocketSession ws, String rawCodeOrId) {
        if (rawCodeOrId == null || rawCodeOrId.isBlank()) {
            sendError(ws, "Enter a valid room code.");
            return;
        }
        String key = rawCodeOrId.trim().toUpperCase(Locale.ROOT);
        String targetRoomId = roomIdByCode.getOrDefault(key, rawCodeOrId.trim());
        InternalRoom room = roomsById.get(targetRoomId);
        if (room == null) {
            sendError(ws, "No active room found for \"" + rawCodeOrId.trim() + "\".");
            return;
        }

        if (session.roomId != null && !session.roomId.equals(room.roomId)) {
            removePlayerFromRoom(session.playerId, session.roomId);
        }

        room.lock.lock();
        try {
            RoomPlayer existing = room.players.stream()
                    .filter(p -> p.playerId.equals(session.playerId))
                    .findFirst()
                    .orElse(null);
            if (existing != null) {
                existing.connected = true;
                session.roomId = room.roomId;
                sendPayload(ws, Map.of("type", "room_joined", "room", buildRoomSnapshotLocked(room, true)));
                broadcastRoomUpdateLocked(room, session.playerId);
                return;
            }

            if (room.status != RoomStatus.LOBBY) {
                sendError(ws, "That match is already in progress.");
                return;
            }
            if (room.players.size() >= room.config.maxPlayers) {
                sendError(ws, "Room is full.");
                return;
            }

            TeamId team = assignTeamLocked(room);
            RoomPlayer joined = new RoomPlayer();
            joined.playerId = session.playerId;
            joined.nickname = session.nickname;
            joined.isBot = false;
            joined.team = team;
            joined.ready = false;
            joined.connected = true;
            joined.isHost = false;
            joined.color = pickPlayerColorLocked(room, team);
            room.players.add(joined);
            session.roomId = room.roomId;

            sendPayload(ws, Map.of("type", "room_joined", "room", buildRoomSnapshotLocked(room, true)));
            broadcastRoomUpdateLocked(room, session.playerId);
        } finally {
            room.lock.unlock();
        }
        broadcastPublicRooms();
    }

    private void handleLeaveRoom(PlayerSession session, WebSocketSession ws) {
        if (session.roomId == null) {
            sendPayload(ws, Map.of("type", "room_left"));
            return;
        }
        removePlayerFromRoom(session.playerId, session.roomId);
        sendPayload(ws, Map.of("type", "room_left"));
        sendPayload(ws, Map.of("type", "public_rooms", "rooms", listPublicRooms()));
    }

    private void removePlayerFromRoom(String playerId, String roomId) {
        PlayerSession session = sessionsById.get(playerId);
        if (session != null && roomId.equals(session.roomId)) {
            session.roomId = null;
        }

        InternalRoom room = roomsById.get(roomId);
        if (room == null) return;

        boolean deleteRoom = false;
        room.lock.lock();
        try {
            room.players.removeIf(p -> p.playerId.equals(playerId));

            if (room.match != null && room.status == RoomStatus.PLAYING) {
                room.match.units.stream()
                        .filter(u -> u.playerId.equals(playerId) && u.alive)
                        .findFirst()
                        .ifPresent(u -> {
                            u.alive = false;
                            u.hp = 0;
                            MatchPlayerStats st = room.match.statsMap.get(playerId);
                            if (st != null) {
                                st.alive = false;
                                st.hpRemaining = 0;
                            }
                        });
                if (playerId.equals(room.match.activePlayerId)) {
                    advanceTurnLocked(room);
                }
                checkMatchVictoryLocked(room);
            }

            List<RoomPlayer> remainingHumans = room.players.stream().filter(p -> !p.isBot).toList();
            if (remainingHumans.isEmpty()) {
                if (room.match != null && room.match.aiActionFuture != null) {
                    room.match.aiActionFuture.cancel(false);
                }
                deleteRoom = true;
            } else {
                if (playerId.equals(room.hostId)) {
                    RoomPlayer nextHost = remainingHumans.get(0);
                    room.hostId = nextHost.playerId;
                    for (RoomPlayer p : room.players) {
                        p.isHost = p.playerId.equals(room.hostId);
                    }
                    nextHost.ready = true;
                }
                broadcastRoomUpdateLocked(room, null);
            }
        } finally {
            room.lock.unlock();
        }

        if (deleteRoom) {
            roomsById.remove(room.roomId);
            roomIdByCode.remove(room.code);
        }
        broadcastPublicRooms();
    }

    private InternalRoom getPlayerRoom(PlayerSession session, WebSocketSession ws) {
        String roomId = session.roomId;
        if (roomId == null) {
            sendError(ws, "You are not currently in a room.");
            return null;
        }
        InternalRoom room = roomsById.get(roomId);
        if (room == null) {
            session.roomId = null;
            sendPayload(ws, Map.of("type", "room_left", "reason", "Room no longer exists."));
            return null;
        }
        return room;
    }

    private void handleToggleReady(PlayerSession session, WebSocketSession ws) {
        InternalRoom room = getPlayerRoom(session, ws);
        if (room == null) return;
        room.lock.lock();
        try {
            if (room.status != RoomStatus.LOBBY) return;
            room.players.stream()
                    .filter(p -> p.playerId.equals(session.playerId))
                    .findFirst()
                    .ifPresent(p -> {
                        p.ready = !p.ready;
                        broadcastRoomUpdateLocked(room, null);
                    });
        } finally {
            room.lock.unlock();
        }
    }

    private void handleSwitchTeam(PlayerSession session, WebSocketSession ws, TeamId team) {
        if (team != TeamId.RED && team != TeamId.BLUE) return;
        InternalRoom room = getPlayerRoom(session, ws);
        if (room == null) return;
        room.lock.lock();
        try {
            if (room.status != RoomStatus.LOBBY || room.config.mode == GameMode.FFA) return;
            room.players.stream()
                    .filter(p -> p.playerId.equals(session.playerId))
                    .findFirst()
                    .ifPresent(p -> {
                        p.team = team;
                        p.color = pickPlayerColorLocked(room, team);
                        broadcastRoomUpdateLocked(room, null);
                    });
        } finally {
            room.lock.unlock();
        }
    }

    private void handleUpdateConfig(PlayerSession session, WebSocketSession ws, JsonNode configNode) {
        InternalRoom room = getPlayerRoom(session, ws);
        if (room == null) return;
        room.lock.lock();
        try {
            if (room.status != RoomStatus.LOBBY) return;
            if (!session.playerId.equals(room.hostId)) {
                sendError(ws, "Only the room host can change match settings.");
                return;
            }
            RoomConfig updated = sanitizeRoomConfig(configNode, room.config, room.config.name);
            if (updated.maxPlayers < room.players.size()) {
                updated.maxPlayers = room.players.size();
            }
            boolean modeChanged = updated.mode != room.config.mode;
            room.config = updated;
            if (modeChanged) {
                for (int i = 0; i < room.players.size(); i++) {
                    RoomPlayer p = room.players.get(i);
                    if (updated.mode == GameMode.FFA) {
                        p.team = TeamId.NONE;
                        p.color = PLAYER_PALETTE[i % PLAYER_PALETTE.length];
                    } else {
                        p.team = (i % 2 == 0) ? TeamId.RED : TeamId.BLUE;
                        p.color = pickPlayerColorLocked(room, p.team);
                    }
                }
            }
            broadcastRoomUpdateLocked(room, null);
        } finally {
            room.lock.unlock();
        }
        broadcastPublicRooms();
    }

    private void handleAddBot(PlayerSession session, WebSocketSession ws, AIDifficulty difficulty) {
        InternalRoom room = getPlayerRoom(session, ws);
        if (room == null) return;
        room.lock.lock();
        try {
            if (room.status != RoomStatus.LOBBY) return;
            if (!session.playerId.equals(room.hostId)) {
                sendError(ws, "Only the host can add AI bots.");
                return;
            }
            if (room.players.size() >= room.config.maxPlayers) {
                sendError(ws, "Room is already at max capacity.");
                return;
            }
            AIDifficulty diff = difficulty != null ? difficulty : room.config.aiDifficulty;
            TeamId team = assignTeamLocked(room);
            long botNum = room.players.stream().filter(p -> p.isBot).count() + 1;

            RoomPlayer bot = new RoomPlayer();
            bot.playerId = "bot-" + UUID.randomUUID().toString().substring(0, 8);
            String label = diff.name().charAt(0) + diff.name().substring(1).toLowerCase(Locale.ROOT);
            bot.nickname = "Bot " + botNum + " (" + label + ")";
            bot.isBot = true;
            bot.botDifficulty = diff;
            bot.team = team;
            bot.ready = true;
            bot.connected = true;
            bot.isHost = false;
            bot.color = pickPlayerColorLocked(room, team);
            room.players.add(bot);

            broadcastRoomUpdateLocked(room, null);
        } finally {
            room.lock.unlock();
        }
        broadcastPublicRooms();
    }

    private void handleRemoveBot(PlayerSession session, WebSocketSession ws, String botId) {
        InternalRoom room = getPlayerRoom(session, ws);
        if (room == null) return;
        room.lock.lock();
        try {
            if (room.status != RoomStatus.LOBBY || !session.playerId.equals(room.hostId)) return;
            room.players.removeIf(p -> p.isBot && p.playerId.equals(botId));
            broadcastRoomUpdateLocked(room, null);
        } finally {
            room.lock.unlock();
        }
        broadcastPublicRooms();
    }

    private void handleStartMatch(PlayerSession session, WebSocketSession ws) {
        InternalRoom room = getPlayerRoom(session, ws);
        if (room == null) return;
        room.lock.lock();
        try {
            if (room.status != RoomStatus.LOBBY) return;
            if (!session.playerId.equals(room.hostId)) {
                sendError(ws, "Only the room host can start the match.");
                return;
            }
            if (room.players.size() < 2) {
                sendError(ws, "Add another player or an AI bot before starting.");
                return;
            }
            if (room.config.mode != GameMode.FFA) {
                boolean hasRed = room.players.stream().anyMatch(p -> p.team == TeamId.RED);
                boolean hasBlue = room.players.stream().anyMatch(p -> p.team == TeamId.BLUE);
                if (!hasRed || !hasBlue) {
                    sendError(ws, "Each team needs at least one player.");
                    return;
                }
            }
            startMatchInRoomLocked(room);
        } finally {
            room.lock.unlock();
        }
    }

    private void handleReturnToLobby(PlayerSession session, WebSocketSession ws) {
        InternalRoom room = getPlayerRoom(session, ws);
        if (room == null) return;
        room.lock.lock();
        try {
            if (!session.playerId.equals(room.hostId)) {
                sendError(ws, "Only the host can return the room to lobby.");
                return;
            }
            if (room.match != null && room.match.aiActionFuture != null) {
                room.match.aiActionFuture.cancel(false);
            }
            room.status = RoomStatus.LOBBY;
            room.match = null;
            for (RoomPlayer p : room.players) {
                p.ready = p.isHost || p.isBot;
            }
            broadcastRoomUpdateLocked(room, null);
        } finally {
            room.lock.unlock();
        }
        broadcastPublicRooms();
    }

    private void handleRematch(PlayerSession session, WebSocketSession ws) {
        InternalRoom room = getPlayerRoom(session, ws);
        if (room == null) return;
        room.lock.lock();
        try {
            if (!session.playerId.equals(room.hostId) && room.config.mode != GameMode.SOLO_VS_AI) {
                sendError(ws, "Only the host can trigger a rematch.");
                return;
            }
            startMatchInRoomLocked(room);
        } finally {
            room.lock.unlock();
        }
    }

    private void startMatchInRoomLocked(InternalRoom room) {
        if (room.match != null && room.match.aiActionFuture != null) {
            room.match.aiActionFuture.cancel(false);
        }

        DestructibleTerrain terrain = DestructibleTerrain.generate(room.config.mapPreset, System.currentTimeMillis());
        List<UnitState> units = new ArrayList<>();
        Map<String, MatchPlayerStats> statsMap = new LinkedHashMap<>();

        if (room.config.mode != GameMode.FFA) {
            List<RoomPlayer> reds = room.players.stream().filter(p -> p.team == TeamId.RED).toList();
            List<RoomPlayer> blues = room.players.stream().filter(p -> p.team == TeamId.BLUE).toList();
            int maxLen = Math.max(reds.size(), blues.size());
            List<RoomPlayer> interleaved = new ArrayList<>();
            for (int i = 0; i < maxLen; i++) {
                if (i < reds.size()) interleaved.add(reds.get(i));
                if (i < blues.size()) interleaved.add(blues.get(i));
            }

            int rIdx = 0;
            int bIdx = 0;
            for (RoomPlayer p : interleaved) {
                double spawnX;
                if (p.team == TeamId.RED) {
                    spawnX = reds.size() == 1 ? 140.0 : 70.0 + ((170.0 * rIdx) / Math.max(1, reds.size() - 1));
                    rIdx++;
                } else {
                    spawnX = blues.size() == 1 ? 500.0 : 400.0 + ((170.0 * bIdx) / Math.max(1, blues.size() - 1));
                    bIdx++;
                }
                int surfaceY = terrain.findSurfaceY(spawnX);
                UnitState u = createUnit(p, Math.round(spawnX), surfaceY - 8, p.team == TeamId.RED ? 45 : 135);
                units.add(u);
                statsMap.put(p.playerId, createStat(p));
            }
        } else {
            double margin = 75.0;
            double span = WeaponSpec.WORLD_WIDTH - margin * 2;
            for (int idx = 0; idx < room.players.size(); idx++) {
                RoomPlayer p = room.players.get(idx);
                double spawnX = room.players.size() == 1
                        ? WeaponSpec.WORLD_WIDTH / 2.0
                        : margin + (span * idx) / (room.players.size() - 1);
                int surfaceY = terrain.findSurfaceY(spawnX);
                UnitState u = createUnit(p, Math.round(spawnX), surfaceY - 8, spawnX < WeaponSpec.WORLD_WIDTH / 2.0 ? 45 : 135);
                units.add(u);
                statsMap.put(p.playerId, createStat(p));
            }
        }

        InternalMatch match = new InternalMatch();
        match.round = 1;
        match.turnIndex = 0;
        match.activePlayerId = units.get(0).playerId;
        match.phase = MatchPhase.AIMING;
        match.turnTimeRemaining = room.config.turnSeconds;
        match.wind = rollWind();
        match.terrain = terrain;
        match.units = units;
        match.projectiles = new ArrayList<>();
        match.statsMap = statsMap;

        room.status = RoomStatus.PLAYING;
        room.match = match;

        RoomSnapshot snap = buildRoomSnapshotLocked(room, true);
        broadcastRoomMessageLocked(room, Map.of("type", "match_started", "room", snap));
        broadcastPublicRooms();
        scheduleBotTurnIfNeededLocked(room);
    }

    private UnitState createUnit(RoomPlayer p, double x, double y, int angle) {
        UnitState u = new UnitState();
        u.playerId = p.playerId;
        u.nickname = p.nickname;
        u.isBot = p.isBot;
        u.team = p.team;
        u.color = p.color;
        u.x = x;
        u.y = y;
        u.hp = 100;
        u.maxHp = 100;
        u.alive = true;
        u.angle = angle;
        u.power = 55;
        u.fuel = WeaponSpec.MAX_FUEL_PER_TURN;
        for (WeaponId wid : WeaponId.values()) {
            u.ammo.put(wid, WeaponSpec.of(wid).initialAmmo());
        }
        u.selectedWeapon = WeaponId.SHELL;
        return u;
    }

    private MatchPlayerStats createStat(RoomPlayer p) {
        MatchPlayerStats s = new MatchPlayerStats();
        s.playerId = p.playerId;
        s.nickname = p.nickname;
        s.team = p.team;
        s.isBot = p.isBot;
        s.alive = true;
        s.hpRemaining = 100;
        return s;
    }

    private double rollWind() {
        return Math.round((ThreadLocalRandom.current().nextDouble() * 32.0 - 16.0) * 10.0) / 10.0;
    }

    private void handleGameMove(PlayerSession session, int direction) {
        if (direction != -1 && direction != 1) return;
        InternalRoom room = roomsById.get(session.roomId != null ? session.roomId : "");
        if (room == null) return;
        room.lock.lock();
        try {
            if (room.status != RoomStatus.PLAYING || room.match == null) return;
            if (room.match.phase != MatchPhase.AIMING || !session.playerId.equals(room.match.activePlayerId)) return;
            UnitState unit = findUnit(room.match, session.playerId);
            if (unit != null && PhysicsEngine.moveUnitHorizontal(unit, direction, room.match.terrain, 4)) {
                broadcastMatchTickLocked(room);
            }
        } finally {
            room.lock.unlock();
        }
    }

    private void handleGameAim(PlayerSession session, int angle, int power) {
        InternalRoom room = roomsById.get(session.roomId != null ? session.roomId : "");
        if (room == null) return;
        room.lock.lock();
        try {
            if (room.status != RoomStatus.PLAYING || room.match == null) return;
            if (room.match.phase != MatchPhase.AIMING || !session.playerId.equals(room.match.activePlayerId)) return;
            UnitState unit = findUnit(room.match, session.playerId);
            if (unit == null) return;
            unit.angle = Math.max(5, Math.min(175, angle));
            unit.power = Math.max(10, Math.min(100, power));
            broadcastMatchTickLocked(room);
        } finally {
            room.lock.unlock();
        }
    }

    private void handleGameWeapon(PlayerSession session, WeaponId weapon) {
        if (weapon == null) return;
        InternalRoom room = roomsById.get(session.roomId != null ? session.roomId : "");
        if (room == null) return;
        room.lock.lock();
        try {
            if (room.status != RoomStatus.PLAYING || room.match == null) return;
            if (room.match.phase != MatchPhase.AIMING || !session.playerId.equals(room.match.activePlayerId)) return;
            UnitState unit = findUnit(room.match, session.playerId);
            if (unit == null || unit.ammo.getOrDefault(weapon, 0) == 0) return;
            unit.selectedWeapon = weapon;
            broadcastMatchTickLocked(room);
        } finally {
            room.lock.unlock();
        }
    }

    private void handleGameFire(PlayerSession session, int angle, int power, WeaponId weapon) {
        InternalRoom room = roomsById.get(session.roomId != null ? session.roomId : "");
        if (room == null) return;
        room.lock.lock();
        try {
            if (room.status != RoomStatus.PLAYING || room.match == null) return;
            if (room.match.phase != MatchPhase.AIMING || !session.playerId.equals(room.match.activePlayerId)) return;
            UnitState unit = findUnit(room.match, session.playerId);
            if (unit == null || !unit.alive) return;

            unit.angle = Math.max(5, Math.min(175, angle));
            unit.power = Math.max(10, Math.min(100, power));
            WeaponId chosen = (weapon != null && unit.ammo.getOrDefault(weapon, 0) != 0) ? weapon : WeaponId.SHELL;
            unit.selectedWeapon = chosen;
            executeFireLocked(room, unit, chosen);
        } finally {
            room.lock.unlock();
        }
    }

    private void executeFireLocked(InternalRoom room, UnitState unit, WeaponId weapon) {
        InternalMatch match = room.match;
        if (match == null) return;

        int remaining = unit.ammo.getOrDefault(weapon, -1);
        if (remaining > 0) {
            unit.ammo.put(weapon, remaining - 1);
        }

        PhysicsEngine.Point start = PhysicsEngine.spawnPointForBarrel(unit);
        PhysicsEngine.Velocity vel = PhysicsEngine.launchVelocity(unit.angle, unit.power, weapon);

        match.projectileCounter += 1;
        ProjectileState proj = new ProjectileState();
        proj.id = "proj-" + match.projectileCounter;
        proj.ownerId = unit.playerId;
        proj.weapon = weapon;
        proj.x = start.x();
        proj.y = start.y();
        proj.vx = vel.vx();
        proj.vy = vel.vy();
        proj.isSubmunition = false;
        proj.hasSplit = false;
        proj.drillRemaining = WeaponSpec.of(weapon).drillDepth();

        MatchPlayerStats st = match.statsMap.get(unit.playerId);
        if (st != null) st.shotsFired += 1;

        match.projectiles.clear();
        match.projectiles.add(proj);
        match.phase = MatchPhase.PROJECTILE_FLIGHT;
        broadcastMatchTickLocked(room);
    }

    private void scheduleBotTurnIfNeededLocked(InternalRoom room) {
        InternalMatch match = room.match;
        if (match == null || room.status != RoomStatus.PLAYING || match.phase != MatchPhase.AIMING) return;

        UnitState unit = findUnit(match, match.activePlayerId);
        RoomPlayer rp = room.players.stream().filter(p -> p.playerId.equals(match.activePlayerId)).findFirst().orElse(null);
        if (unit == null || !unit.alive || !unit.isBot) return;

        if (match.aiActionFuture != null) {
            match.aiActionFuture.cancel(false);
        }

        AIDifficulty diff = (rp != null && rp.botDifficulty != null) ? rp.botDifficulty : room.config.aiDifficulty;
        String botId = unit.playerId;

        match.aiActionFuture = scheduler.schedule(() -> {
            room.lock.lock();
            try {
                if (room.status != RoomStatus.PLAYING || room.match == null || room.match.phase != MatchPhase.AIMING) return;
                if (!botId.equals(room.match.activePlayerId)) return;
                UnitState botUnit = findUnit(room.match, botId);
                if (botUnit == null || !botUnit.alive) return;

                BotAiSolver.AIDecision decision = BotAiSolver.computeAIShot(
                        botUnit, room.match.units, room.match.terrain, room.match.wind, diff);
                if (decision.moveDirection() != 0 && decision.moveSteps() > 0) {
                    for (int i = 0; i < decision.moveSteps(); i++) {
                        PhysicsEngine.moveUnitHorizontal(botUnit, decision.moveDirection(), room.match.terrain, 3);
                    }
                }
                botUnit.angle = decision.angle();
                botUnit.power = decision.power();
                botUnit.selectedWeapon = botUnit.ammo.getOrDefault(decision.weapon(), 0) != 0
                        ? decision.weapon() : WeaponId.SHELL;
                broadcastMatchTickLocked(room);

                room.match.aiActionFuture = scheduler.schedule(() -> {
                    room.lock.lock();
                    try {
                        if (room.status != RoomStatus.PLAYING || room.match == null || room.match.phase != MatchPhase.AIMING) return;
                        if (!botId.equals(room.match.activePlayerId)) return;
                        UnitState u2 = findUnit(room.match, botId);
                        if (u2 == null || !u2.alive) return;
                        executeFireLocked(room, u2, u2.selectedWeapon);
                    } finally {
                        room.lock.unlock();
                    }
                }, 450, TimeUnit.MILLISECONDS);
            } finally {
                room.lock.unlock();
            }
        }, 850, TimeUnit.MILLISECONDS);
    }

    private void tickAllMatchesSafe() {
        try {
            long now = System.currentTimeMillis();
            double dt = Math.min(0.05, Math.max(0.01, (now - lastPhysicsTimeMs) / 1000.0));
            lastPhysicsTimeMs = now;

            for (InternalRoom room : roomsById.values()) {
                if (room.status != RoomStatus.PLAYING) continue;
                room.lock.lock();
                try {
                    if (room.status == RoomStatus.PLAYING && room.match != null) {
                        tickRoomMatchLocked(room, dt);
                    }
                } finally {
                    room.lock.unlock();
                }
            }
        } catch (Exception e) {
            log.error("Error during physics tick", e);
        }
    }

    private void tickRoomMatchLocked(InternalRoom room, double dt) {
        InternalMatch match = room.match;
        if (match == null) return;
        room.tickCounter += 1;

        if (match.phase == MatchPhase.AIMING) {
            match.turnTimeRemaining = Math.max(0.0, match.turnTimeRemaining - dt);
            if (room.tickCounter % 10 == 0) {
                broadcastMatchTickLocked(room);
            }
            if (match.turnTimeRemaining <= 0.0) {
                advanceTurnLocked(room);
            }
            return;
        }

        if (match.phase == MatchPhase.PROJECTILE_FLIGHT) {
            PhysicsEngine.StepResult result = PhysicsEngine.stepProjectiles(
                    match.projectiles,
                    match.units,
                    match.terrain,
                    match.wind,
                    dt,
                    () -> {
                        match.projectileCounter += 1;
                        return "proj-" + match.projectileCounter;
                    }
            );

            if (!result.craters().isEmpty() || !result.explosions().isEmpty()) {
                applyCombatStatsLocked(match, result.explosions(), result.terrainDestroyedTotal());
                broadcastRoomMessageLocked(room, Map.of(
                        "type", "terrain_crater",
                        "craters", result.craters(),
                        "explosions", result.explosions()
                ));
            }

            if (match.projectiles.isEmpty()) {
                for (UnitState u : match.units) {
                    if (!u.alive) continue;
                    PhysicsEngine.settleUnitImmediate(u, match.terrain);
                    MatchPlayerStats st = match.statsMap.get(u.playerId);
                    if (st != null) {
                        st.hpRemaining = u.hp;
                        st.alive = u.alive;
                    }
                }
                match.phase = MatchPhase.SETTLING;
                match.settleTicksRemaining = 12;
            }
            broadcastMatchTickLocked(room);
            return;
        }

        if (match.phase == MatchPhase.SETTLING) {
            match.settleTicksRemaining -= 1;
            if (match.settleTicksRemaining <= 0) {
                if (!checkMatchVictoryLocked(room)) {
                    advanceTurnLocked(room);
                }
            }
        }
    }

    private void applyCombatStatsLocked(InternalMatch match, List<ExplosionEvent> explosions, int terrainDestroyedTotal) {
        MatchPlayerStats activeStat = match.statsMap.get(match.activePlayerId);
        if (activeStat != null) {
            activeStat.terrainDestroyed += terrainDestroyedTotal;
        }

        UnitState attacker = findUnit(match, match.activePlayerId);
        for (ExplosionEvent exp : explosions) {
            if (!exp.hits().isEmpty() && activeStat != null) {
                boolean hitEnemy = exp.hits().stream().anyMatch(h -> !h.playerId().equals(match.activePlayerId));
                if (hitEnemy) activeStat.directHits += 1;
            }
            for (ExplosionHit hit : exp.hits()) {
                UnitState victim = findUnit(match, hit.playerId());
                MatchPlayerStats vStat = match.statsMap.get(hit.playerId());
                if (vStat != null) {
                    vStat.hpRemaining = hit.newHp();
                    vStat.alive = !hit.killed();
                }
                if (activeStat != null && !hit.playerId().equals(match.activePlayerId)) {
                    boolean sameTeam = attacker != null && victim != null
                            && attacker.team != TeamId.NONE && attacker.team == victim.team;
                    if (!sameTeam) {
                        activeStat.damageDealt += hit.damage();
                        if (hit.killed()) activeStat.kills += 1;
                    }
                }
            }
        }
    }

    private boolean checkMatchVictoryLocked(InternalRoom room) {
        InternalMatch match = room.match;
        if (match == null || match.phase == MatchPhase.ENDED) return false;

        List<UnitState> living = match.units.stream().filter(u -> u.alive).toList();
        if (room.config.mode == GameMode.FFA) {
            if (living.size() <= 1) {
                UnitState winner = living.isEmpty() ? null : living.get(0);
                finishMatchLocked(room, null, winner != null ? winner.playerId : null,
                        winner != null ? winner.nickname + " Wins" : "Draw");
                return true;
            }
            return false;
        }

        boolean redAlive = living.stream().anyMatch(u -> u.team == TeamId.RED);
        boolean blueAlive = living.stream().anyMatch(u -> u.team == TeamId.BLUE);

        if (!redAlive && !blueAlive) {
            finishMatchLocked(room, null, null, "Mutual Destruction — Draw");
            return true;
        }
        if (!blueAlive) {
            finishMatchLocked(room, TeamId.RED, null, "Team Red Victory");
            return true;
        }
        if (!redAlive) {
            finishMatchLocked(room, TeamId.BLUE, null, "Team Blue Victory");
            return true;
        }
        return false;
    }

    private void finishMatchLocked(InternalRoom room, TeamId winnerTeam, String winnerPlayerId, String winnerLabel) {
        InternalMatch match = room.match;
        if (match == null) return;
        if (match.aiActionFuture != null) {
            match.aiActionFuture.cancel(false);
            match.aiActionFuture = null;
        }

        room.status = RoomStatus.ENDED;
        match.phase = MatchPhase.ENDED;
        match.winnerTeam = winnerTeam;
        match.winnerPlayerId = winnerPlayerId;
        match.winnerLabel = winnerLabel;

        broadcastRoomMessageLocked(room, Map.of("type", "match_ended", "match", buildMatchSnapshotLocked(room, false)));
        broadcastPublicRooms();
    }

    private void advanceTurnLocked(InternalRoom room) {
        InternalMatch match = room.match;
        if (match == null || match.phase == MatchPhase.ENDED) return;

        int n = match.units.size();
        int nextIdx = match.turnIndex;
        boolean wrapped = false;

        for (int step = 1; step <= n; step++) {
            int candidate = (match.turnIndex + step) % n;
            if (candidate <= match.turnIndex) wrapped = true;
            if (match.units.get(candidate).alive) {
                nextIdx = candidate;
                break;
            }
        }
        if (wrapped) match.round += 1;

        match.turnIndex = nextIdx;
        UnitState nextUnit = match.units.get(nextIdx);
        nextUnit.fuel = WeaponSpec.MAX_FUEL_PER_TURN;
        if (nextUnit.ammo.getOrDefault(nextUnit.selectedWeapon, 0) == 0) {
            nextUnit.selectedWeapon = WeaponId.SHELL;
        }

        match.activePlayerId = nextUnit.playerId;
        match.phase = MatchPhase.AIMING;
        match.turnTimeRemaining = room.config.turnSeconds;
        match.wind = rollWind();

        Map<String, Object> turnMsg = new LinkedHashMap<>();
        turnMsg.put("type", "turn_changed");
        turnMsg.put("activePlayerId", match.activePlayerId);
        turnMsg.put("round", match.round);
        turnMsg.put("wind", match.wind);
        turnMsg.put("turnTimeRemaining", (int) Math.ceil(match.turnTimeRemaining));
        broadcastRoomMessageLocked(room, turnMsg);

        broadcastMatchTickLocked(room);
        scheduleBotTurnIfNeededLocked(room);
    }

    private UnitState findUnit(InternalMatch match, String playerId) {
        for (UnitState u : match.units) {
            if (u.playerId.equals(playerId)) return u;
        }
        return null;
    }

    private MatchStateSnapshot buildMatchSnapshotLocked(InternalRoom room, boolean includeTerrain) {
        InternalMatch m = room.match;
        MatchStateSnapshot snap = new MatchStateSnapshot();
        snap.roomId = room.roomId;
        snap.round = m.round;
        snap.turnIndex = m.turnIndex;
        snap.activePlayerId = m.activePlayerId;
        snap.phase = m.phase;
        snap.turnTimeRemaining = (int) Math.ceil(m.turnTimeRemaining);
        snap.wind = m.wind;
        snap.units = m.units.stream().map(UnitState::copy).toList();
        snap.projectiles = m.projectiles.stream().map(ProjectileState::copy).toList();
        snap.stats = m.statsMap.values().stream().map(MatchPlayerStats::copy).toList();
        snap.winnerTeam = m.winnerTeam;
        snap.winnerPlayerId = m.winnerPlayerId;
        snap.winnerLabel = m.winnerLabel;
        if (includeTerrain) {
            snap.terrainRle = m.terrain.encodeRLE();
        }
        return snap;
    }

    private RoomSnapshot buildRoomSnapshotLocked(InternalRoom room, boolean includeTerrain) {
        RoomSnapshot snap = new RoomSnapshot();
        snap.roomId = room.roomId;
        snap.code = room.code;
        snap.config = room.config.copy();
        snap.status = room.status;
        snap.hostId = room.hostId;
        snap.players = room.players.stream().map(RoomPlayer::copy).toList();
        snap.match = room.match != null ? buildMatchSnapshotLocked(room, includeTerrain) : null;
        return snap;
    }

    private void broadcastRoomUpdateLocked(InternalRoom room, String excludePlayerId) {
        RoomSnapshot snap = buildRoomSnapshotLocked(room, false);
        Map<String, Object> msg = Map.of("type", "room_updated", "room", snap);
        for (RoomPlayer p : room.players) {
            if (p.isBot || p.playerId.equals(excludePlayerId)) continue;
            WebSocketSession ws = socketsByPlayerId.get(p.playerId);
            if (ws != null) sendPayload(ws, msg);
        }
    }

    private void broadcastMatchTickLocked(InternalRoom room) {
        if (room.match == null) return;
        MatchStateSnapshot snap = buildMatchSnapshotLocked(room, false);
        broadcastRoomMessageLocked(room, Map.of("type", "match_tick", "match", snap));
    }

    private void broadcastRoomMessageLocked(InternalRoom room, Object msg) {
        for (RoomPlayer p : room.players) {
            if (p.isBot) continue;
            WebSocketSession ws = socketsByPlayerId.get(p.playerId);
            if (ws != null) sendPayload(ws, msg);
        }
    }

    private void broadcastPublicRooms() {
        List<PublicRoomSummary> rooms = listPublicRooms();
        Map<String, Object> msg = Map.of("type", "public_rooms", "rooms", rooms);
        for (Map.Entry<String, WebSocketSession> entry : socketsByPlayerId.entrySet()) {
            PlayerSession session = sessionsById.get(entry.getKey());
            if (session != null && session.roomId == null) {
                sendPayload(entry.getValue(), msg);
            }
        }
    }

    private void sendError(WebSocketSession ws, String message) {
        sendPayload(ws, Map.of("type", "error", "message", message));
    }

    private void sendPayload(WebSocketSession ws, Object payload) {
        if (ws == null || !ws.isOpen()) return;
        try {
            String json = objectMapper.writeValueAsString(payload);
            synchronized (ws) {
                if (ws.isOpen()) {
                    ws.sendMessage(new TextMessage(json));
                }
            }
        } catch (Exception ignored) {
        }
    }

    private void cleanupExpiredSafe() {
        try {
            long now = System.currentTimeMillis();
            for (PlayerSession session : sessionsById.values()) {
                if (!session.connected && (now - session.lastSeenAt) > RECONNECT_GRACE_MS) {
                    if (session.roomId != null) {
                        removePlayerFromRoom(session.playerId, session.roomId);
                    }
                    sessionsById.remove(session.playerId);
                    sessionsByToken.remove(session.sessionToken);
                }
            }
            for (InternalRoom room : roomsById.values()) {
                boolean delete = false;
                room.lock.lock();
                try {
                    boolean hasHuman = room.players.stream().anyMatch(p -> !p.isBot);
                    if (!hasHuman) {
                        if (room.match != null && room.match.aiActionFuture != null) {
                            room.match.aiActionFuture.cancel(false);
                        }
                        delete = true;
                    }
                } finally {
                    room.lock.unlock();
                }
                if (delete) {
                    roomsById.remove(room.roomId);
                    roomIdByCode.remove(room.code);
                }
            }
        } catch (Exception e) {
            log.error("Error during cleanup", e);
        }
    }

    private MapPreset parseMapPreset(String raw) {
        if (raw == null) return MapPreset.ALPINE_RIDGE;
        try {
            return MapPreset.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return MapPreset.ALPINE_RIDGE;
        }
    }

    private AIDifficulty parseDifficulty(String raw) {
        if (raw == null) return AIDifficulty.MEDIUM;
        try {
            return AIDifficulty.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return AIDifficulty.MEDIUM;
        }
    }

    private GameMode parseGameMode(String raw) {
        if (raw == null) return GameMode.DUEL_1V1;
        try {
            return GameMode.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return GameMode.DUEL_1V1;
        }
    }

    private TeamId parseTeam(String raw) {
        if (raw == null) return TeamId.NONE;
        try {
            return TeamId.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return TeamId.NONE;
        }
    }

    private WeaponId parseWeapon(String raw) {
        if (raw == null) return WeaponId.SHELL;
        try {
            return WeaponId.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return WeaponId.SHELL;
        }
    }
}
