import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  ArrowLeft,
  ArrowRight,
  Crosshair,
  Flame,
  LogOut,
  RotateCcw,
  Volume2,
  VolumeX,
  Wind,
} from 'lucide-react';
import { launchVelocity, spawnPointForBarrel } from '../../game-core/physics';
import { CELL_AIR, CELL_BEDROCK, CELL_ROCK, CELL_TOPSOIL, DestructibleTerrain } from '../../game-core/terrain';
import {
  CraterEvent,
  ExplosionEvent,
  GRAVITY,
  MAX_FUEL_PER_TURN,
  RoomSnapshot,
  WEAPONS,
  WORLD_HEIGHT,
  WORLD_WIDTH,
  WeaponId,
} from '../../game-shared/types';
import { soundFx } from '../audio/soundFx';
import { CraterBatchListener } from '../hooks/useGameSocket';

const CANVAS_W = 1280;
const CANVAS_H = 720;
const SCALE = 2; // 640 * 2 = 1280

interface Particle {
  x: number;
  y: number;
  vx: number;
  vy: number;
  life: number;
  maxLife: number;
  size: number;
  color: string;
  gravity: number;
}

interface FloatingText {
  x: number;
  y: number;
  text: string;
  color: string;
  life: number;
  maxLife: number;
}

interface WindMote {
  x: number;
  y: number;
  len: number;
  alpha: number;
}

interface GameArenaProps {
  room: RoomSnapshot;
  myPlayerId: string;
  registerTerrainListeners: (onFullTerrain: (rle: string) => void, onCraters: CraterBatchListener) => void;
  onMove: (direction: -1 | 1) => void;
  onAim: (angle: number, power: number) => void;
  onSelectWeapon: (weapon: WeaponId) => void;
  onFire: (angle: number, power: number, weapon: WeaponId) => void;
  onLeaveRoom: () => void;
  onRematch: () => void;
  onReturnToLobby: () => void;
}

export const GameArena: React.FC<GameArenaProps> = ({
  room,
  myPlayerId,
  registerTerrainListeners,
  onMove,
  onAim,
  onSelectWeapon,
  onFire,
  onLeaveRoom,
  onRematch,
  onReturnToLobby,
}) => {
  const match = room.match!;
  const canvasRef = useRef<HTMLCanvasElement | null>(null);
  const terrainCanvasRef = useRef<HTMLCanvasElement | null>(null);
  const terrainDataRef = useRef<DestructibleTerrain | null>(null);
  const particlesRef = useRef<Particle[]>([]);
  const floatingTextsRef = useRef<FloatingText[]>([]);
  const trailsRef = useRef<Map<string, Array<{ x: number; y: number }>>>(new Map());
  const shakeRef = useRef<number>(0);
  const windMotesRef = useRef<WindMote[]>(
    Array.from({ length: 28 }, () => ({
      x: Math.random() * WORLD_WIDTH,
      y: Math.random() * (WORLD_HEIGHT * 0.72),
      len: 4 + Math.random() * 8,
      alpha: 0.12 + Math.random() * 0.18,
    }))
  );

  const matchRef = useRef(match);
  matchRef.current = match;

  const myUnit = useMemo(() => match.units.find((u) => u.playerId === myPlayerId) ?? null, [match.units, myPlayerId]);
  const activeUnit = useMemo(
    () => match.units.find((u) => u.playerId === match.activePlayerId) ?? null,
    [match.units, match.activePlayerId]
  );

  const isMyTurn = match.phase === 'AIMING' && match.activePlayerId === myPlayerId && Boolean(myUnit?.alive);

  const [localAngle, setLocalAngle] = useState<number>(myUnit?.angle ?? 45);
  const [localPower, setLocalPower] = useState<number>(myUnit?.power ?? 55);
  const [muted, setMuted] = useState<boolean>(soundFx.muted);

  // Keep local aim synced when turn switches to us or reconnects
  useEffect(() => {
    if (myUnit) {
      setLocalAngle(myUnit.angle);
      setLocalPower(myUnit.power);
    }
  }, [match.activePlayerId, match.round, myUnit?.playerId]);

  const aimThrottleRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const emitAim = useCallback(
    (angle: number, power: number) => {
      setLocalAngle(angle);
      setLocalPower(power);
      if (aimThrottleRef.current) clearTimeout(aimThrottleRef.current);
      aimThrottleRef.current = setTimeout(() => {
        onAim(angle, power);
      }, 40);
    },
    [onAim]
  );

  const buildTerrainBuffer = useCallback((rle: string) => {
    const terrain = DestructibleTerrain.decodeRLE(rle);
    terrainDataRef.current = terrain;

    let offscreen = terrainCanvasRef.current;
    if (!offscreen) {
      offscreen = document.createElement('canvas');
      offscreen.width = WORLD_WIDTH;
      offscreen.height = WORLD_HEIGHT;
      terrainCanvasRef.current = offscreen;
    }

    const ctx = offscreen.getContext('2d');
    if (!ctx) return;
    const img = ctx.createImageData(WORLD_WIDTH, WORLD_HEIGHT);
    const data = img.data;

    for (let y = 0; y < WORLD_HEIGHT; y++) {
      for (let x = 0; x < WORLD_WIDTH; x++) {
        const cell = terrain.cells[y * WORLD_WIDTH + x];
        const px = (y * WORLD_WIDTH + x) * 4;
        if (cell === CELL_AIR) {
          data[px + 3] = 0;
        } else if (cell === CELL_TOPSOIL) {
          const grain = ((x * 13 + y * 7) & 3) * 4;
          data[px] = 62 + grain;
          data[px + 1] = 132 + grain;
          data[px + 2] = 76;
          data[px + 3] = 255;
        } else if (cell === CELL_ROCK) {
          const strata = Math.sin(y * 0.14 + Math.sin(x * 0.04) * 1.4) * 8;
          const speck = ((x * 31 + y * 17) & 7) - 3;
          data[px] = Math.max(20, Math.min(255, 68 + strata + speck));
          data[px + 1] = Math.max(20, Math.min(255, 79 + strata + speck));
          data[px + 2] = Math.max(20, Math.min(255, 96 + strata + speck));
          data[px + 3] = 255;
        } else if (cell === CELL_BEDROCK) {
          data[px] = 24;
          data[px + 1] = 33;
          data[px + 2] = 48;
          data[px + 3] = 255;
        }
      }
    }

    ctx.putImageData(img, 0, 0);
  }, []);

  const applyCratersToBuffer = useCallback((craters: CraterEvent[], explosions: ExplosionEvent[]) => {
    const offscreen = terrainCanvasRef.current;
    const terrain = terrainDataRef.current;
    if (offscreen && terrain) {
      const ctx = offscreen.getContext('2d');
      if (ctx) {
        for (const c of craters) {
          terrain.carveCrater(c.x, c.y, c.radius);
          ctx.save();
          ctx.globalCompositeOperation = 'destination-out';
          ctx.beginPath();
          ctx.arc(c.x, c.y, c.radius, 0, Math.PI * 2);
          ctx.fill();
          ctx.restore();

          // Scorch outline on surviving earth
          ctx.save();
          ctx.globalCompositeOperation = 'source-atop';
          ctx.strokeStyle = 'rgba(15, 23, 42, 0.72)';
          ctx.lineWidth = 2.5;
          ctx.beginPath();
          ctx.arc(c.x, c.y, c.radius + 1, 0, Math.PI * 2);
          ctx.stroke();
          ctx.restore();
        }
      }
    }

    for (const exp of explosions) {
      const prefersReduced =
        typeof window !== 'undefined' && window.matchMedia('(prefers-reduced-motion: reduce)').matches;
      if (!prefersReduced) {
        shakeRef.current = Math.min(8, shakeRef.current + exp.radius * 0.16);
      }

      const count = Math.min(40, Math.round(exp.radius * 1.1));
      for (let i = 0; i < count; i++) {
        const ang = Math.random() * Math.PI * 2;
        const spd = 25 + Math.random() * (exp.radius * 3.2);
        const isSmoke = i % 3 === 0;
        particlesRef.current.push({
          x: exp.x,
          y: exp.y,
          vx: Math.cos(ang) * spd,
          vy: Math.sin(ang) * spd - (isSmoke ? 25 : 10),
          life: 0,
          maxLife: isSmoke ? 0.55 + Math.random() * 0.35 : 0.28 + Math.random() * 0.28,
          size: isSmoke ? 3 + Math.random() * 4 : 1.5 + Math.random() * 2.5,
          color: isSmoke
            ? '#94A3B8'
            : i % 2 === 0
              ? '#F59E0B'
              : '#EF4444',
          gravity: isSmoke ? -18 : 110,
        });
      }

      for (const hit of exp.hits) {
        const target = matchRef.current.units.find((u) => u.playerId === hit.playerId);
        if (target) {
          floatingTextsRef.current.push({
            x: target.x,
            y: target.y - 16,
            text: hit.killed ? `-${hit.damage} KO` : `-${hit.damage}`,
            color: hit.killed ? '#FCA5A5' : '#FBBF24',
            life: 0,
            maxLife: 1.15,
          });
        }
      }
    }
  }, []);

  useEffect(() => {
    registerTerrainListeners(buildTerrainBuffer, applyCratersToBuffer);
  }, [registerTerrainListeners, buildTerrainBuffer, applyCratersToBuffer]);

  // Build/reset terrain buffer on initial mount, reconnect, or rematch
  useEffect(() => {
    if (match.terrainRle) {
      buildTerrainBuffer(match.terrainRle);
      particlesRef.current = [];
      floatingTextsRef.current = [];
      trailsRef.current.clear();
    }
  }, [match.terrainRle, buildTerrainBuffer]);

  // Keyboard controls
  useEffect(() => {
    const onKeyDown = (e: KeyboardEvent) => {
      if (!isMyTurn || !myUnit) return;
      const tag = (e.target as HTMLElement)?.tagName;
      if (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT') return;

      if (e.key === 'ArrowLeft' || e.key === 'a' || e.key === 'A') {
        e.preventDefault();
        onMove(-1);
      } else if (e.key === 'ArrowRight' || e.key === 'd' || e.key === 'D') {
        e.preventDefault();
        onMove(1);
      } else if (e.key === 'ArrowUp' || e.key === 'w' || e.key === 'W') {
        e.preventDefault();
        emitAim(Math.min(175, localAngle + 2), localPower);
      } else if (e.key === 'ArrowDown' || e.key === 's' || e.key === 'S') {
        e.preventDefault();
        emitAim(Math.max(5, localAngle - 2), localPower);
      } else if (e.key === 'q' || e.key === 'Q') {
        e.preventDefault();
        emitAim(localAngle, Math.max(10, localPower - 3));
      } else if (e.key === 'e' || e.key === 'E') {
        e.preventDefault();
        emitAim(localAngle, Math.min(100, localPower + 3));
      } else if (e.key === '1') {
        onSelectWeapon('SHELL');
      } else if (e.key === '2' && myUnit.ammo.MORTAR !== 0) {
        onSelectWeapon('MORTAR');
      } else if (e.key === '3' && myUnit.ammo.CLUSTER !== 0) {
        onSelectWeapon('CLUSTER');
      } else if (e.key === '4' && myUnit.ammo.DRILL !== 0) {
        onSelectWeapon('DRILL');
      } else if (e.key === ' ') {
        e.preventDefault();
        onFire(localAngle, localPower, myUnit.selectedWeapon);
      }
    };

    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [isMyTurn, myUnit, localAngle, localPower, onMove, emitAim, onSelectWeapon, onFire]);

  const isAimingCanvasRef = useRef<boolean>(false);
  const moveHoldTimerRef = useRef<ReturnType<typeof setInterval> | null>(null);

  const stopHoldMove = useCallback(() => {
    if (moveHoldTimerRef.current) {
      clearInterval(moveHoldTimerRef.current);
      moveHoldTimerRef.current = null;
    }
  }, []);

  const startHoldMove = useCallback(
    (direction: -1 | 1) => {
      if (!isMyTurn || !myUnit || myUnit.fuel <= 0) return;
      stopHoldMove();
      onMove(direction);
      moveHoldTimerRef.current = setInterval(() => {
        onMove(direction);
      }, 95);
    },
    [isMyTurn, myUnit, onMove, stopHoldMove]
  );

  useEffect(() => {
    if (!isMyTurn) {
      stopHoldMove();
    }
    return () => stopHoldMove();
  }, [isMyTurn, stopHoldMove]);

  useEffect(() => {
    return () => {
      if (aimThrottleRef.current) clearTimeout(aimThrottleRef.current);
    };
  }, []);

  // Direct canvas click/touch-drag-to-aim
  const updateAimFromPointer = (e: React.PointerEvent<HTMLCanvasElement>) => {
    if (!isMyTurn || !myUnit) return;
    const canvas = canvasRef.current;
    if (!canvas) return;
    const rect = canvas.getBoundingClientRect();
    const wx = ((e.clientX - rect.left) / rect.width) * WORLD_WIDTH;
    const wy = ((e.clientY - rect.top) / rect.height) * WORLD_HEIGHT;

    const dx = wx - myUnit.x;
    const dy = myUnit.y - 3 - wy;
    let deg = Math.round((Math.atan2(dy, dx) * 180) / Math.PI);
    if (deg < 0) deg = dx >= 0 ? 5 : 175;
    deg = Math.max(5, Math.min(175, deg));

    const dist = Math.hypot(dx, dy);
    const power = Math.max(15, Math.min(100, Math.round(dist * 0.65)));
    emitAim(deg, power);
  };

  const handleCanvasPointerDown = (e: React.PointerEvent<HTMLCanvasElement>) => {
    if (!isMyTurn || !myUnit) return;
    isAimingCanvasRef.current = true;
    try {
      e.currentTarget.setPointerCapture(e.pointerId);
    } catch {
      // ignore if unsupported
    }
    updateAimFromPointer(e);
  };

  const handleCanvasPointerMove = (e: React.PointerEvent<HTMLCanvasElement>) => {
    if (!isMyTurn || !myUnit) return;
    if (!isAimingCanvasRef.current && e.buttons !== 1) return;
    updateAimFromPointer(e);
  };

  const handleCanvasPointerEnd = (e: React.PointerEvent<HTMLCanvasElement>) => {
    isAimingCanvasRef.current = false;
    try {
      if (e.currentTarget.hasPointerCapture(e.pointerId)) {
        e.currentTarget.releasePointerCapture(e.pointerId);
      }
    } catch {
      // ignore
    }
  };

  // Main 60fps render loop
  useEffect(() => {
    let rafId = 0;
    let lastTime = performance.now();

    const render = (now: number) => {
      const dt = Math.min(0.05, (now - lastTime) / 1000);
      lastTime = now;

      const canvas = canvasRef.current;
      const ctx = canvas?.getContext('2d');
      if (!canvas || !ctx) {
        rafId = requestAnimationFrame(render);
        return;
      }

      const m = matchRef.current;

      // Update wind motes
      const windSpeed = m.wind * 3.5;
      for (const mote of windMotesRef.current) {
        mote.x += (windSpeed === 0 ? 2 : windSpeed) * dt;
        if (mote.x > WORLD_WIDTH + 10) mote.x = -10;
        if (mote.x < -10) mote.x = WORLD_WIDTH + 10;
      }

      // Update particles
      const parts = particlesRef.current;
      for (let i = parts.length - 1; i >= 0; i--) {
        const p = parts[i];
        p.life += dt;
        if (p.life >= p.maxLife) {
          parts.splice(i, 1);
          continue;
        }
        p.vy += p.gravity * dt;
        p.x += p.vx * dt;
        p.y += p.vy * dt;
      }

      // Update floating texts
      const texts = floatingTextsRef.current;
      for (let i = texts.length - 1; i >= 0; i--) {
        const t = texts[i];
        t.life += dt;
        t.y -= 16 * dt;
        if (t.life >= t.maxLife) {
          texts.splice(i, 1);
        }
      }

      // Screen shake decay
      let sx = 0;
      let sy = 0;
      if (shakeRef.current > 0.1) {
        sx = (Math.random() * 2 - 1) * shakeRef.current;
        sy = (Math.random() * 2 - 1) * shakeRef.current;
        shakeRef.current *= 0.85;
      } else {
        shakeRef.current = 0;
      }

      ctx.save();
      ctx.clearRect(0, 0, CANVAS_W, CANVAS_H);
      ctx.translate(sx * SCALE, sy * SCALE);

      // 1. Sky Gradient
      const sky = ctx.createLinearGradient(0, 0, 0, CANVAS_H);
      sky.addColorStop(0, '#091122');
      sky.addColorStop(0.65, '#13203A');
      sky.addColorStop(1, '#1E293B');
      ctx.fillStyle = sky;
      ctx.fillRect(0, 0, CANVAS_W, CANVAS_H);

      // 2. Parallax Distant Ridge Silhouettes
      ctx.fillStyle = '#0F192E';
      ctx.beginPath();
      ctx.moveTo(0, CANVAS_H);
      for (let x = 0; x <= CANVAS_W; x += 64) {
        const h = 440 + Math.sin(x * 0.005) * 55 + Math.cos(x * 0.013) * 28;
        ctx.lineTo(x, h);
      }
      ctx.lineTo(CANVAS_W, CANVAS_H);
      ctx.closePath();
      ctx.fill();

      // 3. Wind Drift Motes
      ctx.lineWidth = 1.5;
      for (const mote of windMotesRef.current) {
        ctx.strokeStyle = `rgba(148, 163, 184, ${mote.alpha})`;
        ctx.beginPath();
        ctx.moveTo(mote.x * SCALE, mote.y * SCALE);
        const dir = m.wind >= 0 ? 1 : -1;
        ctx.lineTo((mote.x + dir * mote.len) * SCALE, mote.y * SCALE);
        ctx.stroke();
      }

      // 4. Destructible Terrain Offscreen Buffer
      if (terrainCanvasRef.current) {
        ctx.imageSmoothingEnabled = false;
        ctx.drawImage(terrainCanvasRef.current, 0, 0, CANVAS_W, CANVAS_H);
        ctx.imageSmoothingEnabled = true;
      }

      // 5. Aiming Trajectory Sightline for Active Local Player
      const myLiveUnit = m.units.find((u) => u.playerId === myPlayerId);
      if (m.phase === 'AIMING' && m.activePlayerId === myPlayerId && myLiveUnit?.alive) {
        const previewUnit = { ...myLiveUnit, angle: localAngle, power: localPower };
        const start = spawnPointForBarrel(previewUnit);
        const { vx: initVx, vy: initVy } = launchVelocity(
          localAngle,
          localPower,
          myLiveUnit.selectedWeapon
        );
        let px = start.x;
        let py = start.y;
        let pvx = initVx;
        let pvy = initVy;
        const simDt = 0.045;

        for (let step = 0; step < 14; step++) {
          pvx += m.wind * simDt;
          pvy += GRAVITY * simDt;
          px += pvx * simDt;
          py += pvy * simDt;
          if (terrainDataRef.current?.isSolid(px, py)) break;

          const alpha = 0.85 - step * 0.055;
          ctx.fillStyle = `rgba(245, 158, 11, ${Math.max(0.15, alpha)})`;
          ctx.beginPath();
          ctx.arc(px * SCALE, py * SCALE, 3, 0, Math.PI * 2);
          ctx.fill();
        }
      }

      // 6. Units (Artillery Tanks)
      for (const u of m.units) {
        if (!u.alive) continue;
        const ux = u.x * SCALE;
        const uy = u.y * SCALE;
        const isActive = u.playerId === m.activePlayerId && m.phase !== 'ENDED';
        const displayAngle = u.playerId === myPlayerId && isActive ? localAngle : u.angle;
        const rad = (displayAngle * Math.PI) / 180;

        // Active Turn Ring
        if (isActive) {
          ctx.strokeStyle = 'rgba(245, 158, 11, 0.75)';
          ctx.lineWidth = 2;
          ctx.beginPath();
          ctx.arc(ux, uy, 24, 0, Math.PI * 2);
          ctx.stroke();
        }

        // Cannon Barrel
        ctx.save();
        ctx.strokeStyle = '#E2E8F0';
        ctx.lineWidth = 5;
        ctx.lineCap = 'round';
        ctx.beginPath();
        ctx.moveTo(ux, uy - 6);
        ctx.lineTo(ux + Math.cos(rad) * 24, uy - 6 - Math.sin(rad) * 24);
        ctx.stroke();
        ctx.restore();

        // Tank Turret Dome
        ctx.fillStyle = u.color;
        ctx.beginPath();
        ctx.arc(ux, uy - 4, 10, Math.PI, 0);
        ctx.fill();

        // Tank Hull & Treads
        ctx.fillStyle = '#1E293B';
        ctx.strokeStyle = u.color;
        ctx.lineWidth = 2;
        ctx.beginPath();
        ctx.roundRect(ux - 15, uy - 4, 30, 13, 5);
        ctx.fill();
        ctx.stroke();

        // Wheels
        ctx.fillStyle = '#94A3B8';
        for (const wxOffset of [-9, 0, 9]) {
          ctx.beginPath();
          ctx.arc(ux + wxOffset, uy + 11, 3, 0, Math.PI * 2);
          ctx.fill();
        }

        // Overhead Name + HP Bar
        const barW = 46;
        const barH = 5;
        const barX = ux - barW / 2;
        const barY = uy - 34;

        ctx.fillStyle = 'rgba(15, 23, 42, 0.85)';
        ctx.fillRect(barX - 1, barY - 1, barW + 2, barH + 2);
        const hpRatio = Math.max(0, Math.min(1, u.hp / u.maxHp));
        ctx.fillStyle = hpRatio > 0.5 ? '#10B981' : hpRatio > 0.25 ? '#F59E0B' : '#EF4444';
        ctx.fillRect(barX, barY, barW * hpRatio, barH);

        ctx.font = '600 12px "Plus Jakarta Sans", sans-serif';
        ctx.textAlign = 'center';
        ctx.fillStyle = '#F8FAFC';
        ctx.fillText(u.nickname, ux, barY - 6);
      }

      // 7. Projectiles & Tracer Trails
      const activeProjIds = new Set(m.projectiles.map((p) => p.id));
      for (const tid of trailsRef.current.keys()) {
        if (!activeProjIds.has(tid)) trailsRef.current.delete(tid);
      }

      for (const p of m.projectiles) {
        let trail = trailsRef.current.get(p.id);
        if (!trail) {
          trail = [];
          trailsRef.current.set(p.id, trail);
        }
        trail.push({ x: p.x, y: p.y });
        if (trail.length > 18) trail.shift();

        if (trail.length > 1) {
          ctx.strokeStyle =
            p.weapon === 'MORTAR'
              ? 'rgba(239, 68, 68, 0.65)'
              : p.weapon === 'CLUSTER'
                ? 'rgba(56, 189, 248, 0.65)'
                : p.weapon === 'DRILL'
                  ? 'rgba(168, 85, 247, 0.7)'
                  : 'rgba(245, 158, 11, 0.7)';
          ctx.lineWidth = p.weapon === 'MORTAR' ? 4 : 2.5;
          ctx.beginPath();
          trail.forEach((pt, idx) => {
            if (idx === 0) ctx.moveTo(pt.x * SCALE, pt.y * SCALE);
            else ctx.lineTo(pt.x * SCALE, pt.y * SCALE);
          });
          ctx.stroke();
        }

        ctx.fillStyle = '#FFFFFF';
        ctx.beginPath();
        ctx.arc(p.x * SCALE, p.y * SCALE, p.weapon === 'MORTAR' ? 5.5 : 4, 0, Math.PI * 2);
        ctx.fill();
      }

      // 8. Explosion Particles
      for (const p of parts) {
        const alpha = Math.max(0, 1 - p.life / p.maxLife);
        ctx.globalAlpha = alpha;
        ctx.fillStyle = p.color;
        ctx.beginPath();
        ctx.arc(p.x * SCALE, p.y * SCALE, p.size * SCALE, 0, Math.PI * 2);
        ctx.fill();
      }
      ctx.globalAlpha = 1;

      // 9. Floating Damage Text
      for (const t of texts) {
        const alpha = Math.max(0, 1 - t.life / t.maxLife);
        ctx.globalAlpha = alpha;
        ctx.font = '700 16px "JetBrains Mono", monospace';
        ctx.textAlign = 'center';
        ctx.fillStyle = t.color;
        ctx.fillText(t.text, t.x * SCALE, t.y * SCALE);
      }
      ctx.globalAlpha = 1;

      ctx.restore();
      rafId = requestAnimationFrame(render);
    };

    rafId = requestAnimationFrame(render);
    return () => cancelAnimationFrame(rafId);
  }, [myPlayerId, localAngle, localPower]);

  const toggleMute = () => {
    soundFx.muted = !muted;
    setMuted(!muted);
  };

  const windDir = match.wind > 0.2 ? 'Right' : match.wind < -0.2 ? 'Left' : 'Calm';
  const windMag = Math.abs(match.wind).toFixed(1);
  const fuelPct = myUnit ? Math.round((myUnit.fuel / MAX_FUEL_PER_TURN) * 100) : 0;

  return (
    <div className="min-h-screen bg-[#0B1120] text-slate-100 flex flex-col">
      {/* Unobtrusive Top Match HUD */}
      <header className="border-b border-slate-800 bg-[#0F172A] px-4 sm:px-6 py-2.5">
        <div className="max-w-7xl mx-auto flex flex-wrap items-center justify-between gap-4">
          {/* Active Turn Status */}
          <div className="flex items-center gap-4">
            <div className="flex items-center gap-2">
              <Crosshair className="w-4 h-4 text-amber-500" />
              <span className="font-[var(--font-display)] text-lg font-bold tracking-wide text-white">
                Craterfall
              </span>
            </div>
            <span className="text-slate-600" aria-hidden="true">
              |
            </span>
            <div className="flex items-center gap-2 text-sm">
              <span className="text-slate-400 tabular-nums">Round {match.round}</span>
              <span aria-hidden="true" className="text-slate-600">
                ·
              </span>
              {activeUnit && (
                <span className="font-semibold text-white">
                  {activeUnit.playerId === myPlayerId ? 'Your Turn' : `${activeUnit.nickname}'s Turn`}
                </span>
              )}
              <span aria-hidden="true" className="text-slate-600">
                ·
              </span>
              <span
                className={`font-mono tabular-nums font-semibold ${
                  match.turnTimeRemaining <= 7 ? 'text-red-400' : 'text-amber-400'
                }`}
              >
                {match.turnTimeRemaining}s
              </span>
            </div>
          </div>

          {/* Wind Gauge */}
          <div className="flex items-center gap-2 text-sm font-mono tabular-nums text-slate-200">
            <Wind className="w-4 h-4 text-sky-400" />
            <span>
              Wind: {windDir === 'Left' ? `← ${windMag}` : windDir === 'Right' ? `${windMag} →` : '0.0'} m/s
            </span>
          </div>

          {/* Room Actions */}
          <div className="flex items-center gap-3">
            {room.config.mode !== 'SOLO_VS_AI' && (
              <span className="text-xs font-mono text-slate-400 tabular-nums hidden sm:inline">
                Code: {room.code}
              </span>
            )}
            <button
              type="button"
              onClick={toggleMute}
              title={muted ? 'Unmute Sound' : 'Mute Sound'}
              className="p-2 rounded-lg border border-slate-700 hover:border-slate-500 text-slate-300 hover:text-white transition-colors cursor-pointer"
            >
              {muted ? <VolumeX className="w-4 h-4" /> : <Volume2 className="w-4 h-4" />}
            </button>
            <button
              type="button"
              onClick={onLeaveRoom}
              className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg border border-slate-700 hover:border-red-500/70 text-xs font-medium text-slate-300 hover:text-red-300 transition-colors cursor-pointer whitespace-nowrap"
            >
              <LogOut className="w-3.5 h-3.5" />
              Leave Match
            </button>
          </div>
        </div>
      </header>

      {/* Main Battlefield Viewport */}
      <main className="flex-1 flex flex-col items-center justify-center px-4 py-3 gap-3 max-w-7xl w-full mx-auto">
        <div className="relative w-full aspect-video max-h-[68vh] bg-[#091122] border border-slate-800 rounded-xl overflow-hidden shadow-2xl">
          <canvas
            ref={canvasRef}
            width={CANVAS_W}
            height={CANVAS_H}
            onPointerDown={handleCanvasPointerDown}
            onPointerMove={handleCanvasPointerMove}
            onPointerUp={handleCanvasPointerEnd}
            onPointerCancel={handleCanvasPointerEnd}
            className={`w-full h-full block touch-none select-none ${isMyTurn ? 'cursor-crosshair' : 'cursor-default'}`}
          />

          {/* Victory / Match Summary Overlay */}
          {match.phase === 'ENDED' && (
            <div className="absolute inset-0 bg-slate-950/85 backdrop-blur-sm flex items-center justify-center p-4">
              <div className="max-w-2xl w-full bg-[#131C31] border border-slate-700 rounded-xl p-6 sm:p-8 space-y-6">
                <div className="space-y-1 text-center">
                  <div className="text-xs font-medium text-amber-400">Match Complete</div>
                  <h2 className="font-[var(--font-display)] text-4xl font-bold text-white">
                    {match.winnerLabel ?? 'Battle Finished'}
                  </h2>
                </div>

                <div className="overflow-x-auto">
                  <table className="w-full text-left text-sm">
                    <thead>
                      <tr className="border-b border-slate-800 text-xs text-slate-400">
                        <th className="py-2 pr-3 font-medium">Combatant</th>
                        <th className="py-2 px-3 font-medium">Team</th>
                        <th className="py-2 px-3 font-medium text-right">Damage</th>
                        <th className="py-2 px-3 font-medium text-right">Hits/Shots</th>
                        <th className="py-2 px-3 font-medium text-right">Kills</th>
                        <th className="py-2 pl-3 font-medium text-right">HP Left</th>
                      </tr>
                    </thead>
                    <tbody className="divide-y divide-slate-800/70 tabular-nums">
                      {match.stats.map((st) => (
                        <tr key={st.playerId}>
                          <td className="py-2.5 pr-3 font-medium text-white">{st.nickname}</td>
                          <td className="py-2.5 px-3 text-slate-300">
                            {st.team === 'RED' ? 'Red' : st.team === 'BLUE' ? 'Blue' : 'FFA'}
                          </td>
                          <td className="py-2.5 px-3 text-right font-mono text-amber-400">
                            {st.damageDealt}
                          </td>
                          <td className="py-2.5 px-3 text-right font-mono text-slate-300">
                            {st.directHits}/{st.shotsFired}
                          </td>
                          <td className="py-2.5 px-3 text-right font-mono text-slate-300">
                            {st.kills}
                          </td>
                          <td className="py-2.5 pl-3 text-right font-mono text-slate-300">
                            {st.alive ? `${st.hpRemaining}` : 'KO'}
                          </td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>

                <div className="flex flex-wrap items-center justify-center gap-3 pt-2">
                  {(room.hostId === myPlayerId || room.config.mode === 'SOLO_VS_AI') && (
                    <button
                      type="button"
                      onClick={onRematch}
                      className="inline-flex items-center gap-2 px-5 py-2.5 rounded-lg bg-amber-500 hover:bg-amber-400 text-slate-950 font-semibold text-sm transition-colors cursor-pointer whitespace-nowrap"
                    >
                      <RotateCcw className="w-4 h-4" />
                      Play Again
                    </button>
                  )}
                  {room.config.mode !== 'SOLO_VS_AI' && room.hostId === myPlayerId && (
                    <button
                      type="button"
                      onClick={onReturnToLobby}
                      className="px-4 py-2.5 rounded-lg border border-slate-700 hover:border-slate-500 text-slate-200 font-medium text-sm transition-colors cursor-pointer whitespace-nowrap"
                    >
                      Return to Room Lobby
                    </button>
                  )}
                  <button
                    type="button"
                    onClick={onLeaveRoom}
                    className="px-4 py-2.5 rounded-lg border border-slate-700 hover:border-slate-500 text-slate-300 font-medium text-sm transition-colors cursor-pointer whitespace-nowrap"
                  >
                    Exit to Menu
                  </button>
                </div>
              </div>
            </div>
          )}
        </div>

        {/* Bottom Tactical Control Console */}
        <section className="w-full bg-[#131C31] border border-slate-800 rounded-xl px-4 py-3">
          {myUnit && myUnit.alive ? (
            <div className="grid grid-cols-1 lg:grid-cols-12 gap-4 items-center">
              {/* Weapon Arsenal */}
              <div className="lg:col-span-4 grid grid-cols-4 gap-1.5">
                {(Object.keys(WEAPONS) as WeaponId[]).map((wid, idx) => {
                  const spec = WEAPONS[wid];
                  const ammo = myUnit.ammo[wid];
                  const empty = ammo === 0;
                  const selected = myUnit.selectedWeapon === wid;
                  return (
                    <button
                      key={wid}
                      type="button"
                      disabled={!isMyTurn || empty}
                      onClick={() => onSelectWeapon(wid)}
                      title={`${spec.name}: ${spec.shortDesc}`}
                      className={`px-2 py-2 rounded-lg border text-left transition-colors ${
                        selected
                          ? 'bg-[#1D2B4A] border-amber-500 text-white'
                          : 'bg-[#0B1120] border-slate-800 text-slate-300 hover:border-slate-600'
                      } ${!isMyTurn || empty ? 'opacity-50 cursor-not-allowed' : 'cursor-pointer'}`}
                    >
                      <div className="flex items-center justify-between text-[11px] text-slate-400 font-mono">
                        <span>{idx + 1}</span>
                        <span className="tabular-nums">{ammo < 0 ? '∞' : `×${ammo}`}</span>
                      </div>
                      <div className="text-xs font-semibold truncate mt-0.5">
                        {spec.name.split(' ')[1] ?? spec.name}
                      </div>
                    </button>
                  );
                })}
              </div>

              {/* Movement, Angle & Power */}
              <div className="lg:col-span-6 grid grid-cols-1 sm:grid-cols-3 gap-4 items-center">
                {/* Movement & Fuel */}
                <div className="space-y-1.5">
                  <div className="flex items-center justify-between text-xs text-slate-400">
                    <span>Move Tank</span>
                    <span className="font-mono tabular-nums text-slate-300">Fuel {fuelPct}%</span>
                  </div>
                  <div className="flex items-center gap-2">
                    <button
                      type="button"
                      aria-label="Move Left"
                      disabled={!isMyTurn || myUnit.fuel <= 0}
                      onPointerDown={(e) => {
                        e.preventDefault();
                        startHoldMove(-1);
                      }}
                      onPointerUp={stopHoldMove}
                      onPointerLeave={stopHoldMove}
                      onPointerCancel={stopHoldMove}
                      onKeyDown={(e) => {
                        if (e.key === 'Enter' || e.key === ' ') {
                          e.preventDefault();
                          onMove(-1);
                        }
                      }}
                      className="flex-1 inline-flex items-center justify-center min-h-[40px] py-2 rounded-md bg-[#0B1120] border border-slate-700 active:border-amber-500 hover:border-slate-500 disabled:opacity-40 text-slate-200 touch-none select-none cursor-pointer disabled:cursor-not-allowed"
                    >
                      <ArrowLeft className="w-4 h-4" />
                    </button>
                    <button
                      type="button"
                      aria-label="Move Right"
                      disabled={!isMyTurn || myUnit.fuel <= 0}
                      onPointerDown={(e) => {
                        e.preventDefault();
                        startHoldMove(1);
                      }}
                      onPointerUp={stopHoldMove}
                      onPointerLeave={stopHoldMove}
                      onPointerCancel={stopHoldMove}
                      onKeyDown={(e) => {
                        if (e.key === 'Enter' || e.key === ' ') {
                          e.preventDefault();
                          onMove(1);
                        }
                      }}
                      className="flex-1 inline-flex items-center justify-center min-h-[40px] py-2 rounded-md bg-[#0B1120] border border-slate-700 active:border-amber-500 hover:border-slate-500 disabled:opacity-40 text-slate-200 touch-none select-none cursor-pointer disabled:cursor-not-allowed"
                    >
                      <ArrowRight className="w-4 h-4" />
                    </button>
                  </div>
                </div>

                {/* Angle */}
                <div className="space-y-1.5">
                  <div className="flex items-center justify-between text-xs text-slate-400">
                    <span>Angle</span>
                    <span className="font-mono tabular-nums text-amber-400">{localAngle}°</span>
                  </div>
                  <input
                    type="range"
                    min={5}
                    max={175}
                    value={localAngle}
                    disabled={!isMyTurn}
                    onChange={(e) => emitAim(Number(e.target.value), localPower)}
                    className="w-full accent-amber-500 cursor-pointer disabled:opacity-50"
                  />
                </div>

                {/* Power */}
                <div className="space-y-1.5">
                  <div className="flex items-center justify-between text-xs text-slate-400">
                    <span>Power</span>
                    <span className="font-mono tabular-nums text-amber-400">{localPower}%</span>
                  </div>
                  <input
                    type="range"
                    min={10}
                    max={100}
                    value={localPower}
                    disabled={!isMyTurn}
                    onChange={(e) => emitAim(localAngle, Number(e.target.value))}
                    className="w-full accent-amber-500 cursor-pointer disabled:opacity-50"
                  />
                </div>
              </div>

              {/* Fire Trigger */}
              <div className="lg:col-span-2 flex items-center justify-end">
                <button
                  type="button"
                  disabled={!isMyTurn}
                  onClick={() => onFire(localAngle, localPower, myUnit.selectedWeapon)}
                  className="w-full inline-flex items-center justify-center gap-2 py-3 px-5 rounded-lg bg-amber-500 hover:bg-amber-400 disabled:bg-slate-800 disabled:text-slate-500 text-slate-950 font-bold text-sm tracking-wide transition-colors cursor-pointer disabled:cursor-not-allowed whitespace-nowrap"
                >
                  <Flame className="w-4 h-4 fill-current" />
                  {isMyTurn
                    ? 'Fire Shot'
                    : match.phase === 'PROJECTILE_FLIGHT'
                      ? 'In Flight'
                      : 'Waiting Turn'}
                </button>
              </div>
            </div>
          ) : (
            <div className="py-1.5 text-center text-sm text-slate-400">
              {myUnit && !myUnit.alive
                ? 'Your tank was knocked out. Spectating remaining combatants.'
                : 'Spectating match.'}
            </div>
          )}
        </section>
      </main>
    </div>
  );
};
