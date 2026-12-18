import {
  AIDifficulty,
  GRAVITY,
  UNIT_RADIUS,
  UnitState,
  WEAPONS,
  WORLD_HEIGHT,
  WORLD_WIDTH,
  WeaponId,
} from '../game-shared/types';
import { launchVelocity, spawnPointForBarrel } from './physics';
import { DestructibleTerrain } from './terrain';

export interface AIDecision {
  moveDirection: -1 | 0 | 1;
  moveSteps: number;
  angle: number;
  power: number;
  weapon: WeaponId;
}

export function computeAIShot(
  bot: UnitState,
  units: UnitState[],
  terrain: DestructibleTerrain,
  wind: number,
  difficulty: AIDifficulty
): AIDecision {
  const enemies = units.filter((u) => {
    if (!u.alive || u.playerId === bot.playerId) return false;
    if (bot.team !== 'NONE' && u.team === bot.team) return false;
    return true;
  });

  if (enemies.length === 0) {
    return { moveDirection: 0, moveSteps: 0, angle: 90, power: 50, weapon: 'SHELL' };
  }

  // Target closest or lowest-HP enemy
  enemies.sort((a, b) => {
    const da = Math.hypot(a.x - bot.x, a.y - bot.y) + a.hp * 1.4;
    const db = Math.hypot(b.x - bot.x, b.y - bot.y) + b.hp * 1.4;
    return da - db;
  });
  const target = enemies[0];

  // Choose weapon tactically
  let weapon: WeaponId = 'SHELL';
  if (difficulty !== 'EASY') {
    if (bot.ammo.MORTAR > 0 && Math.random() < 0.45) {
      weapon = 'MORTAR';
    } else if (bot.ammo.CLUSTER > 0 && Math.hypot(target.x - bot.x, target.y - bot.y) > 160 && Math.random() < 0.4) {
      weapon = 'CLUSTER';
    } else if (bot.ammo.DRILL > 0 && Math.random() < 0.25) {
      weapon = 'DRILL';
    }
  }

  const facingRight = target.x >= bot.x;
  const angleCandidates = facingRight
    ? [20, 28, 36, 44, 52, 60, 68, 76, 82]
    : [160, 152, 144, 136, 128, 120, 112, 104, 98];

  let bestScore = Number.POSITIVE_INFINITY;
  let bestAngle = facingRight ? 45 : 135;
  let bestPower = 60;

  for (const angle of angleCandidates) {
    for (let power = 25; power <= 98; power += 5) {
      const dummyBot: UnitState = { ...bot, angle, power };
      const start = spawnPointForBarrel(dummyBot);
      const { vx: initVx, vy: initVy } = launchVelocity(angle, power, weapon);

      let x = start.x;
      let y = start.y;
      let vx = initVx;
      let vy = initVy;
      let drillLeft = WEAPONS[weapon].drillDepth;
      let minDistToTarget = Number.POSITIVE_INFINITY;
      let selfHazard = false;

      const dt = 0.025;
      for (let step = 0; step < 260; step++) {
        vx += wind * dt;
        vy += GRAVITY * dt;
        x += vx * dt;
        y += vy * dt;

        if (x < -10 || x > WORLD_WIDTH + 10 || y > WORLD_HEIGHT + 10) break;

        const dTarget = Math.hypot(x - target.x, y - target.y);
        if (dTarget < minDistToTarget) minDistToTarget = dTarget;

        // Impact check
        if (dTarget <= UNIT_RADIUS + 3) {
          minDistToTarget = 0;
          break;
        }

        if (y >= 0 && terrain.isSolid(x, y)) {
          if (drillLeft > 0) {
            drillLeft--;
          } else {
            const dSelf = Math.hypot(x - bot.x, y - bot.y);
            if (dSelf < WEAPONS[weapon].blastRadius + 16) {
              selfHazard = true;
            }
            const dImpact = Math.hypot(x - target.x, y - target.y);
            if (dImpact < minDistToTarget) minDistToTarget = dImpact;
            break;
          }
        }
      }

      const penalty = selfHazard ? 500 : 0;
      const score = minDistToTarget + penalty;
      if (score < bestScore) {
        bestScore = score;
        bestAngle = angle;
        bestPower = power;
      }
    }
  }

  // Apply difficulty dispersion
  const angleSpread = difficulty === 'EASY' ? 11 : difficulty === 'MEDIUM' ? 4.5 : 1.5;
  const powerSpread = difficulty === 'EASY' ? 14 : difficulty === 'MEDIUM' ? 6 : 2;

  const finalAngle = Math.max(5, Math.min(175, Math.round(bestAngle + (Math.random() * 2 - 1) * angleSpread)));
  const finalPower = Math.max(15, Math.min(100, Math.round(bestPower + (Math.random() * 2 - 1) * powerSpread)));

  // Occasional small tactical repositioning
  const shouldMove = bestScore > 45 || Math.random() < 0.35;
  const moveDir: -1 | 0 | 1 = shouldMove ? (Math.random() < 0.5 ? -1 : 1) : 0;
  const moveSteps = shouldMove ? Math.floor(3 + Math.random() * 6) : 0;

  return {
    moveDirection: moveDir,
    moveSteps,
    angle: finalAngle,
    power: finalPower,
    weapon,
  };
}
