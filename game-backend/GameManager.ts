import crypto from 'crypto';
import type { WebSocket } from 'ws';
import { computeAIShot } from '../game-core/ai';
import {
  launchVelocity,
  moveUnitHorizontal,
  settleUnitImmediate,
  spawnPointForBarrel,
  stepProjectiles,
} from '../game-core/physics';
import { DestructibleTerrain } from '../game-core/terrain';
import {
  AIDifficulty,
  ClientMessage,
  CraterEvent,
  ExplosionEvent,
  GameMode,
  MAX_FUEL_PER_TURN,
  MapPreset,
  MatchPlayerStats,
  MatchStateSnapshot,
  PlayerSession,
  ProjectileState,
  PublicRoomSummary,
  RoomConfig,
  RoomPlayer,
  RoomSnapshot,
  RoomStatus,
  ServerMessage,
  TeamId,
  UnitState,
  WEAPONS,
  WORLD_WIDTH,
  WeaponId,
} from '../game-shared/types';

const RECONNECT_GRACE_MS = 90_000;
const CLEANUP_INTERVAL_MS = 15_000;
const PHYSICS_TICK_MS = 33;

const PLAYER_PALETTE = [
  '#EF4444', // Crimson
  '#38BDF8', // Sky
  '#F59E0B', // Amber
  '#10B981', // Emerald
  '#A78BFA', // Violet
  '#FB7185', // Rose
];

const TEAM_COLORS: Record<TeamId, string[]> = {
  RED: ['#EF4444', '#F97316', '#FB7185'],
  BLUE: ['#38BDF8', '#60A5FA', '#34D399'],
  NONE: PLAYER_PALETTE,
};

interface InternalMatch {
  round: number;
  turnIndex: number;
  activePlayerId: string;
  phase: 'AIMING' | 'PROJECTILE_FLIGHT' | 'SETTLING' | 'ENDED';
  turnTimeRemaining: number;
  wind: number;
  terrain: DestructibleTerrain;
  units: UnitState[];
  projectiles: ProjectileState[];
  statsMap: Map<string, MatchPlayerStats>;
  winnerTeam: TeamId | null;
  winnerPlayerId: string | null;
  winnerLabel: string | null;
  aiActionTimer: ReturnType<typeof setTimeout> | null;
  settleTicksRemaining: number;
  projectileCounter: number;
}

interface InternalRoom {
  roomId: string;
  code: string;
  config: RoomConfig;
  status: RoomStatus;
  hostId: string;
  players: RoomPlayer[];
  match: InternalMatch | null;
  createdAt: number;
  tickCounter: number;
}

export class GameManager {
  // In-memory data structures (no database)
  private readonly sessionsByToken = new Map<string, PlayerSession>();
  private readonly sessionsById = new Map<string, PlayerSession>();
  private readonly socketsByPlayerId = new Map<string, WebSocket>();
  private readonly playerIdBySocket = new Map<WebSocket, string>();
  private readonly roomsById = new Map<string, InternalRoom>();
  private readonly roomIdByCode = new Map<string, string>();

  private cleanupTimer: ReturnType<typeof setInterval>;
  private physicsTimer: ReturnType<typeof setInterval>;
  private lastPhysicsTime = Date.now();

  constructor() {
    this.cleanupTimer = setInterval(() => this.cleanupExpired(), CLEANUP_INTERVAL_MS);
    this.physicsTimer = setInterval(() => this.tickAllMatches(), PHYSICS_TICK_MS);
  }

  public dispose(): void {
    clearInterval(this.cleanupTimer);
    clearInterval(this.physicsTimer);
    for (const room of this.roomsById.values()) {
      if (room.match?.aiActionTimer) {
        clearTimeout(room.match.aiActionTimer);
      }
    }
  }

  public sanitizeNickname(raw: unknown): string | null {
    if (typeof raw !== 'string') return null;
    const cleaned = raw.replace(/[\u0000-\u001F\u007F]/g, '').replace(/\s+/g, ' ').trim();
    if (cleaned.length < 2 || cleaned.length > 20) return null;
    return cleaned;
  }

  public createSession(rawNickname: unknown): { playerId: string; nickname: string; sessionToken: string } | null {
    const nickname = this.sanitizeNickname(rawNickname);
    if (!nickname) return null;

    const playerId = crypto.randomUUID();
    const sessionToken = crypto.randomBytes(24).toString('hex');
    const session: PlayerSession = {
      playerId,
      nickname,
      sessionToken,
      roomId: null,
      connected: false,
      lastSeenAt: Date.now(),
    };

    this.sessionsByToken.set(sessionToken, session);
    this.sessionsById.set(playerId, session);
    return { playerId, nickname, sessionToken };
  }

  public listPublicRooms(): PublicRoomSummary[] {
    const list: PublicRoomSummary[] = [];
    for (const room of this.roomsById.values()) {
      if (room.config.visibility !== 'PUBLIC') continue;
      if (room.config.mode === 'SOLO_VS_AI') continue;
      const humanCount = room.players.filter((p) => !p.isBot).length;
      if (humanCount === 0) continue;
      const host = room.players.find((p) => p.playerId === room.hostId);
      list.push({
        roomId: room.roomId,
        code: room.code,
        name: room.config.name,
        mode: room.config.mode,
        mapPreset: room.config.mapPreset,
        status: room.status,
        playerCount: room.players.length,
        humanCount,
        maxPlayers: room.config.maxPlayers,
        hostNickname: host?.nickname ?? 'Host',
      });
    }
    return list;
  }

  public handleSocketClose(ws: WebSocket): void {
    const playerId = this.playerIdBySocket.get(ws);
    this.playerIdBySocket.delete(ws);
    if (!playerId) return;

    const currentWs = this.socketsByPlayerId.get(playerId);
    if (currentWs === ws) {
      this.socketsByPlayerId.delete(playerId);
    }

    const session = this.sessionsById.get(playerId);
    if (!session) return;

    session.connected = false;
    session.lastSeenAt = Date.now();

    if (session.roomId) {
      const room = this.roomsById.get(session.roomId);
      if (room) {
        const rp = room.players.find((p) => p.playerId === playerId);
        if (rp) {
          rp.connected = false;
          this.broadcastRoomUpdate(room);
        }
      }
    }
  }

  public handleMessage(ws: WebSocket, raw: string): void {
    let msg: ClientMessage;
    try {
      msg = JSON.parse(raw) as ClientMessage;
    } catch {
      this.send(ws, { type: 'error', message: 'Invalid message format.' });
      return;
    }

    if (!msg || typeof msg.type !== 'string') {
      this.send(ws, { type: 'error', message: 'Malformed message.' });
      return;
    }

    if (msg.type === 'auth') {
      this.handleAuth(ws, msg.sessionToken);
      return;
    }

    const playerId = this.playerIdBySocket.get(ws);
    if (!playerId) {
      this.send(ws, { type: 'error', message: 'Session not authenticated. Please enter a nickname first.' });
      return;
    }

    const session = this.sessionsById.get(playerId);
    if (!session) {
      this.send(ws, { type: 'error', message: 'Session expired. Please re-enter your nickname.' });
      return;
    }
    session.lastSeenAt = Date.now();

    switch (msg.type) {
      case 'list_rooms':
        this.send(ws, { type: 'public_rooms', rooms: this.listPublicRooms() });
        break;
      case 'create_room':
        this.handleCreateRoom(session, ws, msg.config ?? {});
        break;
      case 'create_solo':
        this.handleCreateSolo(session, ws, msg.mapPreset, msg.aiDifficulty, msg.enemyCount);
        break;
      case 'join_room':
        this.handleJoinRoom(session, ws, msg.codeOrId);
        break;
      case 'leave_room':
        this.handleLeaveRoom(session, ws);
        break;
      case 'toggle_ready':
        this.handleToggleReady(session, ws);
        break;
      case 'switch_team':
        this.handleSwitchTeam(session, ws, msg.team);
        break;
      case 'update_config':
        this.handleUpdateConfig(session, ws, msg.config ?? {});
        break;
      case 'add_bot':
        this.handleAddBot(session, ws, msg.difficulty);
        break;
      case 'remove_bot':
        this.handleRemoveBot(session, ws, msg.botId);
        break;
      case 'start_match':
        this.handleStartMatch(session, ws);
        break;
      case 'return_to_lobby':
        this.handleReturnToLobby(session, ws);
        break;
      case 'rematch':
        this.handleRematch(session, ws);
        break;
      case 'game_move':
        this.handleGameMove(session, msg.direction);
        break;
      case 'game_aim':
        this.handleGameAim(session, msg.angle, msg.power);
        break;
      case 'game_weapon':
        this.handleGameWeapon(session, msg.weapon);
        break;
      case 'game_fire':
        this.handleGameFire(session, msg.angle, msg.power, msg.weapon);
        break;
      default:
        this.send(ws, { type: 'error', message: 'Unknown action.' });
    }
  }

  private handleAuth(ws: WebSocket, sessionToken: unknown): void {
    if (typeof sessionToken !== 'string') {
      this.send(ws, { type: 'error', message: 'Missing session token.' });
      return;
    }

    const session = this.sessionsByToken.get(sessionToken);
    if (!session) {
      this.send(ws, { type: 'error', message: 'Session expired or invalid. Enter a nickname to continue.' });
      return;
    }

    // Replace previous socket if reconnecting
    const oldWs = this.socketsByPlayerId.get(session.playerId);
    if (oldWs && oldWs !== ws) {
      this.playerIdBySocket.delete(oldWs);
      try {
        oldWs.close();
      } catch {
        // ignore
      }
    }

    this.socketsByPlayerId.set(session.playerId, ws);
    this.playerIdBySocket.set(ws, session.playerId);
    session.connected = true;
    session.lastSeenAt = Date.now();

    let roomSnap: RoomSnapshot | null = null;
    if (session.roomId) {
      const room = this.roomsById.get(session.roomId);
      if (room) {
        const rp = room.players.find((p) => p.playerId === session.playerId);
        if (rp) {
          rp.connected = true;
          roomSnap = this.buildRoomSnapshot(room, true);
          this.broadcastRoomUpdate(room, session.playerId);
        } else {
          session.roomId = null;
        }
      } else {
        session.roomId = null;
      }
    }

    this.send(ws, {
      type: 'session_ready',
      playerId: session.playerId,
      nickname: session.nickname,
      room: roomSnap,
    });
    this.send(ws, { type: 'public_rooms', rooms: this.listPublicRooms() });
  }

  private generateRoomCode(): string {
    const chars = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789';
    for (let attempt = 0; attempt < 25; attempt++) {
      let code = '';
      for (let i = 0; i < 6; i++) {
        code += chars[Math.floor(Math.random() * chars.length)];
      }
      if (!this.roomIdByCode.has(code)) return code;
    }
    return crypto.randomBytes(3).toString('hex').toUpperCase();
  }

  private sanitizeRoomConfig(partial: Partial<RoomConfig>, fallbackName: string): RoomConfig {
    const validModes: GameMode[] = ['DUEL_1V1', 'TEAM_2V2', 'FFA', 'SOLO_VS_AI'];
    const validMaps: MapPreset[] = ['ALPINE_RIDGE', 'CANYON_ARCH', 'TWIN_PEAKS', 'SUNKEN_FORTRESS'];
    const validDiffs: AIDifficulty[] = ['EASY', 'MEDIUM', 'HARD'];

    const mode: GameMode = validModes.includes(partial.mode as GameMode) ? (partial.mode as GameMode) : 'DUEL_1V1';
    const mapPreset: MapPreset = validMaps.includes(partial.mapPreset as MapPreset)
      ? (partial.mapPreset as MapPreset)
      : 'ALPINE_RIDGE';
    const visibility = partial.visibility === 'PRIVATE' ? 'PRIVATE' : 'PUBLIC';
    const aiDifficulty: AIDifficulty = validDiffs.includes(partial.aiDifficulty as AIDifficulty)
      ? (partial.aiDifficulty as AIDifficulty)
      : 'MEDIUM';

    const defaultMax = mode === 'DUEL_1V1' ? 2 : mode === 'TEAM_2V2' ? 4 : 4;
    const rawMax = typeof partial.maxPlayers === 'number' ? Math.round(partial.maxPlayers) : defaultMax;
    const maxPlayers = mode === 'DUEL_1V1' ? 2 : Math.max(2, Math.min(6, rawMax));

    const rawTurn = typeof partial.turnSeconds === 'number' ? Math.round(partial.turnSeconds) : 30;
    const turnSeconds = Math.max(15, Math.min(60, rawTurn));

    const rawName = typeof partial.name === 'string' ? partial.name.replace(/[\u0000-\u001F\u007F]/g, '').trim() : '';
    const name = (rawName.length >= 2 ? rawName : fallbackName).slice(0, 32);

    return { name, visibility, mode, mapPreset, maxPlayers, turnSeconds, aiDifficulty };
  }

  private assignTeamForRoom(room: InternalRoom): TeamId {
    if (room.config.mode === 'FFA') return 'NONE';
    const redCount = room.players.filter((p) => p.team === 'RED').length;
    const blueCount = room.players.filter((p) => p.team === 'BLUE').length;
    return redCount <= blueCount ? 'RED' : 'BLUE';
  }

  private pickPlayerColor(room: InternalRoom, team: TeamId): string {
    const used = new Set(room.players.map((p) => p.color));
    const palette = TEAM_COLORS[team];
    for (const c of palette) {
      if (!used.has(c)) return c;
    }
    for (const c of PLAYER_PALETTE) {
      if (!used.has(c)) return c;
    }
    return palette[room.players.length % palette.length];
  }

  private handleCreateRoom(session: PlayerSession, ws: WebSocket, partialConfig: Partial<RoomConfig>): void {
    if (session.roomId) {
      this.removePlayerFromRoom(session.playerId, session.roomId);
    }

    const config = this.sanitizeRoomConfig(partialConfig, `${session.nickname}'s Room`);
    if (config.mode === 'SOLO_VS_AI') config.mode = 'DUEL_1V1';

    const roomId = crypto.randomUUID();
    const code = this.generateRoomCode();
    const team: TeamId = config.mode === 'FFA' ? 'NONE' : 'RED';

    const room: InternalRoom = {
      roomId,
      code,
      config,
      status: 'LOBBY',
      hostId: session.playerId,
      players: [
        {
          playerId: session.playerId,
          nickname: session.nickname,
          isBot: false,
          team,
          ready: true,
          connected: true,
          isHost: true,
          color: TEAM_COLORS[team][0],
        },
      ],
      match: null,
      createdAt: Date.now(),
      tickCounter: 0,
    };

    this.roomsById.set(roomId, room);
    this.roomIdByCode.set(code, roomId);
    session.roomId = roomId;

    this.send(ws, { type: 'room_joined', room: this.buildRoomSnapshot(room, true) });
    this.broadcastPublicRooms();
  }

  private handleCreateSolo(
    session: PlayerSession,
    ws: WebSocket,
    mapPreset: MapPreset,
    aiDifficulty: AIDifficulty,
    enemyCount: number
  ): void {
    if (session.roomId) {
      this.removePlayerFromRoom(session.playerId, session.roomId);
    }

    const count = Math.max(1, Math.min(3, Math.round(Number(enemyCount) || 1)));
    const config = this.sanitizeRoomConfig(
      {
        name: `Solo Skirmish`,
        visibility: 'PRIVATE',
        mode: 'SOLO_VS_AI',
        mapPreset,
        maxPlayers: count + 1,
        turnSeconds: 35,
        aiDifficulty,
      },
      'Solo Skirmish'
    );
    config.mode = 'SOLO_VS_AI';

    const roomId = crypto.randomUUID();
    const code = this.generateRoomCode();

    const players: RoomPlayer[] = [
      {
        playerId: session.playerId,
        nickname: session.nickname,
        isBot: false,
        team: 'RED',
        ready: true,
        connected: true,
        isHost: true,
        color: TEAM_COLORS.RED[0],
      },
    ];

    const botCallsigns = ['Vanguard AI', 'Bastion AI', 'Kestrel AI'];
    for (let i = 0; i < count; i++) {
      players.push({
        playerId: `bot-${crypto.randomUUID().slice(0, 8)}`,
        nickname: botCallsigns[i % botCallsigns.length],
        isBot: true,
        botDifficulty: config.aiDifficulty,
        team: 'BLUE',
        ready: true,
        connected: true,
        isHost: false,
        color: TEAM_COLORS.BLUE[i % TEAM_COLORS.BLUE.length],
      });
    }

    const room: InternalRoom = {
      roomId,
      code,
      config,
      status: 'LOBBY',
      hostId: session.playerId,
      players,
      match: null,
      createdAt: Date.now(),
      tickCounter: 0,
    };

    this.roomsById.set(roomId, room);
    this.roomIdByCode.set(code, roomId);
    session.roomId = roomId;

    this.startMatchInRoom(room);
  }

  private handleJoinRoom(session: PlayerSession, ws: WebSocket, rawCodeOrId: unknown): void {
    if (typeof rawCodeOrId !== 'string') {
      this.send(ws, { type: 'error', message: 'Enter a valid room code.' });
      return;
    }

    const key = rawCodeOrId.trim().toUpperCase();
    const targetRoomId = this.roomIdByCode.get(key) ?? rawCodeOrId.trim();
    const room = this.roomsById.get(targetRoomId);
    if (!room) {
      this.send(ws, { type: 'error', message: `No active room found for "${rawCodeOrId.trim()}".` });
      return;
    }

    // Rejoin if already in room
    const existing = room.players.find((p) => p.playerId === session.playerId);
    if (existing) {
      existing.connected = true;
      session.roomId = room.roomId;
      this.send(ws, { type: 'room_joined', room: this.buildRoomSnapshot(room, true) });
      this.broadcastRoomUpdate(room, session.playerId);
      return;
    }

    if (room.status !== 'LOBBY') {
      this.send(ws, { type: 'error', message: 'That match is already in progress.' });
      return;
    }

    if (room.players.length >= room.config.maxPlayers) {
      this.send(ws, { type: 'error', message: 'Room is full.' });
      return;
    }

    if (session.roomId && session.roomId !== room.roomId) {
      this.removePlayerFromRoom(session.playerId, session.roomId);
    }

    const team = this.assignTeamForRoom(room);
    room.players.push({
      playerId: session.playerId,
      nickname: session.nickname,
      isBot: false,
      team,
      ready: false,
      connected: true,
      isHost: false,
      color: this.pickPlayerColor(room, team),
    });
    session.roomId = room.roomId;

    this.send(ws, { type: 'room_joined', room: this.buildRoomSnapshot(room, true) });
    this.broadcastRoomUpdate(room, session.playerId);
    this.broadcastPublicRooms();
  }

  private handleLeaveRoom(session: PlayerSession, ws: WebSocket): void {
    if (!session.roomId) {
      this.send(ws, { type: 'room_left' });
      return;
    }
    this.removePlayerFromRoom(session.playerId, session.roomId);
    this.send(ws, { type: 'room_left' });
    this.send(ws, { type: 'public_rooms', rooms: this.listPublicRooms() });
  }

  private removePlayerFromRoom(playerId: string, roomId: string): void {
    const session = this.sessionsById.get(playerId);
    if (session && session.roomId === roomId) {
      session.roomId = null;
    }

    const room = this.roomsById.get(roomId);
    if (!room) return;

    room.players = room.players.filter((p) => p.playerId !== playerId);

    // If match is running, forfeit leaving player's unit
    if (room.match && room.status === 'PLAYING') {
      const unit = room.match.units.find((u) => u.playerId === playerId);
      if (unit && unit.alive) {
        unit.alive = false;
        unit.hp = 0;
        const stat = room.match.statsMap.get(playerId);
        if (stat) {
          stat.alive = false;
          stat.hpRemaining = 0;
        }
      }
      if (room.match.activePlayerId === playerId) {
        this.advanceTurn(room);
      }
      this.checkMatchVictory(room);
    }

    const remainingHumans = room.players.filter((p) => !p.isBot);
    if (remainingHumans.length === 0) {
      if (room.match?.aiActionTimer) {
        clearTimeout(room.match.aiActionTimer);
      }
      this.roomsById.delete(room.roomId);
      this.roomIdByCode.delete(room.code);
      this.broadcastPublicRooms();
      return;
    }

    if (room.hostId === playerId) {
      const nextHost = remainingHumans[0];
      room.hostId = nextHost.playerId;
      for (const p of room.players) {
        p.isHost = p.playerId === room.hostId;
      }
      nextHost.ready = true;
    }

    this.broadcastRoomUpdate(room);
    this.broadcastPublicRooms();
  }

  private handleToggleReady(session: PlayerSession, ws: WebSocket): void {
    const room = this.getPlayerRoom(session, ws);
    if (!room || room.status !== 'LOBBY') return;
    const player = room.players.find((p) => p.playerId === session.playerId);
    if (!player) return;
    player.ready = !player.ready;
    this.broadcastRoomUpdate(room);
  }

  private handleSwitchTeam(session: PlayerSession, ws: WebSocket, team: TeamId): void {
    const room = this.getPlayerRoom(session, ws);
    if (!room || room.status !== 'LOBBY') return;
    if (room.config.mode === 'FFA') return;
    if (team !== 'RED' && team !== 'BLUE') return;
    const player = room.players.find((p) => p.playerId === session.playerId);
    if (!player) return;
    player.team = team;
    player.color = this.pickPlayerColor(room, team);
    this.broadcastRoomUpdate(room);
  }

  private handleUpdateConfig(session: PlayerSession, ws: WebSocket, partial: Partial<RoomConfig>): void {
    const room = this.getPlayerRoom(session, ws);
    if (!room || room.status !== 'LOBBY') return;
    if (room.hostId !== session.playerId) {
      this.send(ws, { type: 'error', message: 'Only the room host can change match settings.' });
      return;
    }

    const updated = this.sanitizeRoomConfig({ ...room.config, ...partial }, room.config.name);
    if (updated.mode === 'SOLO_VS_AI') updated.mode = 'DUEL_1V1';
    if (updated.maxPlayers < room.players.length) {
      updated.maxPlayers = room.players.length;
    }

    const modeChanged = updated.mode !== room.config.mode;
    room.config = updated;

    if (modeChanged) {
      room.players.forEach((p, idx) => {
        if (updated.mode === 'FFA') {
          p.team = 'NONE';
          p.color = PLAYER_PALETTE[idx % PLAYER_PALETTE.length];
        } else {
          p.team = idx % 2 === 0 ? 'RED' : 'BLUE';
          p.color = this.pickPlayerColor(room, p.team);
        }
      });
    }

    this.broadcastRoomUpdate(room);
    this.broadcastPublicRooms();
  }

  private handleAddBot(session: PlayerSession, ws: WebSocket, difficulty?: AIDifficulty): void {
    const room = this.getPlayerRoom(session, ws);
    if (!room || room.status !== 'LOBBY') return;
    if (room.hostId !== session.playerId) {
      this.send(ws, { type: 'error', message: 'Only the host can add AI bots.' });
      return;
    }
    if (room.players.length >= room.config.maxPlayers) {
      this.send(ws, { type: 'error', message: 'Room is already at max capacity.' });
      return;
    }

    const diff: AIDifficulty =
      difficulty === 'EASY' || difficulty === 'HARD' || difficulty === 'MEDIUM'
        ? difficulty
        : room.config.aiDifficulty;

    const team = this.assignTeamForRoom(room);
    const botIndex = room.players.filter((p) => p.isBot).length + 1;
    room.players.push({
      playerId: `bot-${crypto.randomUUID().slice(0, 8)}`,
      nickname: `Bot ${botIndex} (${diff.charAt(0) + diff.slice(1).toLowerCase()})`,
      isBot: true,
      botDifficulty: diff,
      team,
      ready: true,
      connected: true,
      isHost: false,
      color: this.pickPlayerColor(room, team),
    });

    this.broadcastRoomUpdate(room);
    this.broadcastPublicRooms();
  }

  private handleRemoveBot(session: PlayerSession, ws: WebSocket, botId: string): void {
    const room = this.getPlayerRoom(session, ws);
    if (!room || room.status !== 'LOBBY') return;
    if (room.hostId !== session.playerId) return;
    room.players = room.players.filter((p) => !(p.isBot && p.playerId === botId));
    this.broadcastRoomUpdate(room);
    this.broadcastPublicRooms();
  }

  private handleStartMatch(session: PlayerSession, ws: WebSocket): void {
    const room = this.getPlayerRoom(session, ws);
    if (!room || room.status !== 'LOBBY') return;
    if (room.hostId !== session.playerId) {
      this.send(ws, { type: 'error', message: 'Only the room host can start the match.' });
      return;
    }
    if (room.players.length < 2) {
      this.send(ws, { type: 'error', message: 'Add another player or an AI bot before starting.' });
      return;
    }
    if (room.config.mode !== 'FFA') {
      const hasRed = room.players.some((p) => p.team === 'RED');
      const hasBlue = room.players.some((p) => p.team === 'BLUE');
      if (!hasRed || !hasBlue) {
        this.send(ws, { type: 'error', message: 'Each team needs at least one player.' });
        return;
      }
    }

    this.startMatchInRoom(room);
  }

  private handleReturnToLobby(session: PlayerSession, ws: WebSocket): void {
    const room = this.getPlayerRoom(session, ws);
    if (!room) return;
    if (room.hostId !== session.playerId) {
      this.send(ws, { type: 'error', message: 'Only the host can return the room to lobby.' });
      return;
    }
    if (room.match?.aiActionTimer) {
      clearTimeout(room.match.aiActionTimer);
    }
    room.status = 'LOBBY';
    room.match = null;
    for (const p of room.players) {
      p.ready = p.isHost || p.isBot;
    }
    this.broadcastRoomUpdate(room);
    this.broadcastPublicRooms();
  }

  private handleRematch(session: PlayerSession, ws: WebSocket): void {
    const room = this.getPlayerRoom(session, ws);
    if (!room) return;
    if (room.hostId !== session.playerId && room.config.mode !== 'SOLO_VS_AI') {
      this.send(ws, { type: 'error', message: 'Only the host can trigger a rematch.' });
      return;
    }
    this.startMatchInRoom(room);
  }

  private startMatchInRoom(room: InternalRoom): void {
    if (room.match?.aiActionTimer) {
      clearTimeout(room.match.aiActionTimer);
    }

    const terrain = DestructibleTerrain.generate(room.config.mapPreset, Date.now());
    const units: UnitState[] = [];
    const statsMap = new Map<string, MatchPlayerStats>();

    // Order spawns cleanly: RED on left half, BLUE on right half (or spread across map in FFA)
    const ordered = [...room.players];
    if (room.config.mode !== 'FFA') {
      const reds = ordered.filter((p) => p.team === 'RED');
      const blues = ordered.filter((p) => p.team === 'BLUE');
      const maxLen = Math.max(reds.length, blues.length);
      const interleaved: RoomPlayer[] = [];
      for (let i = 0; i < maxLen; i++) {
        if (reds[i]) interleaved.push(reds[i]);
        if (blues[i]) interleaved.push(blues[i]);
      }

      const redZoneStart = 70;
      const redZoneEnd = 240;
      const blueZoneStart = 400;
      const blueZoneEnd = 570;

      let rIdx = 0;
      let bIdx = 0;
      for (const p of interleaved) {
        let spawnX = WORLD_WIDTH / 2;
        if (p.team === 'RED') {
          spawnX =
            reds.length === 1
              ? 140
              : redZoneStart + ((redZoneEnd - redZoneStart) * rIdx) / Math.max(1, reds.length - 1);
          rIdx++;
        } else {
          spawnX =
            blues.length === 1
              ? 500
              : blueZoneStart + ((blueZoneEnd - blueZoneStart) * bIdx) / Math.max(1, blues.length - 1);
          bIdx++;
        }

        const surfaceY = terrain.findSurfaceY(spawnX);
        const unit: UnitState = {
          playerId: p.playerId,
          nickname: p.nickname,
          isBot: p.isBot,
          team: p.team,
          color: p.color,
          x: Math.round(spawnX),
          y: surfaceY - 8,
          hp: 100,
          maxHp: 100,
          alive: true,
          angle: p.team === 'RED' ? 45 : 135,
          power: 55,
          fuel: MAX_FUEL_PER_TURN,
          ammo: {
            SHELL: WEAPONS.SHELL.initialAmmo,
            MORTAR: WEAPONS.MORTAR.initialAmmo,
            CLUSTER: WEAPONS.CLUSTER.initialAmmo,
            DRILL: WEAPONS.DRILL.initialAmmo,
          },
          selectedWeapon: 'SHELL',
        };
        units.push(unit);
        statsMap.set(p.playerId, {
          playerId: p.playerId,
          nickname: p.nickname,
          team: p.team,
          isBot: p.isBot,
          damageDealt: 0,
          shotsFired: 0,
          directHits: 0,
          kills: 0,
          terrainDestroyed: 0,
          alive: true,
          hpRemaining: 100,
        });
      }
    } else {
      const margin = 75;
      const span = WORLD_WIDTH - margin * 2;
      ordered.forEach((p, idx) => {
        const spawnX = ordered.length === 1 ? WORLD_WIDTH / 2 : margin + (span * idx) / (ordered.length - 1);
        const surfaceY = terrain.findSurfaceY(spawnX);
        units.push({
          playerId: p.playerId,
          nickname: p.nickname,
          isBot: p.isBot,
          team: p.team,
          color: p.color,
          x: Math.round(spawnX),
          y: surfaceY - 8,
          hp: 100,
          maxHp: 100,
          alive: true,
          angle: spawnX < WORLD_WIDTH / 2 ? 45 : 135,
          power: 55,
          fuel: MAX_FUEL_PER_TURN,
          ammo: {
            SHELL: WEAPONS.SHELL.initialAmmo,
            MORTAR: WEAPONS.MORTAR.initialAmmo,
            CLUSTER: WEAPONS.CLUSTER.initialAmmo,
            DRILL: WEAPONS.DRILL.initialAmmo,
          },
          selectedWeapon: 'SHELL',
        });
        statsMap.set(p.playerId, {
          playerId: p.playerId,
          nickname: p.nickname,
          team: p.team,
          isBot: p.isBot,
          damageDealt: 0,
          shotsFired: 0,
          directHits: 0,
          kills: 0,
          terrainDestroyed: 0,
          alive: true,
          hpRemaining: 100,
        });
      });
    }

    const firstUnit = units[0];
    room.status = 'PLAYING';
    room.match = {
      round: 1,
      turnIndex: 0,
      activePlayerId: firstUnit.playerId,
      phase: 'AIMING',
      turnTimeRemaining: room.config.turnSeconds,
      wind: this.rollWind(),
      terrain,
      units,
      projectiles: [],
      statsMap,
      winnerTeam: null,
      winnerPlayerId: null,
      winnerLabel: null,
      aiActionTimer: null,
      settleTicksRemaining: 0,
      projectileCounter: 0,
    };

    const snap = this.buildRoomSnapshot(room, true);
    for (const p of room.players) {
      if (p.isBot) continue;
      const ws = this.socketsByPlayerId.get(p.playerId);
      if (ws) this.send(ws, { type: 'match_started', room: snap });
    }
    this.broadcastPublicRooms();
    this.scheduleBotTurnIfNeeded(room);
  }

  private rollWind(): number {
    return Math.round((Math.random() * 32 - 16) * 10) / 10;
  }

  private handleGameMove(session: PlayerSession, direction: -1 | 1): void {
    const room = this.roomsById.get(session.roomId ?? '');
    if (!room || room.status !== 'PLAYING' || !room.match) return;
    if (room.match.phase !== 'AIMING' || room.match.activePlayerId !== session.playerId) return;
    if (direction !== -1 && direction !== 1) return;

    const unit = room.match.units.find((u) => u.playerId === session.playerId);
    if (!unit) return;

    if (moveUnitHorizontal(unit, direction, room.match.terrain, 4)) {
      this.broadcastMatchTick(room);
    }
  }

  private handleGameAim(session: PlayerSession, angle: number, power: number): void {
    const room = this.roomsById.get(session.roomId ?? '');
    if (!room || room.status !== 'PLAYING' || !room.match) return;
    if (room.match.phase !== 'AIMING' || room.match.activePlayerId !== session.playerId) return;

    const unit = room.match.units.find((u) => u.playerId === session.playerId);
    if (!unit) return;

    if (typeof angle === 'number' && Number.isFinite(angle)) {
      unit.angle = Math.max(5, Math.min(175, Math.round(angle)));
    }
    if (typeof power === 'number' && Number.isFinite(power)) {
      unit.power = Math.max(10, Math.min(100, Math.round(power)));
    }
    this.broadcastMatchTick(room);
  }

  private handleGameWeapon(session: PlayerSession, weapon: WeaponId): void {
    const room = this.roomsById.get(session.roomId ?? '');
    if (!room || room.status !== 'PLAYING' || !room.match) return;
    if (room.match.phase !== 'AIMING' || room.match.activePlayerId !== session.playerId) return;
    if (!WEAPONS[weapon]) return;

    const unit = room.match.units.find((u) => u.playerId === session.playerId);
    if (!unit) return;
    if (unit.ammo[weapon] === 0) return;

    unit.selectedWeapon = weapon;
    this.broadcastMatchTick(room);
  }

  private handleGameFire(session: PlayerSession, angle: number, power: number, weapon: WeaponId): void {
    const room = this.roomsById.get(session.roomId ?? '');
    if (!room || room.status !== 'PLAYING' || !room.match) return;
    if (room.match.phase !== 'AIMING' || room.match.activePlayerId !== session.playerId) return;

    const unit = room.match.units.find((u) => u.playerId === session.playerId);
    if (!unit || !unit.alive) return;

    const safeAngle =
      typeof angle === 'number' && Number.isFinite(angle) ? Math.max(5, Math.min(175, Math.round(angle))) : unit.angle;
    const safePower =
      typeof power === 'number' && Number.isFinite(power) ? Math.max(10, Math.min(100, Math.round(power))) : unit.power;
    const chosenWeapon: WeaponId = WEAPONS[weapon] && unit.ammo[weapon] !== 0 ? weapon : 'SHELL';

    unit.angle = safeAngle;
    unit.power = safePower;
    unit.selectedWeapon = chosenWeapon;

    this.executeFire(room, unit, chosenWeapon);
  }

  private executeFire(room: InternalRoom, unit: UnitState, weapon: WeaponId): void {
    const match = room.match;
    if (!match) return;

    if (unit.ammo[weapon] > 0) {
      unit.ammo[weapon] -= 1;
    }

    const start = spawnPointForBarrel(unit);
    const { vx, vy } = launchVelocity(unit.angle, unit.power, weapon);

    match.projectileCounter += 1;
    const proj: ProjectileState = {
      id: `proj-${match.projectileCounter}`,
      ownerId: unit.playerId,
      weapon,
      x: start.x,
      y: start.y,
      vx,
      vy,
      isSubmunition: false,
      hasSplit: false,
      drillRemaining: WEAPONS[weapon].drillDepth,
    };

    const stat = match.statsMap.get(unit.playerId);
    if (stat) stat.shotsFired += 1;

    match.projectiles = [proj];
    match.phase = 'PROJECTILE_FLIGHT';
    this.broadcastMatchTick(room);
  }

  private scheduleBotTurnIfNeeded(room: InternalRoom): void {
    const match = room.match;
    if (!match || room.status !== 'PLAYING' || match.phase !== 'AIMING') return;

    const unit = match.units.find((u) => u.playerId === match.activePlayerId);
    const roomPlayer = room.players.find((p) => p.playerId === match.activePlayerId);
    if (!unit || !unit.alive || !unit.isBot) return;

    if (match.aiActionTimer) {
      clearTimeout(match.aiActionTimer);
    }

    const difficulty = roomPlayer?.botDifficulty ?? room.config.aiDifficulty;
    match.aiActionTimer = setTimeout(() => {
      match.aiActionTimer = null;
      if (room.status !== 'PLAYING' || !room.match || room.match.phase !== 'AIMING') return;
      if (room.match.activePlayerId !== unit.playerId || !unit.alive) return;

      const decision = computeAIShot(unit, room.match.units, room.match.terrain, room.match.wind, difficulty);
      if (decision.moveDirection !== 0 && decision.moveSteps > 0) {
        for (let i = 0; i < decision.moveSteps; i++) {
          moveUnitHorizontal(unit, decision.moveDirection, room.match.terrain, 3);
        }
      }

      unit.angle = decision.angle;
      unit.power = decision.power;
      unit.selectedWeapon = unit.ammo[decision.weapon] !== 0 ? decision.weapon : 'SHELL';
      this.broadcastMatchTick(room);

      setTimeout(() => {
        if (room.status !== 'PLAYING' || !room.match || room.match.phase !== 'AIMING') return;
        if (room.match.activePlayerId !== unit.playerId || !unit.alive) return;
        this.executeFire(room, unit, unit.selectedWeapon);
      }, 450);
    }, 850);
  }

  private tickAllMatches(): void {
    const now = Date.now();
    const dt = Math.min(0.05, Math.max(0.01, (now - this.lastPhysicsTime) / 1000));
    this.lastPhysicsTime = now;

    for (const room of this.roomsById.values()) {
      if (room.status !== 'PLAYING' || !room.match) continue;
      this.tickRoomMatch(room, dt);
    }
  }

  private tickRoomMatch(room: InternalRoom, dt: number): void {
    const match = room.match;
    if (!match) return;
    room.tickCounter += 1;

    if (match.phase === 'AIMING') {
      match.turnTimeRemaining = Math.max(0, match.turnTimeRemaining - dt);
      if (room.tickCounter % 10 === 0) {
        this.broadcastMatchTick(room);
      }
      if (match.turnTimeRemaining <= 0) {
        this.advanceTurn(room);
      }
      return;
    }

    if (match.phase === 'PROJECTILE_FLIGHT') {
      const result = stepProjectiles(
        match.projectiles,
        match.units,
        match.terrain,
        match.wind,
        dt,
        () => {
          match.projectileCounter += 1;
          return `proj-${match.projectileCounter}`;
        }
      );

      if (result.craters.length > 0 || result.explosions.length > 0) {
        this.applyCombatStats(match, result.explosions, result.terrainDestroyedTotal);
        this.broadcastRoomMessage(room, {
          type: 'terrain_crater',
          craters: result.craters,
          explosions: result.explosions,
        });
      }

      if (match.projectiles.length === 0) {
        // Settle units after craters
        for (const u of match.units) {
          if (!u.alive) continue;
          const fallDmg = settleUnitImmediate(u, match.terrain);
          const st = match.statsMap.get(u.playerId);
          if (st) {
            st.hpRemaining = u.hp;
            st.alive = u.alive;
          }
          if (fallDmg > 0) {
            // Fall damage reflected in unit state
          }
        }
        match.phase = 'SETTLING';
        match.settleTicksRemaining = 12; // ~400ms dramatic pause before next turn
      }

      this.broadcastMatchTick(room);
      return;
    }

    if (match.phase === 'SETTLING') {
      match.settleTicksRemaining -= 1;
      if (match.settleTicksRemaining <= 0) {
        if (!this.checkMatchVictory(room)) {
          this.advanceTurn(room);
        }
      }
    }
  }

  private applyCombatStats(
    match: InternalMatch,
    explosions: ExplosionEvent[],
    terrainDestroyedTotal: number
  ): void {
    const activeStat = match.statsMap.get(match.activePlayerId);
    if (activeStat) {
      activeStat.terrainDestroyed += terrainDestroyedTotal;
    }

    for (const exp of explosions) {
      if (exp.hits.length > 0 && activeStat) {
        const hitEnemy = exp.hits.some((h) => h.playerId !== match.activePlayerId);
        if (hitEnemy) activeStat.directHits += 1;
      }

      for (const hit of exp.hits) {
        const victimUnit = match.units.find((u) => u.playerId === hit.playerId);
        const victimStat = match.statsMap.get(hit.playerId);
        if (victimStat) {
          victimStat.hpRemaining = hit.newHp;
          victimStat.alive = !hit.killed;
        }
        if (activeStat && hit.playerId !== match.activePlayerId) {
          const attackerUnit = match.units.find((u) => u.playerId === match.activePlayerId);
          const sameTeam =
            attackerUnit &&
            victimUnit &&
            attackerUnit.team !== 'NONE' &&
            attackerUnit.team === victimUnit.team;
          if (!sameTeam) {
            activeStat.damageDealt += hit.damage;
            if (hit.killed) activeStat.kills += 1;
          }
        }
      }
    }
  }

  private checkMatchVictory(room: InternalRoom): boolean {
    const match = room.match;
    if (!match || match.phase === 'ENDED') return false;

    const living = match.units.filter((u) => u.alive);

    if (room.config.mode === 'FFA') {
      if (living.length <= 1) {
        const winner = living[0] ?? null;
        this.finishMatch(room, null, winner?.playerId ?? null, winner ? `${winner.nickname} Wins` : 'Draw');
        return true;
      }
      return false;
    }

    const redAlive = living.some((u) => u.team === 'RED');
    const blueAlive = living.some((u) => u.team === 'BLUE');

    if (!redAlive && !blueAlive) {
      this.finishMatch(room, null, null, 'Mutual Destruction — Draw');
      return true;
    }
    if (!blueAlive) {
      this.finishMatch(room, 'RED', null, 'Team Red Victory');
      return true;
    }
    if (!redAlive) {
      this.finishMatch(room, 'BLUE', null, 'Team Blue Victory');
      return true;
    }
    return false;
  }

  private finishMatch(
    room: InternalRoom,
    winnerTeam: TeamId | null,
    winnerPlayerId: string | null,
    winnerLabel: string
  ): void {
    const match = room.match;
    if (!match) return;
    if (match.aiActionTimer) {
      clearTimeout(match.aiActionTimer);
      match.aiActionTimer = null;
    }

    room.status = 'ENDED';
    match.phase = 'ENDED';
    match.winnerTeam = winnerTeam;
    match.winnerPlayerId = winnerPlayerId;
    match.winnerLabel = winnerLabel;

    const snap = this.buildMatchSnapshot(room, false);
    this.broadcastRoomMessage(room, { type: 'match_ended', match: snap });
    this.broadcastPublicRooms();
  }

  private advanceTurn(room: InternalRoom): void {
    const match = room.match;
    if (!match || match.phase === 'ENDED') return;

    const n = match.units.length;
    let nextIdx = match.turnIndex;
    let wrapped = false;

    for (let step = 1; step <= n; step++) {
      const candidateIdx = (match.turnIndex + step) % n;
      if (candidateIdx <= match.turnIndex) wrapped = true;
      if (match.units[candidateIdx].alive) {
        nextIdx = candidateIdx;
        break;
      }
    }

    if (wrapped) {
      match.round += 1;
    }

    match.turnIndex = nextIdx;
    const nextUnit = match.units[nextIdx];
    nextUnit.fuel = MAX_FUEL_PER_TURN;
    if (nextUnit.ammo[nextUnit.selectedWeapon] === 0) {
      nextUnit.selectedWeapon = 'SHELL';
    }

    match.activePlayerId = nextUnit.playerId;
    match.phase = 'AIMING';
    match.turnTimeRemaining = room.config.turnSeconds;
    match.wind = this.rollWind();

    this.broadcastRoomMessage(room, {
      type: 'turn_changed',
      activePlayerId: match.activePlayerId,
      round: match.round,
      wind: match.wind,
      turnTimeRemaining: match.turnTimeRemaining,
    });
    this.broadcastMatchTick(room);
    this.scheduleBotTurnIfNeeded(room);
  }

  private getPlayerRoom(session: PlayerSession, ws: WebSocket): InternalRoom | null {
    if (!session.roomId) {
      this.send(ws, { type: 'error', message: 'You are not currently in a room.' });
      return null;
    }
    const room = this.roomsById.get(session.roomId);
    if (!room) {
      session.roomId = null;
      this.send(ws, { type: 'room_left', reason: 'Room no longer exists.' });
      return null;
    }
    return room;
  }

  private buildMatchSnapshot(room: InternalRoom, includeTerrain: boolean): MatchStateSnapshot {
    const m = room.match!;
    return {
      roomId: room.roomId,
      round: m.round,
      turnIndex: m.turnIndex,
      activePlayerId: m.activePlayerId,
      phase: m.phase,
      turnTimeRemaining: Math.ceil(m.turnTimeRemaining),
      wind: m.wind,
      units: m.units.map((u) => ({ ...u, ammo: { ...u.ammo } })),
      projectiles: m.projectiles.map((p) => ({ ...p })),
      stats: Array.from(m.statsMap.values()).map((s) => ({ ...s })),
      winnerTeam: m.winnerTeam,
      winnerPlayerId: m.winnerPlayerId,
      winnerLabel: m.winnerLabel,
      ...(includeTerrain ? { terrainRle: m.terrain.encodeRLE() } : {}),
    };
  }

  private buildRoomSnapshot(room: InternalRoom, includeTerrain: boolean): RoomSnapshot {
    return {
      roomId: room.roomId,
      code: room.code,
      config: { ...room.config },
      status: room.status,
      hostId: room.hostId,
      players: room.players.map((p) => ({ ...p })),
      match: room.match ? this.buildMatchSnapshot(room, includeTerrain) : null,
    };
  }

  private broadcastRoomUpdate(room: InternalRoom, excludePlayerId?: string): void {
    const snap = this.buildRoomSnapshot(room, false);
    for (const p of room.players) {
      if (p.isBot || p.playerId === excludePlayerId) continue;
      const ws = this.socketsByPlayerId.get(p.playerId);
      if (ws) this.send(ws, { type: 'room_updated', room: snap });
    }
  }

  private broadcastMatchTick(room: InternalRoom): void {
    if (!room.match) return;
    const snap = this.buildMatchSnapshot(room, false);
    this.broadcastRoomMessage(room, { type: 'match_tick', match: snap });
  }

  private broadcastRoomMessage(room: InternalRoom, msg: ServerMessage): void {
    for (const p of room.players) {
      if (p.isBot) continue;
      const ws = this.socketsByPlayerId.get(p.playerId);
      if (ws) this.send(ws, msg);
    }
  }

  private broadcastPublicRooms(): void {
    const rooms = this.listPublicRooms();
    for (const [playerId, ws] of this.socketsByPlayerId.entries()) {
      const session = this.sessionsById.get(playerId);
      if (session && !session.roomId) {
        this.send(ws, { type: 'public_rooms', rooms });
      }
    }
  }

  private send(ws: WebSocket, msg: ServerMessage): void {
    if (ws.readyState === 1) {
      ws.send(JSON.stringify(msg));
    }
  }

  private cleanupExpired(): void {
    const now = Date.now();
    for (const [playerId, session] of this.sessionsById.entries()) {
      if (!session.connected && now - session.lastSeenAt > RECONNECT_GRACE_MS) {
        if (session.roomId) {
          this.removePlayerFromRoom(playerId, session.roomId);
        }
        this.sessionsById.delete(playerId);
        this.sessionsByToken.delete(session.sessionToken);
      }
    }

    for (const [roomId, room] of this.roomsById.entries()) {
      const hasHuman = room.players.some((p) => !p.isBot);
      if (!hasHuman) {
        if (room.match?.aiActionTimer) {
          clearTimeout(room.match.aiActionTimer);
        }
        this.roomsById.delete(roomId);
        this.roomIdByCode.delete(room.code);
      }
    }
  }
}
