package com.craterfall;

import static org.junit.jupiter.api.Assertions.*;

import com.craterfall.engine.BotAiSolver;
import com.craterfall.engine.DestructibleTerrain;
import com.craterfall.engine.PhysicsEngine;
import com.craterfall.model.GameEnums.*;
import com.craterfall.model.GameModels.SessionResponse;
import com.craterfall.model.GameModels.UnitState;
import com.craterfall.model.WeaponSpec;
import com.craterfall.service.GameService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.Test;

class GameServiceTests {

    @Test
    void createsTemporarySessionWithoutDatabase() {
        GameService service = new GameService(new ObjectMapper());
        try {
            assertNull(service.createSession("a"));
            SessionResponse session = service.createSession("  IronSight  ");
            assertNotNull(session);
            assertEquals("IronSight", session.nickname());
            assertNotNull(session.playerId());
            assertNotNull(session.sessionToken());
        } finally {
            service.shutdown();
        }
    }

    @Test
    void terrainGeneratesAndEncodesRle() {
        DestructibleTerrain terrain = DestructibleTerrain.generate(MapPreset.CANYON_ARCH, 42L);
        String rle = terrain.encodeRLE();
        assertNotNull(rle);
        assertFalse(rle.isEmpty());

        int destroyed = terrain.carveCrater(320, 220, 24);
        assertTrue(destroyed >= 0);
    }

    @Test
    void botSolverReturnsValidShotParameters() {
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

        UnitState enemy = new UnitState();
        enemy.playerId = "p-1";
        enemy.nickname = "Player";
        enemy.team = TeamId.RED;
        enemy.x = 140;
        enemy.y = terrain.findSurfaceY(140) - WeaponSpec.UNIT_RADIUS;
        enemy.hp = 100;
        enemy.maxHp = 100;
        enemy.alive = true;

        BotAiSolver.AIDecision decision = BotAiSolver.computeAIShot(
                bot, List.of(bot, enemy), terrain, 2.5, AIDifficulty.MEDIUM);
        assertTrue(decision.angle() >= 5 && decision.angle() <= 175);
        assertTrue(decision.power() >= 15 && decision.power() <= 100);
        assertNotNull(PhysicsEngine.launchVelocity(decision.angle(), decision.power(), decision.weapon()));
    }
}
