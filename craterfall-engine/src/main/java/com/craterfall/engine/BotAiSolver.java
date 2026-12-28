package com.craterfall.engine;

import com.craterfall.model.GameEnums.*;
import com.craterfall.model.GameModels.UnitState;
import com.craterfall.model.WeaponSpec;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

public final class BotAiSolver {
    private BotAiSolver() {}

    public static final class AIDecision {
        private final int moveDirection;
        private final int moveSteps;
        private final int angle;
        private final int power;
        private final WeaponId weapon;

        public AIDecision(int moveDirection, int moveSteps, int angle, int power, WeaponId weapon) {
            this.moveDirection = moveDirection;
            this.moveSteps = moveSteps;
            this.angle = angle;
            this.power = power;
            this.weapon = weapon;
        }

        public int getMoveDirection() { return moveDirection; }
        public int getMoveSteps() { return moveSteps; }
        public int getAngle() { return angle; }
        public int getPower() { return power; }
        public WeaponId getWeapon() { return weapon; }

        public int moveDirection() { return moveDirection; }
        public int moveSteps() { return moveSteps; }
        public int angle() { return angle; }
        public int power() { return power; }
        public WeaponId weapon() { return weapon; }
    }

    public static AIDecision computeAIShot(
            UnitState bot,
            List<UnitState> units,
            DestructibleTerrain terrain,
            double wind,
            AIDifficulty difficulty
    ) {
        List<UnitState> enemies = new ArrayList<>();
        for (UnitState u : units) {
            if (u.alive && !u.playerId.equals(bot.playerId) && (bot.team == TeamId.NONE || u.team != bot.team)) {
                enemies.add(u);
            }
        }
        enemies.sort(Comparator.comparingDouble(u -> Math.hypot(u.x - bot.x, u.y - bot.y) + u.hp * 1.4));

        if (enemies.isEmpty()) {
            return new AIDecision(0, 0, 90, 50, WeaponId.SHELL);
        }

        UnitState target = enemies.get(0);
        ThreadLocalRandom rand = ThreadLocalRandom.current();

        WeaponId weapon = WeaponId.SHELL;
        if (difficulty != AIDifficulty.EASY) {
            if (getAmmo(bot, WeaponId.MORTAR) > 0 && rand.nextDouble() < 0.45) {
                weapon = WeaponId.MORTAR;
            } else if (getAmmo(bot, WeaponId.CLUSTER) > 0
                    && Math.hypot(target.x - bot.x, target.y - bot.y) > 160
                    && rand.nextDouble() < 0.4) {
                weapon = WeaponId.CLUSTER;
            } else if (getAmmo(bot, WeaponId.DRILL) > 0 && rand.nextDouble() < 0.25) {
                weapon = WeaponId.DRILL;
            }
        }

        boolean facingRight = target.x >= bot.x;
        int[] angleCandidates = facingRight
                ? new int[]{20, 28, 36, 44, 52, 60, 68, 76, 82}
                : new int[]{160, 152, 144, 136, 128, 120, 112, 104, 98};

        double bestScore = Double.POSITIVE_INFINITY;
        int bestAngle = facingRight ? 45 : 135;
        int bestPower = 60;

        for (int angle : angleCandidates) {
            for (int power = 25; power <= 98; power += 5) {
                UnitState dummy = bot.copy();
                dummy.angle = angle;
                dummy.power = power;
                PhysicsEngine.Point start = PhysicsEngine.spawnPointForBarrel(dummy);
                PhysicsEngine.Velocity vel = PhysicsEngine.launchVelocity(angle, power, weapon);

                double x = start.x();
                double y = start.y();
                double vx = vel.vx();
                double vy = vel.vy();
                int drillLeft = WeaponSpec.of(weapon).drillDepth();
                double minDistToTarget = Double.POSITIVE_INFINITY;
                boolean selfHazard = false;

                double dt = 0.025;
                for (int step = 0; step < 260; step++) {
                    vx += wind * dt;
                    vy += WeaponSpec.GRAVITY * dt;
                    x += vx * dt;
                    y += vy * dt;

                    if (x < -10 || x > WeaponSpec.WORLD_WIDTH + 10 || y > WeaponSpec.WORLD_HEIGHT + 10) {
                        break;
                    }

                    double dTarget = Math.hypot(x - target.x, y - target.y);
                    if (dTarget < minDistToTarget) minDistToTarget = dTarget;

                    if (dTarget <= WeaponSpec.UNIT_RADIUS + 3) {
                        minDistToTarget = 0;
                        break;
                    }

                    if (y >= 0 && terrain.isSolid(x, y)) {
                        if (drillLeft > 0) {
                            drillLeft--;
                        } else {
                            double dSelf = Math.hypot(x - bot.x, y - bot.y);
                            if (dSelf < WeaponSpec.of(weapon).blastRadius() + 16) {
                                selfHazard = true;
                            }
                            if (dTarget < minDistToTarget) minDistToTarget = dTarget;
                            break;
                        }
                    }
                }

                double score = minDistToTarget + (selfHazard ? 500.0 : 0.0);
                if (score < bestScore) {
                    bestScore = score;
                    bestAngle = angle;
                    bestPower = power;
                }
            }
        }

        double angleSpread = difficulty == AIDifficulty.EASY ? 11.0 : difficulty == AIDifficulty.MEDIUM ? 4.5 : 1.5;
        double powerSpread = difficulty == AIDifficulty.EASY ? 14.0 : difficulty == AIDifficulty.MEDIUM ? 6.0 : 2.0;

        int finalAngle = Math.max(5, Math.min(175, (int) Math.round(bestAngle + (rand.nextDouble() * 2 - 1) * angleSpread)));
        int finalPower = Math.max(15, Math.min(100, (int) Math.round(bestPower + (rand.nextDouble() * 2 - 1) * powerSpread)));

        boolean shouldMove = bestScore > 45.0 || rand.nextDouble() < 0.35;
        int moveDir = shouldMove ? (rand.nextBoolean() ? -1 : 1) : 0;
        int moveSteps = shouldMove ? 3 + rand.nextInt(6) : 0;

        return new AIDecision(moveDir, moveSteps, finalAngle, finalPower, weapon);
    }

    private static int getAmmo(UnitState unit, WeaponId weapon) {
        if (unit.ammo == null) return 0;
        Integer value = unit.ammo.get(weapon);
        return value != null ? value : 0;
    }
}
