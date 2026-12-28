package com.craterfall.engine;

import com.craterfall.model.GameEnums.WeaponId;
import com.craterfall.model.GameModels.*;
import com.craterfall.model.WeaponSpec;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

public final class PhysicsEngine {
    private PhysicsEngine() {}

    public static final class Velocity {
        private final double vx;
        private final double vy;

        public Velocity(double vx, double vy) {
            this.vx = vx;
            this.vy = vy;
        }

        public double getVx() { return vx; }
        public double getVy() { return vy; }

        public double vx() { return vx; }
        public double vy() { return vy; }
    }

    public static final class Point {
        private final double x;
        private final double y;

        public Point(double x, double y) {
            this.x = x;
            this.y = y;
        }

        public double getX() { return x; }
        public double getY() { return y; }

        public double x() { return x; }
        public double y() { return y; }
    }

    public static final class StepResult {
        private final List<CraterEvent> craters;
        private final List<ExplosionEvent> explosions;
        private final int terrainDestroyedTotal;

        public StepResult(List<CraterEvent> craters, List<ExplosionEvent> explosions, int terrainDestroyedTotal) {
            this.craters = craters;
            this.explosions = explosions;
            this.terrainDestroyedTotal = terrainDestroyedTotal;
        }

        public List<CraterEvent> getCraters() { return craters; }
        public List<ExplosionEvent> getExplosions() { return explosions; }
        public int getTerrainDestroyedTotal() { return terrainDestroyedTotal; }

        public List<CraterEvent> craters() { return craters; }
        public List<ExplosionEvent> explosions() { return explosions; }
        public int terrainDestroyedTotal() { return terrainDestroyedTotal; }
    }

    public static Velocity launchVelocity(int angleDeg, int power, WeaponId weapon) {
        double rad = Math.toRadians(angleDeg);
        WeaponSpec spec = WeaponSpec.of(weapon);
        double clampedPower = Math.max(10, Math.min(100, power));
        double speed = (110.0 + (clampedPower / 100.0) * 290.0) * spec.speedMultiplier();
        return new Velocity(Math.cos(rad) * speed, -Math.sin(rad) * speed);
    }

    public static Point spawnPointForBarrel(UnitState unit) {
        double rad = Math.toRadians(unit.angle);
        double dist = WeaponSpec.UNIT_RADIUS + 5.0;
        return new Point(unit.x + Math.cos(rad) * dist, unit.y - 3.0 - Math.sin(rad) * dist);
    }

    public static boolean moveUnitHorizontal(UnitState unit, int direction, DestructibleTerrain terrain, int stepPx) {
        if (!unit.alive || unit.fuel <= 0) return false;
        int actualStep = Math.min(stepPx, unit.fuel);
        double nextX = Math.max(
                WeaponSpec.UNIT_RADIUS + 2.0,
                Math.min(WeaponSpec.WORLD_WIDTH - WeaponSpec.UNIT_RADIUS - 2.0, unit.x + direction * actualStep)
        );
        if (Math.abs(nextX - unit.x) < 0.1) return false;

        int feetY = (int) Math.round(unit.y + WeaponSpec.UNIT_RADIUS);
        int foundY = -1;
        for (int dy = -7; dy <= 7; dy++) {
            int testY = feetY + dy;
            if (testY >= WeaponSpec.WORLD_HEIGHT - 8) {
                foundY = WeaponSpec.WORLD_HEIGHT - 8;
                break;
            }
            if (testY > 0 && terrain.isSolid(nextX, testY) && !terrain.isSolid(nextX, testY - 1)) {
                foundY = testY;
                break;
            }
        }

        if (foundY == -1) {
            if (terrain.isSolid(nextX, unit.y - 2)) {
                return false;
            }
            unit.x = nextX;
            unit.fuel = Math.max(0, unit.fuel - actualStep);
            settleUnitImmediate(unit, terrain);
            return true;
        }

        unit.x = nextX;
        unit.y = foundY - WeaponSpec.UNIT_RADIUS;
        unit.fuel = Math.max(0, unit.fuel - actualStep);
        return true;
    }

    public static int settleUnitImmediate(UnitState unit, DestructibleTerrain terrain) {
        if (!unit.alive) return 0;
        double startY = unit.y;
        double y = unit.y;
        while (y + WeaponSpec.UNIT_RADIUS < WeaponSpec.WORLD_HEIGHT - 8) {
            boolean footLeft = terrain.isSolid(unit.x - 3, y + WeaponSpec.UNIT_RADIUS + 1);
            boolean footCenter = terrain.isSolid(unit.x, y + WeaponSpec.UNIT_RADIUS + 1);
            boolean footRight = terrain.isSolid(unit.x + 3, y + WeaponSpec.UNIT_RADIUS + 1);
            if (footLeft || footCenter || footRight) {
                break;
            }
            y += 1.0;
        }
        unit.y = y;
        double dropDist = y - startY;
        if (dropDist > 42.0) {
            int fallDmg = Math.min(25, (int) Math.floor((dropDist - 42.0) / 3.0));
            unit.hp = Math.max(0, unit.hp - fallDmg);
            if (unit.hp <= 0) {
                unit.alive = false;
            }
            return fallDmg;
        }
        return 0;
    }

    public static StepResult stepProjectiles(
            List<ProjectileState> projectiles,
            List<UnitState> units,
            DestructibleTerrain terrain,
            double wind,
            double dt,
            Supplier<String> nextId
    ) {
        List<CraterEvent> craters = new ArrayList<>();
        List<ExplosionEvent> explosions = new ArrayList<>();
        List<ProjectileState> spawnedSubmunitions = new ArrayList<>();
        int terrainDestroyedTotal = 0;

        int substeps = 4;
        double subDt = dt / substeps;

        for (int i = projectiles.size() - 1; i >= 0; i--) {
            ProjectileState p = projectiles.get(i);
            boolean detonated = false;
            boolean outOfBounds = false;

            for (int s = 0; s < substeps; s++) {
                p.vx += wind * subDt;
                p.vy += WeaponSpec.GRAVITY * subDt;
                p.x += p.vx * subDt;
                p.y += p.vy * subDt;

                if (p.weapon == WeaponId.CLUSTER && !p.isSubmunition && !p.hasSplit && p.vy > 18.0) {
                    p.hasSplit = true;
                    double[] offsets = {-34.0, 0.0, 34.0};
                    for (double dvx : offsets) {
                        ProjectileState sub = new ProjectileState();
                        sub.id = nextId.get();
                        sub.ownerId = p.ownerId;
                        sub.weapon = WeaponId.CLUSTER;
                        sub.x = p.x;
                        sub.y = p.y;
                        sub.vx = p.vx + dvx;
                        sub.vy = p.vy - 10.0;
                        sub.isSubmunition = true;
                        sub.hasSplit = true;
                        sub.drillRemaining = 0;
                        spawnedSubmunitions.add(sub);
                    }
                    projectiles.remove(i);
                    detonated = false;
                    break;
                }

                if (p.x < -30 || p.x > WeaponSpec.WORLD_WIDTH + 30 || p.y > WeaponSpec.WORLD_HEIGHT + 20) {
                    outOfBounds = true;
                    break;
                }

                for (UnitState u : units) {
                    if (!u.alive) continue;
                    double dx = p.x - u.x;
                    double dy = p.y - u.y;
                    if (dx * dx + dy * dy <= (WeaponSpec.UNIT_RADIUS + 2) * (WeaponSpec.UNIT_RADIUS + 2)) {
                        detonated = true;
                        break;
                    }
                }
                if (detonated) break;

                if (p.y >= 0 && terrain.isSolid(p.x, p.y)) {
                    if (p.drillRemaining > 0) {
                        p.drillRemaining -= 1;
                        terrainDestroyedTotal += terrain.carveCrater(p.x, p.y, 4);
                        craters.add(new CraterEvent((int) Math.round(p.x), (int) Math.round(p.y), 4));
                    } else {
                        detonated = true;
                        break;
                    }
                }
            }

            if (outOfBounds) {
                projectiles.remove(i);
                continue;
            }

            if (detonated) {
                projectiles.remove(i);
                WeaponSpec spec = WeaponSpec.of(p.weapon);
                int destroyed = terrain.carveCrater(p.x, p.y, spec.blastRadius());
                terrainDestroyedTotal += destroyed;
                craters.add(new CraterEvent((int) Math.round(p.x), (int) Math.round(p.y), spec.blastRadius()));

                List<ExplosionHit> hits = new ArrayList<>();
                double splashRadius = spec.blastRadius() + WeaponSpec.UNIT_RADIUS + 6.0;
                for (UnitState u : units) {
                    if (!u.alive) continue;
                    double dx = u.x - p.x;
                    double dy = u.y - p.y;
                    double dist = Math.hypot(dx, dy);
                    if (dist <= splashRadius) {
                        double factor = Math.max(0.22, 1.0 - dist / (splashRadius + 4.0));
                        int damage = Math.max(4, (int) Math.round(spec.damage() * factor));
                        u.hp = Math.max(0, u.hp - damage);
                        boolean killed = u.hp <= 0;
                        if (killed) u.alive = false;

                        double nx = dist > 0.1 ? dx / dist : 0.0;
                        double ny = dist > 0.1 ? dy / dist : -1.0;
                        double knock = 18.0 * factor;
                        double pushX = Math.max(
                                WeaponSpec.UNIT_RADIUS + 2.0,
                                Math.min(WeaponSpec.WORLD_WIDTH - WeaponSpec.UNIT_RADIUS - 2.0, u.x + nx * knock * 0.45)
                        );
                        if (!terrain.isSolid(pushX, u.y - 2)) {
                            u.x = pushX;
                        }

                        hits.add(new ExplosionHit(u.playerId, damage, u.hp, killed, nx * knock, ny * knock));
                    }
                }

                explosions.add(new ExplosionEvent(
                        (int) Math.round(p.x),
                        (int) Math.round(p.y),
                        spec.blastRadius(),
                        p.weapon,
                        hits
                ));
            }
        }

        projectiles.addAll(spawnedSubmunitions);
        return new StepResult(craters, explosions, terrainDestroyedTotal);
    }
}
