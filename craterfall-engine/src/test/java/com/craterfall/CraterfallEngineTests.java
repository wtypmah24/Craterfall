package com.craterfall;

import static org.junit.jupiter.api.Assertions.*;

import com.craterfall.engine.BotAiSolver;
import com.craterfall.engine.ClientConnection;
import com.craterfall.engine.CraterfallRoomEngine;
import com.craterfall.engine.DestructibleTerrain;
import com.craterfall.engine.PhysicsEngine;
import com.craterfall.model.GameEnums.*;
import com.craterfall.model.GameModels;
import com.craterfall.model.GameModels.*;
import com.craterfall.model.WeaponSpec;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

class CraterfallEngineTests {

    private static final class RecordingConnection implements ClientConnection {
        final String id;
        final List<String> messages = Collections.synchronizedList(new ArrayList<>());
        volatile boolean open = true;

        RecordingConnection(String id) {
            this.id = id;
        }

        @Override public String getId() { return id; }
        @Override public boolean isOpen() { return open; }
        @Override public void sendText(String json) { messages.add(json); }
        @Override public void close() { open = false; }
    }

    @Test
    void noModelOrEventClassesAreJavaRecords() {
        Class<?>[] classes = {
            WeaponSpec.class,
            SessionResponse.class,
            PublicRoomSummary.class,
            CraterEvent.class,
            ExplosionHit.class,
            ExplosionEvent.class,
            PhysicsEngine.Velocity.class,
            PhysicsEngine.Point.class,
            PhysicsEngine.StepResult.class,
            BotAiSolver.AIDecision.class,
            RoomPlayer.class,
            RoomConfig.class,
            UnitState.class,
            ProjectileState.class,
            MatchPlayerStats.class,
            MatchStateSnapshot.class,
            RoomSnapshot.class
        };
        for (Class<?> cls : classes) {
            assertFalse(cls.isRecord(), cls.getName() + " must not be a Java record");
        }
    }

    @Test
    void createsSessionsAndSimulatesFullRoomLifecycleWithPhysicsAndCraters() throws Exception {
        ObjectMapper mapper = GameModels.createObjectMapper();
        CraterfallRoomEngine engine = new CraterfallRoomEngine(
                mapper, false, 33L, 0L, 60_000L, 60_000L, null);
        try {
            assertNull(engine.createSession("a"));
            SessionResponse hostSession = engine.createSession("  IronSight  ");
            SessionResponse guestSession = engine.createSession("SkyWolf");
            assertNotNull(hostSession);
            assertNotNull(guestSession);
            assertEquals("IronSight", hostSession.getNickname());
            assertEquals("IronSight", hostSession.nickname());

            RecordingConnection hostWs = new RecordingConnection("ws-host");
            RecordingConnection guestWs = new RecordingConnection("ws-guest");

            engine.handleTextMessage(hostWs, "{\"type\":\"auth\",\"sessionToken\":\"" + hostSession.getSessionToken() + "\"}");
            engine.handleTextMessage(guestWs, "{\"type\":\"auth\",\"sessionToken\":\"" + guestSession.getSessionToken() + "\"}");

            engine.handleTextMessage(hostWs, "{\"type\":\"create_room\",\"config\":{\"name\":\"Alpha\",\"visibility\":\"PUBLIC\",\"mode\":\"DUEL_1V1\",\"mapPreset\":\"ALPINE_RIDGE\",\"turnSeconds\":30}}");
            JsonNode hostJoined = findLastType(mapper, hostWs.messages, "room_joined");
            assertNotNull(hostJoined);
            String roomCode = hostJoined.get("room").get("code").asText();
            assertEquals(6, roomCode.length());

            List<PublicRoomSummary> publicRooms = engine.listPublicRooms();
            assertEquals(1, publicRooms.size());
            assertEquals(roomCode, publicRooms.get(0).getCode());

            engine.handleTextMessage(guestWs, "{\"type\":\"join_room\",\"codeOrId\":\"" + roomCode + "\"}");
            assertNotNull(findLastType(mapper, guestWs.messages, "room_joined"));
            engine.handleTextMessage(guestWs, "{\"type\":\"toggle_ready\"}");

            engine.handleTextMessage(hostWs, "{\"type\":\"start_match\"}");
            JsonNode started = findLastType(mapper, hostWs.messages, "match_started");
            assertNotNull(started);
            RoomSnapshot roomSnap = mapper.treeToValue(started.get("room"), RoomSnapshot.class);
            assertNotNull(roomSnap.match);
            assertNotNull(roomSnap.match.terrainRle);
            assertEquals(2, roomSnap.match.units.size());

            // Move, aim, select weapon, fire (arc guaranteed to hit terrain regardless of random wind)
            engine.handleTextMessage(hostWs, "{\"type\":\"game_move\",\"direction\":1}");
            engine.handleTextMessage(hostWs, "{\"type\":\"game_aim\",\"angle\":65,\"power\":40}");
            engine.handleTextMessage(hostWs, "{\"type\":\"game_weapon\",\"weapon\":\"MORTAR\"}");
            engine.handleTextMessage(hostWs, "{\"type\":\"game_fire\",\"angle\":65,\"power\":40,\"weapon\":\"MORTAR\"}");

            boolean sawCrater = false;
            boolean sawTurnChanged = false;
            for (int i = 0; i < 400; i++) {
                engine.tickOnce(0.033);
                if (findLastType(mapper, hostWs.messages, "terrain_crater") != null) {
                    sawCrater = true;
                }
                if (findLastType(mapper, hostWs.messages, "turn_changed") != null) {
                    sawTurnChanged = true;
                    break;
                }
            }
            assertTrue(sawCrater, "Expected projectile impact to emit terrain_crater");
            assertTrue(sawTurnChanged, "Expected turn to advance after settling");

            // Return to lobby and rematch
            engine.handleTextMessage(hostWs, "{\"type\":\"return_to_lobby\"}");
            assertEquals("LOBBY", findLastType(mapper, hostWs.messages, "room_updated").get("room").get("status").asText());

            engine.handleTextMessage(hostWs, "{\"type\":\"add_bot\",\"difficulty\":\"HARD\"}");
            // Still max 2 in duel 1v1, so room stays at 2 players
            engine.handleTextMessage(hostWs, "{\"type\":\"rematch\"}");
            assertNotNull(findLastType(mapper, hostWs.messages, "match_started"));
        } finally {
            engine.shutdown();
        }
    }

    @Test
    void botSolverAndSpecialWeaponsWork() {
        DestructibleTerrain terrain = DestructibleTerrain.generate(MapPreset.ALPINE_RIDGE, 100L);
        UnitState bot = new UnitState();
        bot.playerId = "bot-1";
        bot.nickname = "Bot";
        bot.isBot = true;
        bot.team = TeamId.BLUE;
        bot.x = 500;
        bot.y = terrain.findSurfaceY(500) - WeaponSpec.UNIT_RADIUS;
        bot.hp = 100;
        bot.maxHp = 100;
        bot.alive = true;
        bot.ammo.put(WeaponId.SHELL, -1);
        bot.ammo.put(WeaponId.CLUSTER, 2);

        UnitState enemy = new UnitState();
        enemy.playerId = "p-1";
        enemy.nickname = "Player";
        enemy.team = TeamId.RED;
        enemy.x = 140;
        enemy.y = terrain.findSurfaceY(140) - WeaponSpec.UNIT_RADIUS;
        enemy.hp = 100;
        enemy.maxHp = 100;
        enemy.alive = true;

        List<UnitState> units = new ArrayList<>();
        units.add(bot);
        units.add(enemy);

        BotAiSolver.AIDecision decision = BotAiSolver.computeAIShot(bot, units, terrain, 2.5, AIDifficulty.MEDIUM);
        assertTrue(decision.getAngle() >= 5 && decision.getAngle() <= 175);
        assertTrue(decision.getPower() >= 15 && decision.getPower() <= 100);

        // Cluster bomb split check
        ProjectileState cluster = new ProjectileState();
        cluster.id = "c-1";
        cluster.ownerId = "p-1";
        cluster.weapon = WeaponId.CLUSTER;
        cluster.x = 300;
        cluster.y = 60;
        cluster.vx = 40;
        cluster.vy = 25;
        List<ProjectileState> list = new ArrayList<>();
        list.add(cluster);
        int[] seq = {0};
        PhysicsEngine.stepProjectiles(list, units, terrain, 0, 0.033, () -> "sub-" + (++seq[0]));
        assertEquals(3, list.size(), "Cluster projectile should split into 3 submunitions");
    }

    @Test
    void jacksonRoundTripsAllDtosCleanly() throws Exception {
        ObjectMapper mapper = GameModels.createObjectMapper();
        SessionResponse session = new SessionResponse("p1", "Ace", "tok123");
        assertEquals(session, mapper.readValue(mapper.writeValueAsString(session), SessionResponse.class));

        PublicRoomSummary summary = new PublicRoomSummary(
                "r1", "ABC123", "Test Room", GameMode.DUEL_1V1, MapPreset.CANYON_ARCH,
                RoomStatus.LOBBY, 1, 1, 2, "Ace");
        assertEquals(summary, mapper.readValue(mapper.writeValueAsString(summary), PublicRoomSummary.class));

        CraterEvent crater = new CraterEvent(120, 200, 24);
        assertEquals(crater, mapper.readValue(mapper.writeValueAsString(crater), CraterEvent.class));

        List<ExplosionHit> hits = Collections.singletonList(new ExplosionHit("p2", 30, 70, false, 4.0, -5.0));
        ExplosionEvent explosion = new ExplosionEvent(120, 200, 24, WeaponId.SHELL, hits);
        assertEquals(explosion, mapper.readValue(mapper.writeValueAsString(explosion), ExplosionEvent.class));

        WeaponSpec spec = WeaponSpec.of(WeaponId.DRILL);
        assertEquals(spec, mapper.readValue(mapper.writeValueAsString(spec), WeaponSpec.class));
    }

    private static JsonNode findLastType(ObjectMapper mapper, List<String> messages, String type) throws Exception {
        JsonNode found = null;
        synchronized (messages) {
            for (String m : messages) {
                JsonNode node = mapper.readTree(m);
                if (type.equals(node.path("type").asText())) {
                    found = node;
                }
            }
        }
        return found;
    }
}
