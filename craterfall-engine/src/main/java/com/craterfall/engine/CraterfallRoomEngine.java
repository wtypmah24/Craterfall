package com.craterfall.engine;

import com.craterfall.model.GameEnums.*;
import com.craterfall.model.GameModels.*;
import com.craterfall.model.WeaponSpec;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Pure-Java 17, framework-free authoritative Craterfall room, match, physics,
 * and bot engine. Shared identically between the Spring Boot web backend and
 * the Android app (Offline vs Bots and Bluetooth Host modes).
 */
public class CraterfallRoomEngine {
    private static final Logger log = Logger.getLogger(CraterfallRoomEngine.class.getName());

    public static final long DEFAULT_RECONNECT_GRACE_MS = 90_000L;
    public static final long DEFAULT_CLEANUP_INTERVAL_MS = 15_000L;
    public static final long DEFAULT_PHYSICS_TICK_MS = 33L;
    public static final long DEFAULT_BOT_THINK_DELAY_MS = 850L;
    public static final long DEFAULT_BOT_FIRE_DELAY_MS = 450L;

    private static final String[] PLAYER_PALETTE = {
        "#EF4444", "#38BDF8", "#F59E0B", "#10B981", "#A78BFA", "#FB7185"
    };
    private static final String[] RED_PALETTE = {"#EF4444", "#F97316", "#FB7185"};
    private static final String[] BLUE_PALETTE = {"#38BDF8", "#60A5FA", "#34D399"};
    private static final String CODE_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final char[] HEX_CHARS = "0123456789abcdef".toCharArray();

    private final ObjectMapper objectMapper;
    private final SecureRandom secureRandom = new SecureRandom();
    private final long tickBroadcastIntervalMs;
    private final long botThinkDelayMs;
    private final long botFireDelayMs;
    private final Consumer<String> onRoomCodeActive;

    // In-memory thread-safe stores (no external database)
    private final ConcurrentHashMap<String, PlayerSession> sessionsByToken = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, PlayerSession> sessionsById = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, ClientConnection> socketsByPlayerId = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, String> playerIdBySocketId = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, InternalRoom> roomsById = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, String> roomIdByCode = new ConcurrentHashMap<>();

    private final ScheduledExecutorService scheduler;
    private volatile long lastPhysicsTimeMs = System.currentTimeMillis();
    private volatile boolean paused = false;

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
        long lastTickBroadcastMs;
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

    public CraterfallRoomEngine(ObjectMapper objectMapper) {
        this(
                objectMapper,
                true,
                DEFAULT_PHYSICS_TICK_MS,
                DEFAULT_PHYSICS_TICK_MS,
                DEFAULT_BOT_THINK_DELAY_MS,
                DEFAULT_BOT_FIRE_DELAY_MS,
                null
        );
    }

    public CraterfallRoomEngine(
            ObjectMapper objectMapper,
            boolean autoTick,
            long physicsTickMs,
            long tickBroadcastIntervalMs,
            long botThinkDelayMs,
            long botFireDelayMs,
            Consumer<String> onRoomCodeActive
    ) {
        this.objectMapper = objectMapper;
        this.tickBroadcastIntervalMs = Math.max(0L, tickBroadcastIntervalMs);
        this.botThinkDelayMs = Math.max(0L, botThinkDelayMs);
        this.botFireDelayMs = Math.max(0L, botFireDelayMs);
        this.onRoomCodeActive = onRoomCodeActive;
        this.scheduler = Executors.newScheduledThreadPool(2, new ThreadFactory() {
            private int seq = 0;

            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "craterfall-engine-" + (++seq));
                t.setDaemon(true);
                return t;
            }
        });
        if (autoTick) {
            long tickMs = Math.max(16L, physicsTickMs);
            this.scheduler.scheduleAtFixedRate(
                    this::cleanupExpiredSafe,
                    DEFAULT_CLEANUP_INTERVAL_MS,
                    DEFAULT_CLEANUP_INTERVAL_MS,
                    TimeUnit.MILLISECONDS
            );
            this.scheduler.scheduleAtFixedRate(
                    this::tickAllMatchesSafe,
                    tickMs,
                    tickMs,
                    TimeUnit.MILLISECONDS
            );
        }
    }

    public void setPaused(boolean paused) {
        this.paused = paused;
        if (!paused) {
            this.lastPhysicsTimeMs = System.currentTimeMillis();
        }
    }

    public boolean isPaused() {
        return paused;
    }

    public void shutdown() {
        for (InternalRoom room : roomsById.values()) {
            room.lock.lock();
            try {
                if (room.match != null && room.match.aiActionFuture != null) {
                    room.match.aiActionFuture.cancel(false);
                    room.match.aiActionFuture = null;
                }
            } finally {
                room.lock.unlock();
            }
        }
        scheduler.shutdownNow();
        socketsByPlayerId.clear();
        playerIdBySocketId.clear();
        roomsById.clear();
        roomIdByCode.clear();
        sessionsById.clear();
        sessionsByToken.clear();
    }

    /**
     * Advances all active matches synchronously by {@code dt} seconds.
     * Useful for deterministic unit tests and manual fixed-step loops.
     */
    public void tickOnce(double dt) {
        double clampedDt = Math.min(0.05, Math.max(0.005, dt));
        for (InternalRoom room : roomsById.values()) {
            if (room.status != RoomStatus.PLAYING) continue;
            room.lock.lock();
            try {
                if (room.status == RoomStatus.PLAYING && room.match != null) {
                    tickRoomMatchLocked(room, clampedDt, true);
                }
            } finally {
                room.lock.unlock();
            }
        }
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
        String token = bytesToHex(bytes);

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
                int humanCount = 0;
                String hostName = "Host";
                for (RoomPlayer p : room.players) {
                    if (!p.isBot) humanCount++;
                    if (p.playerId.equals(room.hostId)) hostName = p.nickname;
                }
                if (humanCount == 0) continue;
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

    public void handleSocketClose(ClientConnection ws) {
        if (ws == null) return;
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
                    RoomPlayer rp = findRoomPlayerLocked(room, playerId);
                    if (rp != null) {
                        rp.connected = false;
                        broadcastRoomUpdateLocked(room, null);
                    }
                } finally {
                    room.lock.unlock();
                }
            }
        }
    }

    public void handleTextMessage(ClientConnection ws, String payload) {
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
            case "list_rooms":
                sendPayload(ws, mapOf("type", "public_rooms", "rooms", listPublicRooms()));
                break;
            case "create_room":
                handleCreateRoom(session, ws, root.path("config"));
                break;
            case "create_solo":
                handleCreateSolo(
                        session,
                        parseMapPreset(root.path("mapPreset").asText(null)),
                        parseDifficulty(root.path("aiDifficulty").asText(null)),
                        root.path("enemyCount").asInt(1)
                );
                break;
            case "join_room":
                handleJoinRoom(session, ws, root.path("codeOrId").asText(null));
                break;
            case "leave_room":
                handleLeaveRoom(session, ws);
                break;
            case "toggle_ready":
                handleToggleReady(session, ws);
                break;
            case "switch_team":
                handleSwitchTeam(session, ws, parseTeam(root.path("team").asText(null)));
                break;
            case "update_config":
                handleUpdateConfig(session, ws, root.path("config"));
                break;
            case "add_bot":
                handleAddBot(session, ws, root.hasNonNull("difficulty") ? parseDifficulty(root.get("difficulty").asText()) : null);
                break;
            case "remove_bot":
                handleRemoveBot(session, ws, root.path("botId").asText(""));
                break;
            case "start_match":
                handleStartMatch(session, ws);
                break;
            case "return_to_lobby":
                handleReturnToLobby(session, ws);
                break;
            case "rematch":
                handleRematch(session, ws);
                break;
            case "game_move":
                handleGameMove(session, root.path("direction").asInt(0));
                break;
            case "game_aim":
                handleGameAim(session, root.path("angle").asInt(45), root.path("power").asInt(55));
                break;
            case "game_weapon":
                handleGameWeapon(session, parseWeapon(root.path("weapon").asText(null)));
                break;
            case "game_fire":
                handleGameFire(
                        session,
                        root.path("angle").asInt(45),
                        root.path("power").asInt(55),
                        parseWeapon(root.path("weapon").asText(null))
                );
                break;
            default:
                sendError(ws, "Unknown action.");
                break;
        }
    }

    private void handleAuth(ClientConnection ws, String token) {
        if (isNullOrBlank(token)) {
            sendError(ws, "Missing session token.");
            return;
        }
        PlayerSession session = sessionsByToken.get(token);
        if (session == null) {
            sendError(ws, "Session expired or invalid. Enter a nickname to continue.");
            return;
        }

        ClientConnection oldWs = socketsByPlayerId.put(session.playerId, ws);
        if (oldWs != null && !oldWs.getId().equals(ws.getId())) {
            playerIdBySocketId.remove(oldWs.getId());
            try {
                oldWs.close();
            } catch (Exception ignored) {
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
                    RoomPlayer rp = findRoomPlayerLocked(room, session.playerId);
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
        sendPayload(ws, mapOf("type", "public_rooms", "rooms", listPublicRooms()));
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
        int redCount = 0;
        int blueCount = 0;
        for (RoomPlayer p : room.players) {
            if (p.team == TeamId.RED) redCount++;
            else if (p.team == TeamId.BLUE) blueCount++;
        }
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

    private void handleCreateRoom(PlayerSession session, ClientConnection ws, JsonNode configNode) {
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

        if (onRoomCodeActive != null) {
            onRoomCodeActive.accept(code);
        }

        sendPayload(ws, mapOf("type", "room_joined", "room", buildRoomSnapshotLocked(room, true)));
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

        if (onRoomCodeActive != null) {
            onRoomCodeActive.accept(code);
        }

        room.lock.lock();
        try {
            startMatchInRoomLocked(room);
        } finally {
            room.lock.unlock();
        }
    }

    private void handleJoinRoom(PlayerSession session, ClientConnection ws, String rawCodeOrId) {
        if (isNullOrBlank(rawCodeOrId)) {
            sendError(ws, "Enter a valid room code.");
            return;
        }
        String key = rawCodeOrId.trim().toUpperCase(Locale.ROOT);
        String targetRoomId = roomIdByCode.get(key);
        if (targetRoomId == null) {
            targetRoomId = rawCodeOrId.trim();
        }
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
            RoomPlayer existing = findRoomPlayerLocked(room, session.playerId);
            if (existing != null) {
                existing.connected = true;
                session.roomId = room.roomId;
                sendPayload(ws, mapOf("type", "room_joined", "room", buildRoomSnapshotLocked(room, true)));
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

            sendPayload(ws, mapOf("type", "room_joined", "room", buildRoomSnapshotLocked(room, true)));
            broadcastRoomUpdateLocked(room, session.playerId);
        } finally {
            room.lock.unlock();
        }
        broadcastPublicRooms();
    }

    private void handleLeaveRoom(PlayerSession session, ClientConnection ws) {
        if (session.roomId == null) {
            sendPayload(ws, Collections.singletonMap("type", "room_left"));
            return;
        }
        removePlayerFromRoom(session.playerId, session.roomId);
        sendPayload(ws, Collections.singletonMap("type", "room_left"));
        sendPayload(ws, mapOf("type", "public_rooms", "rooms", listPublicRooms()));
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
            Iterator<RoomPlayer> it = room.players.iterator();
            while (it.hasNext()) {
                if (it.next().playerId.equals(playerId)) {
                    it.remove();
                }
            }

            if (room.match != null && room.status == RoomStatus.PLAYING) {
                UnitState unit = findUnit(room.match, playerId);
                if (unit != null && unit.alive) {
                    unit.alive = false;
                    unit.hp = 0;
                    MatchPlayerStats st = room.match.statsMap.get(playerId);
                    if (st != null) {
                        st.alive = false;
                        st.hpRemaining = 0;
                    }
                }
                if (playerId.equals(room.match.activePlayerId)) {
                    advanceTurnLocked(room);
                }
                checkMatchVictoryLocked(room);
            }

            List<RoomPlayer> remainingHumans = new ArrayList<>();
            for (RoomPlayer p : room.players) {
                if (!p.isBot) remainingHumans.add(p);
            }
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

    private InternalRoom getPlayerRoom(PlayerSession session, ClientConnection ws) {
        String roomId = session.roomId;
        if (roomId == null) {
            sendError(ws, "You are not currently in a room.");
            return null;
        }
        InternalRoom room = roomsById.get(roomId);
        if (room == null) {
            session.roomId = null;
            sendPayload(ws, mapOf("type", "room_left", "reason", "Room no longer exists."));
            return null;
        }
        return room;
    }

    private void handleToggleReady(PlayerSession session, ClientConnection ws) {
        InternalRoom room = getPlayerRoom(session, ws);
        if (room == null) return;
        room.lock.lock();
        try {
            if (room.status != RoomStatus.LOBBY) return;
            RoomPlayer p = findRoomPlayerLocked(room, session.playerId);
            if (p != null) {
                p.ready = !p.ready;
                broadcastRoomUpdateLocked(room, null);
            }
        } finally {
            room.lock.unlock();
        }
    }

    private void handleSwitchTeam(PlayerSession session, ClientConnection ws, TeamId team) {
        if (team != TeamId.RED && team != TeamId.BLUE) return;
        InternalRoom room = getPlayerRoom(session, ws);
        if (room == null) return;
        room.lock.lock();
        try {
            if (room.status != RoomStatus.LOBBY || room.config.mode == GameMode.FFA) return;
            RoomPlayer p = findRoomPlayerLocked(room, session.playerId);
            if (p != null) {
                p.team = team;
                p.color = pickPlayerColorLocked(room, team);
                broadcastRoomUpdateLocked(room, null);
            }
        } finally {
            room.lock.unlock();
        }
    }

    private void handleUpdateConfig(PlayerSession session, ClientConnection ws, JsonNode configNode) {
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

    private void handleAddBot(PlayerSession session, ClientConnection ws, AIDifficulty difficulty) {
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
            int botCount = 0;
            for (RoomPlayer p : room.players) {
                if (p.isBot) botCount++;
            }
            int botNum = botCount + 1;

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

    private void handleRemoveBot(PlayerSession session, ClientConnection ws, String botId) {
        InternalRoom room = getPlayerRoom(session, ws);
        if (room == null) return;
        room.lock.lock();
        try {
            if (room.status != RoomStatus.LOBBY || !session.playerId.equals(room.hostId)) return;
            Iterator<RoomPlayer> it = room.players.iterator();
            while (it.hasNext()) {
                RoomPlayer p = it.next();
                if (p.isBot && p.playerId.equals(botId)) {
                    it.remove();
                }
            }
            broadcastRoomUpdateLocked(room, null);
        } finally {
            room.lock.unlock();
        }
        broadcastPublicRooms();
    }

    private void handleStartMatch(PlayerSession session, ClientConnection ws) {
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
                boolean hasRed = false;
                boolean hasBlue = false;
                for (RoomPlayer p : room.players) {
                    if (p.team == TeamId.RED) hasRed = true;
                    if (p.team == TeamId.BLUE) hasBlue = true;
                }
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

    private void handleReturnToLobby(PlayerSession session, ClientConnection ws) {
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

    private void handleRematch(PlayerSession session, ClientConnection ws) {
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
            List<RoomPlayer> reds = new ArrayList<>();
            List<RoomPlayer> blues = new ArrayList<>();
            for (RoomPlayer p : room.players) {
                if (p.team == TeamId.RED) reds.add(p);
                else if (p.team == TeamId.BLUE) blues.add(p);
            }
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
        match.lastTickBroadcastMs = 0L;

        room.status = RoomStatus.PLAYING;
        room.match = match;

        RoomSnapshot snap = buildRoomSnapshotLocked(room, true);
        broadcastRoomMessageLocked(room, mapOf("type", "match_started", "room", snap));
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
                broadcastMatchTickLocked(room, true);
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
            broadcastMatchTickLocked(room, false);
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
            if (unit == null || getAmmo(unit, weapon) == 0) return;
            unit.selectedWeapon = weapon;
            broadcastMatchTickLocked(room, true);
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
            WeaponId chosen = (weapon != null && getAmmo(unit, weapon) != 0) ? weapon : WeaponId.SHELL;
            unit.selectedWeapon = chosen;
            executeFireLocked(room, unit, chosen);
        } finally {
            room.lock.unlock();
        }
    }

    private void executeFireLocked(InternalRoom room, UnitState unit, WeaponId weapon) {
        InternalMatch match = room.match;
        if (match == null) return;

        int remaining = getAmmo(unit, weapon, -1);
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
        broadcastMatchTickLocked(room, true);
    }

    private void scheduleBotTurnIfNeededLocked(InternalRoom room) {
        InternalMatch match = room.match;
        if (match == null || room.status != RoomStatus.PLAYING || match.phase != MatchPhase.AIMING) return;

        UnitState unit = findUnit(match, match.activePlayerId);
        RoomPlayer rp = findRoomPlayerLocked(room, match.activePlayerId);
        if (unit == null || !unit.alive || !unit.isBot) return;

        if (match.aiActionFuture != null) {
            match.aiActionFuture.cancel(false);
        }

        AIDifficulty diff = (rp != null && rp.botDifficulty != null) ? rp.botDifficulty : room.config.aiDifficulty;
        String botId = unit.playerId;

        match.aiActionFuture = scheduler.schedule(() -> {
            if (paused) return;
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
                botUnit.selectedWeapon = getAmmo(botUnit, decision.weapon()) != 0
                        ? decision.weapon() : WeaponId.SHELL;
                broadcastMatchTickLocked(room, true);

                room.match.aiActionFuture = scheduler.schedule(() -> {
                    if (paused) return;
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
                }, botFireDelayMs, TimeUnit.MILLISECONDS);
            } finally {
                room.lock.unlock();
            }
        }, botThinkDelayMs, TimeUnit.MILLISECONDS);
    }

    private void tickAllMatchesSafe() {
        if (paused) return;
        try {
            long now = System.currentTimeMillis();
            double dt = Math.min(0.05, Math.max(0.01, (now - lastPhysicsTimeMs) / 1000.0));
            lastPhysicsTimeMs = now;

            for (InternalRoom room : roomsById.values()) {
                if (room.status != RoomStatus.PLAYING) continue;
                room.lock.lock();
                try {
                    if (room.status == RoomStatus.PLAYING && room.match != null) {
                        tickRoomMatchLocked(room, dt, false);
                    }
                } finally {
                    room.lock.unlock();
                }
            }
        } catch (Exception e) {
            log.log(Level.SEVERE, "Error during physics tick", e);
        }
    }

    private void tickRoomMatchLocked(InternalRoom room, double dt, boolean forceBroadcast) {
        InternalMatch match = room.match;
        if (match == null) return;
        room.tickCounter += 1;

        if (match.phase == MatchPhase.AIMING) {
            match.turnTimeRemaining = Math.max(0.0, match.turnTimeRemaining - dt);
            if (room.tickCounter % 10 == 0 || forceBroadcast) {
                broadcastMatchTickLocked(room, forceBroadcast);
            }
            if (match.turnTimeRemaining <= 0.0) {
                advanceTurnLocked(room);
            }
            return;
        }

        if (match.phase == MatchPhase.PROJECTILE_FLIGHT) {
            final int[] counterBox = {match.projectileCounter};
            PhysicsEngine.StepResult result = PhysicsEngine.stepProjectiles(
                    match.projectiles,
                    match.units,
                    match.terrain,
                    match.wind,
                    dt,
                    () -> {
                        counterBox[0] += 1;
                        return "proj-" + counterBox[0];
                    }
            );
            match.projectileCounter = counterBox[0];

            boolean hadImpact = !result.craters().isEmpty() || !result.explosions().isEmpty();
            if (hadImpact) {
                applyCombatStatsLocked(match, result.explosions(), result.terrainDestroyedTotal());
                broadcastRoomMessageLocked(room, mapOf(
                        "type", "terrain_crater",
                        "craters", result.craters(),
                        "explosions", result.explosions()
                ));
            }

            boolean flightEnded = match.projectiles.isEmpty();
            if (flightEnded) {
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
            broadcastMatchTickLocked(room, forceBroadcast || hadImpact || flightEnded);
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
                boolean hitEnemy = false;
                for (ExplosionHit h : exp.hits()) {
                    if (!h.playerId().equals(match.activePlayerId)) {
                        hitEnemy = true;
                        break;
                    }
                }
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

        List<UnitState> living = new ArrayList<>();
        boolean redAlive = false;
        boolean blueAlive = false;
        for (UnitState u : match.units) {
            if (u.alive) {
                living.add(u);
                if (u.team == TeamId.RED) redAlive = true;
                if (u.team == TeamId.BLUE) blueAlive = true;
            }
        }

        if (room.config.mode == GameMode.FFA) {
            if (living.size() <= 1) {
                UnitState winner = living.isEmpty() ? null : living.get(0);
                finishMatchLocked(room, null, winner != null ? winner.playerId : null,
                        winner != null ? winner.nickname + " Wins" : "Draw");
                return true;
            }
            return false;
        }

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

        broadcastRoomMessageLocked(room, mapOf("type", "match_ended", "match", buildMatchSnapshotLocked(room, false)));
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
        if (getAmmo(nextUnit, nextUnit.selectedWeapon) == 0) {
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

        broadcastMatchTickLocked(room, true);
        scheduleBotTurnIfNeededLocked(room);
    }

    private RoomPlayer findRoomPlayerLocked(InternalRoom room, String playerId) {
        for (RoomPlayer p : room.players) {
            if (p.playerId.equals(playerId)) return p;
        }
        return null;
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

        List<UnitState> unitsCopy = new ArrayList<>(m.units.size());
        for (UnitState u : m.units) unitsCopy.add(u.copy());
        snap.units = unitsCopy;

        List<ProjectileState> projCopy = new ArrayList<>(m.projectiles.size());
        for (ProjectileState p : m.projectiles) projCopy.add(p.copy());
        snap.projectiles = projCopy;

        List<MatchPlayerStats> statsCopy = new ArrayList<>(m.statsMap.size());
        for (MatchPlayerStats s : m.statsMap.values()) statsCopy.add(s.copy());
        snap.stats = statsCopy;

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
        List<RoomPlayer> playersCopy = new ArrayList<>(room.players.size());
        for (RoomPlayer p : room.players) playersCopy.add(p.copy());
        snap.players = playersCopy;
        snap.match = room.match != null ? buildMatchSnapshotLocked(room, includeTerrain) : null;
        return snap;
    }

    private void broadcastRoomUpdateLocked(InternalRoom room, String excludePlayerId) {
        RoomSnapshot snap = buildRoomSnapshotLocked(room, false);
        Map<String, Object> msg = mapOf("type", "room_updated", "room", snap);
        String json = serialize(msg);
        if (json == null) return;
        for (RoomPlayer p : room.players) {
            if (p.isBot || p.playerId.equals(excludePlayerId)) continue;
            ClientConnection ws = socketsByPlayerId.get(p.playerId);
            if (ws != null && ws.isOpen()) ws.sendText(json);
        }
    }

    private void broadcastMatchTickLocked(InternalRoom room, boolean force) {
        InternalMatch m = room.match;
        if (m == null) return;
        long now = System.currentTimeMillis();
        if (!force && tickBroadcastIntervalMs > 0L && (now - m.lastTickBroadcastMs) < tickBroadcastIntervalMs) {
            return;
        }
        m.lastTickBroadcastMs = now;
        MatchStateSnapshot snap = buildMatchSnapshotLocked(room, false);
        broadcastRoomMessageLocked(room, mapOf("type", "match_tick", "match", snap));
    }

    private void broadcastRoomMessageLocked(InternalRoom room, Object msg) {
        String json = serialize(msg);
        if (json == null) return;
        for (RoomPlayer p : room.players) {
            if (p.isBot) continue;
            ClientConnection ws = socketsByPlayerId.get(p.playerId);
            if (ws != null && ws.isOpen()) ws.sendText(json);
        }
    }

    private void broadcastPublicRooms() {
        List<PublicRoomSummary> rooms = listPublicRooms();
        String json = serialize(mapOf("type", "public_rooms", "rooms", rooms));
        if (json == null) return;
        for (Map.Entry<String, ClientConnection> entry : socketsByPlayerId.entrySet()) {
            PlayerSession session = sessionsById.get(entry.getKey());
            if (session != null && session.roomId == null) {
                ClientConnection ws = entry.getValue();
                if (ws != null && ws.isOpen()) ws.sendText(json);
            }
        }
    }

    private void sendError(ClientConnection ws, String message) {
        sendPayload(ws, mapOf("type", "error", "message", message));
    }

    private void sendPayload(ClientConnection ws, Object payload) {
        if (ws == null || !ws.isOpen()) return;
        String json = serialize(payload);
        if (json != null) {
            ws.sendText(json);
        }
    }

    private String serialize(Object payload) {
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (Exception e) {
            return null;
        }
    }

    private void cleanupExpiredSafe() {
        try {
            long now = System.currentTimeMillis();
            for (PlayerSession session : sessionsById.values()) {
                if (!session.connected && (now - session.lastSeenAt) > DEFAULT_RECONNECT_GRACE_MS) {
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
                    boolean hasHuman = false;
                    for (RoomPlayer p : room.players) {
                        if (!p.isBot) {
                            hasHuman = true;
                            break;
                        }
                    }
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
            log.log(Level.SEVERE, "Error during cleanup", e);
        }
    }

    private static int getAmmo(UnitState unit, WeaponId weapon) {
        return getAmmo(unit, weapon, 0);
    }

    private static int getAmmo(UnitState unit, WeaponId weapon, int defaultVal) {
        if (unit.ammo == null) return defaultVal;
        Integer value = unit.ammo.get(weapon);
        return value != null ? value : defaultVal;
    }

    private static boolean isNullOrBlank(String s) {
        return s == null || s.trim().isEmpty();
    }

    private static String bytesToHex(byte[] bytes) {
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            out[i * 2] = HEX_CHARS[v >>> 4];
            out[i * 2 + 1] = HEX_CHARS[v & 0x0F];
        }
        return new String(out);
    }

    private static Map<String, Object> mapOf(String k1, Object v1, String k2, Object v2) {
        Map<String, Object> m = new LinkedHashMap<>(4);
        m.put(k1, v1);
        m.put(k2, v2);
        return m;
    }

    private static Map<String, Object> mapOf(String k1, Object v1, String k2, Object v2, String k3, Object v3) {
        Map<String, Object> m = new LinkedHashMap<>(6);
        m.put(k1, v1);
        m.put(k2, v2);
        m.put(k3, v3);
        return m;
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
