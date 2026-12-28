package com.craterfall.model;

import com.craterfall.model.GameEnums.*;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public final class GameModels {
    private GameModels() {}

    /**
     * Shared Jackson ObjectMapper configured identically for the Spring Boot backend
     * and Android runtime (offline + Bluetooth).
     */
    public static ObjectMapper createObjectMapper() {
        ObjectMapper mapper = new ObjectMapper();
        mapper.registerModule(new JavaTimeModule());
        mapper.setSerializationInclusion(JsonInclude.Include.NON_NULL);
        mapper.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
        mapper.configure(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS, false);
        return mapper;
    }

    public static class PlayerSession {
        public String playerId;
        public String nickname;
        public String sessionToken;
        public volatile String roomId;
        public volatile boolean connected;
        public volatile long lastSeenAt;

        public PlayerSession(String playerId, String nickname, String sessionToken) {
            this.playerId = playerId;
            this.nickname = nickname;
            this.sessionToken = sessionToken;
            this.roomId = null;
            this.connected = false;
            this.lastSeenAt = System.currentTimeMillis();
        }
    }

    public static final class SessionResponse {
        private final String playerId;
        private final String nickname;
        private final String sessionToken;

        @JsonCreator
        public SessionResponse(
                @JsonProperty("playerId") String playerId,
                @JsonProperty("nickname") String nickname,
                @JsonProperty("sessionToken") String sessionToken
        ) {
            this.playerId = playerId;
            this.nickname = nickname;
            this.sessionToken = sessionToken;
        }

        public String getPlayerId() { return playerId; }
        public String getNickname() { return nickname; }
        public String getSessionToken() { return sessionToken; }

        public String playerId() { return playerId; }
        public String nickname() { return nickname; }
        public String sessionToken() { return sessionToken; }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof SessionResponse)) return false;
            SessionResponse that = (SessionResponse) o;
            return Objects.equals(playerId, that.playerId)
                    && Objects.equals(nickname, that.nickname)
                    && Objects.equals(sessionToken, that.sessionToken);
        }

        @Override
        public int hashCode() {
            return Objects.hash(playerId, nickname, sessionToken);
        }

        @Override
        public String toString() {
            return "SessionResponse{playerId='" + playerId + "', nickname='" + nickname + "'}";
        }
    }

    public static class RoomPlayer {
        public String playerId;
        public String nickname;
        @JsonProperty("isBot")
        public boolean isBot;
        public AIDifficulty botDifficulty;
        public TeamId team;
        public boolean ready;
        public boolean connected;
        @JsonProperty("isHost")
        public boolean isHost;
        public String color;

        public RoomPlayer() {}

        public RoomPlayer copy() {
            RoomPlayer p = new RoomPlayer();
            p.playerId = this.playerId;
            p.nickname = this.nickname;
            p.isBot = this.isBot;
            p.botDifficulty = this.botDifficulty;
            p.team = this.team;
            p.ready = this.ready;
            p.connected = this.connected;
            p.isHost = this.isHost;
            p.color = this.color;
            return p;
        }
    }

    public static class RoomConfig {
        public String name;
        public RoomVisibility visibility;
        public GameMode mode;
        public MapPreset mapPreset;
        public int maxPlayers;
        public int turnSeconds;
        public AIDifficulty aiDifficulty;

        public RoomConfig() {}

        public RoomConfig copy() {
            RoomConfig c = new RoomConfig();
            c.name = this.name;
            c.visibility = this.visibility;
            c.mode = this.mode;
            c.mapPreset = this.mapPreset;
            c.maxPlayers = this.maxPlayers;
            c.turnSeconds = this.turnSeconds;
            c.aiDifficulty = this.aiDifficulty;
            return c;
        }
    }

    public static final class PublicRoomSummary {
        private final String roomId;
        private final String code;
        private final String name;
        private final GameMode mode;
        private final MapPreset mapPreset;
        private final RoomStatus status;
        private final int playerCount;
        private final int humanCount;
        private final int maxPlayers;
        private final String hostNickname;

        @JsonCreator
        public PublicRoomSummary(
                @JsonProperty("roomId") String roomId,
                @JsonProperty("code") String code,
                @JsonProperty("name") String name,
                @JsonProperty("mode") GameMode mode,
                @JsonProperty("mapPreset") MapPreset mapPreset,
                @JsonProperty("status") RoomStatus status,
                @JsonProperty("playerCount") int playerCount,
                @JsonProperty("humanCount") int humanCount,
                @JsonProperty("maxPlayers") int maxPlayers,
                @JsonProperty("hostNickname") String hostNickname
        ) {
            this.roomId = roomId;
            this.code = code;
            this.name = name;
            this.mode = mode;
            this.mapPreset = mapPreset;
            this.status = status;
            this.playerCount = playerCount;
            this.humanCount = humanCount;
            this.maxPlayers = maxPlayers;
            this.hostNickname = hostNickname;
        }

        public String getRoomId() { return roomId; }
        public String getCode() { return code; }
        public String getName() { return name; }
        public GameMode getMode() { return mode; }
        public MapPreset getMapPreset() { return mapPreset; }
        public RoomStatus getStatus() { return status; }
        public int getPlayerCount() { return playerCount; }
        public int getHumanCount() { return humanCount; }
        public int getMaxPlayers() { return maxPlayers; }
        public String getHostNickname() { return hostNickname; }

        public String roomId() { return roomId; }
        public String code() { return code; }
        public String name() { return name; }
        public GameMode mode() { return mode; }
        public MapPreset mapPreset() { return mapPreset; }
        public RoomStatus status() { return status; }
        public int playerCount() { return playerCount; }
        public int humanCount() { return humanCount; }
        public int maxPlayers() { return maxPlayers; }
        public String hostNickname() { return hostNickname; }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof PublicRoomSummary)) return false;
            PublicRoomSummary that = (PublicRoomSummary) o;
            return playerCount == that.playerCount
                    && humanCount == that.humanCount
                    && maxPlayers == that.maxPlayers
                    && Objects.equals(roomId, that.roomId)
                    && Objects.equals(code, that.code)
                    && Objects.equals(name, that.name)
                    && mode == that.mode
                    && mapPreset == that.mapPreset
                    && status == that.status
                    && Objects.equals(hostNickname, that.hostNickname);
        }

        @Override
        public int hashCode() {
            return Objects.hash(roomId, code, name, mode, mapPreset, status, playerCount, humanCount, maxPlayers, hostNickname);
        }
    }

    public static class UnitState {
        public String playerId;
        public String nickname;
        @JsonProperty("isBot")
        public boolean isBot;
        public TeamId team;
        public String color;
        public double x;
        public double y;
        public int hp;
        public int maxHp;
        public boolean alive;
        public int angle;
        public int power;
        public int fuel;
        public Map<WeaponId, Integer> ammo = new EnumMap<>(WeaponId.class);
        public WeaponId selectedWeapon;

        public UnitState() {}

        public UnitState copy() {
            UnitState u = new UnitState();
            u.playerId = this.playerId;
            u.nickname = this.nickname;
            u.isBot = this.isBot;
            u.team = this.team;
            u.color = this.color;
            u.x = this.x;
            u.y = this.y;
            u.hp = this.hp;
            u.maxHp = this.maxHp;
            u.alive = this.alive;
            u.angle = this.angle;
            u.power = this.power;
            u.fuel = this.fuel;
            u.ammo = this.ammo != null ? new EnumMap<>(this.ammo) : new EnumMap<>(WeaponId.class);
            u.selectedWeapon = this.selectedWeapon;
            return u;
        }
    }

    public static class ProjectileState {
        public String id;
        public String ownerId;
        public WeaponId weapon;
        public double x;
        public double y;
        public double vx;
        public double vy;
        @JsonProperty("isSubmunition")
        public boolean isSubmunition;
        public boolean hasSplit;
        public int drillRemaining;

        public ProjectileState() {}

        public ProjectileState copy() {
            ProjectileState p = new ProjectileState();
            p.id = this.id;
            p.ownerId = this.ownerId;
            p.weapon = this.weapon;
            p.x = this.x;
            p.y = this.y;
            p.vx = this.vx;
            p.vy = this.vy;
            p.isSubmunition = this.isSubmunition;
            p.hasSplit = this.hasSplit;
            p.drillRemaining = this.drillRemaining;
            return p;
        }
    }

    public static class MatchPlayerStats {
        public String playerId;
        public String nickname;
        public TeamId team;
        @JsonProperty("isBot")
        public boolean isBot;
        public int damageDealt;
        public int shotsFired;
        public int directHits;
        public int kills;
        public int terrainDestroyed;
        public boolean alive;
        public int hpRemaining;

        public MatchPlayerStats() {}

        public MatchPlayerStats copy() {
            MatchPlayerStats s = new MatchPlayerStats();
            s.playerId = this.playerId;
            s.nickname = this.nickname;
            s.team = this.team;
            s.isBot = this.isBot;
            s.damageDealt = this.damageDealt;
            s.shotsFired = this.shotsFired;
            s.directHits = this.directHits;
            s.kills = this.kills;
            s.terrainDestroyed = this.terrainDestroyed;
            s.alive = this.alive;
            s.hpRemaining = this.hpRemaining;
            return s;
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class MatchStateSnapshot {
        public String roomId;
        public int round;
        public int turnIndex;
        public String activePlayerId;
        public MatchPhase phase;
        public int turnTimeRemaining;
        public double wind;
        public List<UnitState> units;
        public List<ProjectileState> projectiles;
        public List<MatchPlayerStats> stats;
        public TeamId winnerTeam;
        public String winnerPlayerId;
        public String winnerLabel;
        public String terrainRle;

        public MatchStateSnapshot() {}
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class RoomSnapshot {
        public String roomId;
        public String code;
        public RoomConfig config;
        public RoomStatus status;
        public String hostId;
        public List<RoomPlayer> players;
        public MatchStateSnapshot match;

        public RoomSnapshot() {}
    }

    public static final class CraterEvent {
        private final int x;
        private final int y;
        private final int radius;

        @JsonCreator
        public CraterEvent(
                @JsonProperty("x") int x,
                @JsonProperty("y") int y,
                @JsonProperty("radius") int radius
        ) {
            this.x = x;
            this.y = y;
            this.radius = radius;
        }

        public int getX() { return x; }
        public int getY() { return y; }
        public int getRadius() { return radius; }

        public int x() { return x; }
        public int y() { return y; }
        public int radius() { return radius; }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof CraterEvent)) return false;
            CraterEvent that = (CraterEvent) o;
            return x == that.x && y == that.y && radius == that.radius;
        }

        @Override
        public int hashCode() {
            return Objects.hash(x, y, radius);
        }
    }

    public static final class ExplosionHit {
        private final String playerId;
        private final int damage;
        private final int newHp;
        private final boolean killed;
        private final double knockbackVx;
        private final double knockbackVy;

        @JsonCreator
        public ExplosionHit(
                @JsonProperty("playerId") String playerId,
                @JsonProperty("damage") int damage,
                @JsonProperty("newHp") int newHp,
                @JsonProperty("killed") boolean killed,
                @JsonProperty("knockbackVx") double knockbackVx,
                @JsonProperty("knockbackVy") double knockbackVy
        ) {
            this.playerId = playerId;
            this.damage = damage;
            this.newHp = newHp;
            this.killed = killed;
            this.knockbackVx = knockbackVx;
            this.knockbackVy = knockbackVy;
        }

        public String getPlayerId() { return playerId; }
        public int getDamage() { return damage; }
        public int getNewHp() { return newHp; }
        public boolean isKilled() { return killed; }
        public double getKnockbackVx() { return knockbackVx; }
        public double getKnockbackVy() { return knockbackVy; }

        public String playerId() { return playerId; }
        public int damage() { return damage; }
        public int newHp() { return newHp; }
        public boolean killed() { return killed; }
        public double knockbackVx() { return knockbackVx; }
        public double knockbackVy() { return knockbackVy; }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof ExplosionHit)) return false;
            ExplosionHit that = (ExplosionHit) o;
            return damage == that.damage
                    && newHp == that.newHp
                    && killed == that.killed
                    && Double.compare(that.knockbackVx, knockbackVx) == 0
                    && Double.compare(that.knockbackVy, knockbackVy) == 0
                    && Objects.equals(playerId, that.playerId);
        }

        @Override
        public int hashCode() {
            return Objects.hash(playerId, damage, newHp, killed, knockbackVx, knockbackVy);
        }
    }

    public static final class ExplosionEvent {
        private final int x;
        private final int y;
        private final int radius;
        private final WeaponId weapon;
        private final List<ExplosionHit> hits;

        @JsonCreator
        public ExplosionEvent(
                @JsonProperty("x") int x,
                @JsonProperty("y") int y,
                @JsonProperty("radius") int radius,
                @JsonProperty("weapon") WeaponId weapon,
                @JsonProperty("hits") List<ExplosionHit> hits
        ) {
            this.x = x;
            this.y = y;
            this.radius = radius;
            this.weapon = weapon;
            this.hits = hits != null
                    ? Collections.unmodifiableList(new ArrayList<>(hits))
                    : Collections.<ExplosionHit>emptyList();
        }

        public int getX() { return x; }
        public int getY() { return y; }
        public int getRadius() { return radius; }
        public WeaponId getWeapon() { return weapon; }
        public List<ExplosionHit> getHits() { return hits; }

        public int x() { return x; }
        public int y() { return y; }
        public int radius() { return radius; }
        public WeaponId weapon() { return weapon; }
        public List<ExplosionHit> hits() { return hits; }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof ExplosionEvent)) return false;
            ExplosionEvent that = (ExplosionEvent) o;
            return x == that.x
                    && y == that.y
                    && radius == that.radius
                    && weapon == that.weapon
                    && Objects.equals(hits, that.hits);
        }

        @Override
        public int hashCode() {
            return Objects.hash(x, y, radius, weapon, hits);
        }
    }
}
