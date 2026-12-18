package com.craterfall.model;

import com.craterfall.model.GameEnums.*;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

public final class GameModels {
    private GameModels() {}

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

    public record SessionResponse(String playerId, String nickname, String sessionToken) {}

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

    public record PublicRoomSummary(
            String roomId,
            String code,
            String name,
            GameMode mode,
            MapPreset mapPreset,
            RoomStatus status,
            int playerCount,
            int humanCount,
            int maxPlayers,
            String hostNickname
    ) {}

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
            u.ammo = new EnumMap<>(this.ammo);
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
    }

    public record CraterEvent(int x, int y, int radius) {}

    public record ExplosionHit(
            String playerId,
            int damage,
            int newHp,
            boolean killed,
            double knockbackVx,
            double knockbackVy
    ) {}

    public record ExplosionEvent(
            int x,
            int y,
            int radius,
            WeaponId weapon,
            List<ExplosionHit> hits
    ) {}
}
