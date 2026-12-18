import {
  CraterEvent,
  ExplosionEvent,
  GRAVITY,
  ProjectileState,
  UNIT_RADIUS,
  UnitState,
  WEAPONS,
  WORLD_HEIGHT,
  WORLD_WIDTH,
  WeaponId,
} from '../game-shared/types';
import { DestructibleTerrain } from './terrain';

export function launchVelocity(angleDeg: number, power: number, weapon: WeaponId): { vx: number; vy: number } {
  const rad = (angleDeg * Math.PI) / 180;
  const spec = WEAPONS[weapon];
  const speed = (110 + (Math.max(10, Math.min(100, power)) / 100) * 290) * spec.speedMultiplier;
  return {
    vx: Math.cos(rad) * speed,
    vy: -Math.sin(rad) * speed,
  };
}

export function spawnPointForBarrel(unit: UnitState): { x: number; y: number } {
  const rad = (unit.angle * Math.PI) / 180;
  const dist = UNIT_RADIUS + 5;
  return {
    x: unit.x + Math.cos(rad) * dist,
    y: unit.y - 3 - Math.sin(rad) * dist,
  };
}

export function moveUnitHorizontal(
  unit: UnitState,
  direction: -1 | 1,
  terrain: DestructibleTerrain,
  stepPx = 3
): boolean {
  if (!unit.alive || unit.fuel <= 0) return false;
  const actualStep = Math.min(stepPx, unit.fuel);
  const nextX = Math.max(UNIT_RADIUS + 2, Math.min(WORLD_WIDTH - UNIT_RADIUS - 2, unit.x + direction * actualStep));
  if (Math.abs(nextX - unit.x) < 0.1) return false;

  // Check if there is support or climbable slope up to 7 cells
  const feetY = Math.round(unit.y + UNIT_RADIUS);
  let foundY = -1;
  for (let dy = -7; dy <= 7; dy++) {
    const testY = feetY + dy;
    if (testY >= WORLD_HEIGHT - 8) {
      foundY = WORLD_HEIGHT - 8;
      break;
    }
    if (testY > 0 && terrain.isSolid(nextX, testY) && !terrain.isSolid(nextX, testY - 1)) {
      foundY = testY;
      break;
    }
  }

  // Allow stepping off cliffs smoothly; settling handles drop
  if (foundY === -1) {
    // Check if head/torso would hit a vertical wall
    if (terrain.isSolid(nextX, unit.y - 2)) {
      return false;
    }
    unit.x = nextX;
    unit.fuel = Math.max(0, unit.fuel - actualStep);
    settleUnitImmediate(unit, terrain);
    return true;
  }

  unit.x = nextX;
  unit.y = foundY - UNIT_RADIUS;
  unit.fuel = Math.max(0, unit.fuel - actualStep);
  return true;
}

export function settleUnitImmediate(unit: UnitState, terrain: DestructibleTerrain): number {
  if (!unit.alive) return 0;
  const startY = unit.y;
  let y = unit.y;
  while (y + UNIT_RADIUS < WORLD_HEIGHT - 8) {
    const footLeft = terrain.isSolid(unit.x - 3, y + UNIT_RADIUS + 1);
    const footCenter = terrain.isSolid(unit.x, y + UNIT_RADIUS + 1);
    const footRight = terrain.isSolid(unit.x + 3, y + UNIT_RADIUS + 1);
    if (footLeft || footCenter || footRight) {
      break;
    }
    y += 1;
  }
  unit.y = y;
  const dropDist = y - startY;
  if (dropDist > 42) {
    const fallDmg = Math.min(25, Math.floor((dropDist - 42) / 3));
    unit.hp = Math.max(0, unit.hp - fallDmg);
    if (unit.hp <= 0) {
      unit.alive = false;
    }
    return fallDmg;
  }
  return 0;
}

export interface StepProjectilesResult {
  craters: CraterEvent[];
  explosions: ExplosionEvent[];
  spawnedSubmunitions: ProjectileState[];
  terrainDestroyedTotal: number;
}

export function stepProjectiles(
  projectiles: ProjectileState[],
  units: UnitState[],
  terrain: DestructibleTerrain,
  wind: number,
  dt: number,
  nextId: () => string
): StepProjectilesResult {
  const craters: CraterEvent[] = [];
  const explosions: ExplosionEvent[] = [];
  const spawnedSubmunitions: ProjectileState[] = [];
  let terrainDestroyedTotal = 0;

  const substeps = 4;
  const subDt = dt / substeps;

  for (let i = projectiles.length - 1; i >= 0; i--) {
    const p = projectiles[i];
    let detonated = false;
    let outOfBounds = false;

    for (let s = 0; s < substeps; s++) {
      p.vx += wind * subDt;
      p.vy += GRAVITY * subDt;
      p.x += p.vx * subDt;
      p.y += p.vy * subDt;

      // Cluster split right after apex
      if (p.weapon === 'CLUSTER' && !p.isSubmunition && !p.hasSplit && p.vy > 18) {
        p.hasSplit = true;
        const offsets = [-34, 0, 34];
        for (const dvx of offsets) {
          spawnedSubmunitions.push({
            id: nextId(),
            ownerId: p.ownerId,
            weapon: 'CLUSTER',
            x: p.x,
            y: p.y,
            vx: p.vx + dvx,
            vy: p.vy - 10,
            isSubmunition: true,
            hasSplit: true,
            drillRemaining: 0,
          });
        }
        projectiles.splice(i, 1);
        detonated = false;
        break;
      }

      if (p.x < -30 || p.x > WORLD_WIDTH + 30 || p.y > WORLD_HEIGHT + 20) {
        outOfBounds = true;
        break;
      }

      // Check direct unit collision
      for (const u of units) {
        if (!u.alive) continue;
        const dx = p.x - u.x;
        const dy = p.y - u.y;
        if (dx * dx + dy * dy <= (UNIT_RADIUS + 2) * (UNIT_RADIUS + 2)) {
          detonated = true;
          break;
        }
      }
      if (detonated) break;

      // Check terrain collision
      if (p.y >= 0 && terrain.isSolid(p.x, p.y)) {
        if (p.drillRemaining > 0) {
          p.drillRemaining -= 1;
          terrainDestroyedTotal += terrain.carveCrater(p.x, p.y, 4);
          craters.push({ x: Math.round(p.x), y: Math.round(p.y), radius: 4 });
        } else {
          detonated = true;
          break;
        }
      }
    }

    if (outOfBounds) {
      projectiles.splice(i, 1);
      continue;
    }

    if (detonated) {
      projectiles.splice(i, 1);
      const spec = WEAPONS[p.weapon];
      const destroyed = terrain.carveCrater(p.x, p.y, spec.blastRadius);
      terrainDestroyedTotal += destroyed;
      craters.push({ x: Math.round(p.x), y: Math.round(p.y), radius: spec.blastRadius });

      const hits: ExplosionEvent['hits'] = [];
      const splashRadius = spec.blastRadius + UNIT_RADIUS + 6;
      for (const u of units) {
        if (!u.alive) continue;
        const dx = u.x - p.x;
        const dy = u.y - p.y;
        const dist = Math.hypot(dx, dy);
        if (dist <= splashRadius) {
          const factor = Math.max(0.22, 1 - dist / (splashRadius + 4));
          const damage = Math.max(4, Math.round(spec.damage * factor));
          u.hp = Math.max(0, u.hp - damage);
          const killed = u.hp <= 0;
          if (killed) u.alive = false;

          const nx = dist > 0.1 ? dx / dist : 0;
          const ny = dist > 0.1 ? dy / dist : -1;
          const knock = 18 * factor;
          // Nudge horizontally slightly if not blocked
          const pushX = Math.max(UNIT_RADIUS + 2, Math.min(WORLD_WIDTH - UNIT_RADIUS - 2, u.x + nx * knock * 0.45));
          if (!terrain.isSolid(pushX, u.y - 2)) {
            u.x = pushX;
          }

          hits.push({
            playerId: u.playerId,
            damage,
            newHp: u.hp,
            killed,
            knockbackVx: nx * knock,
            knockbackVy: ny * knock,
          });
        }
      }

      explosions.push({
        x: Math.round(p.x),
        y: Math.round(p.y),
        radius: spec.blastRadius,
        weapon: p.weapon,
        hits,
      });
    }
  }

  for (const sub of spawnedSubmunitions) {
    projectiles.push(sub);
  }

  return { craters, explosions, spawnedSubmunitions, terrainDestroyedTotal };
}
