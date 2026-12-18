export const WORLD_WIDTH = 640;
export const WORLD_HEIGHT = 360;
export const MAX_FUEL_PER_TURN = 90;
export const GRAVITY = 155;
export const UNIT_RADIUS = 8;

export type RoomVisibility = 'PUBLIC' | 'PRIVATE';
export type GameMode = 'DUEL_1V1' | 'TEAM_2V2' | 'FFA' | 'SOLO_VS_AI';
export type MapPreset = 'ALPINE_RIDGE' | 'CANYON_ARCH' | 'TWIN_PEAKS' | 'SUNKEN_FORTRESS';
export type AIDifficulty = 'EASY' | 'MEDIUM' | 'HARD';
export type TeamId = 'RED' | 'BLUE' | 'NONE';
export type RoomStatus = 'LOBBY' | 'PLAYING' | 'ENDED';
export type WeaponId = 'SHELL' | 'MORTAR' | 'CLUSTER' | 'DRILL';

export interface WeaponSpec {
  id: WeaponId;
  name: string;
  shortDesc: string;
  damage: number;
  blastRadius: number;
  speedMultiplier: number;
  initialAmmo: number; // -1 = unlimited
  clusterCount: number;
  drillDepth: number;
}

export const WEAPONS: Record<WeaponId, WeaponSpec> = {
  SHELL: {
    id: 'SHELL',
    name: 'Standard Shell',
    shortDesc: 'Balanced blast, unlimited',
    damage: 32,
    blastRadius: 22,
    speedMultiplier: 1.0,
    initialAmmo: -1,
    clusterCount: 1,
    drillDepth: 0,
  },
  MORTAR: {
    id: 'MORTAR',
    name: 'Heavy Mortar',
    shortDesc: 'Wide crater & high damage',
    damage: 48,
    blastRadius: 36,
    speedMultiplier: 0.88,
    initialAmmo: 2,
    clusterCount: 1,
    drillDepth: 0,
  },
  CLUSTER: {
    id: 'CLUSTER',
    name: 'Cluster Bomb',
    shortDesc: 'Splits into 3 airburst shells',
    damage: 20,
    blastRadius: 16,
    speedMultiplier: 0.96,
    initialAmmo: 2,
    clusterCount: 3,
    drillDepth: 0,
  },
  DRILL: {
    id: 'DRILL',
    name: 'Bunker Buster',
    shortDesc: 'Burrows through cover',
    damage: 40,
    blastRadius: 24,
    speedMultiplier: 1.04,
    initialAmmo: 2,
    clusterCount: 1,
    drillDepth: 11,
  },
};

export interface PlayerSession {
  playerId: string;
  nickname: string;
  sessionToken: string;
  roomId: string | null;
  connected: boolean;
  lastSeenAt: number;
}

export interface RoomPlayer {
  playerId: string;
  nickname: string;
  isBot: boolean;
  botDifficulty?: AIDifficulty;
  team: TeamId;
  ready: boolean;
  connected: boolean;
  isHost: boolean;
  color: string;
}

export interface RoomConfig {
  name: string;
  visibility: RoomVisibility;
  mode: GameMode;
  mapPreset: MapPreset;
  maxPlayers: number;
  turnSeconds: number;
  aiDifficulty: AIDifficulty;
}

export interface PublicRoomSummary {
  roomId: string;
  code: string;
  name: string;
  mode: GameMode;
  mapPreset: MapPreset;
  status: RoomStatus;
  playerCount: number;
  humanCount: number;
  maxPlayers: number;
  hostNickname: string;
}

export interface UnitState {
  playerId: string;
  nickname: string;
  isBot: boolean;
  team: TeamId;
  color: string;
  x: number;
  y: number;
  hp: number;
  maxHp: number;
  alive: boolean;
  angle: number; // 0..180 degrees (0 = right, 90 = up, 180 = left)
  power: number; // 10..100
  fuel: number;
  ammo: Record<WeaponId, number>;
  selectedWeapon: WeaponId;
}

export interface ProjectileState {
  id: string;
  ownerId: string;
  weapon: WeaponId;
  x: number;
  y: number;
  vx: number;
  vy: number;
  isSubmunition: boolean;
  hasSplit: boolean;
  drillRemaining: number;
}

export interface MatchPlayerStats {
  playerId: string;
  nickname: string;
  team: TeamId;
  isBot: boolean;
  damageDealt: number;
  shotsFired: number;
  directHits: number;
  kills: number;
  terrainDestroyed: number;
  alive: boolean;
  hpRemaining: number;
}

export interface MatchStateSnapshot {
  roomId: string;
  round: number;
  turnIndex: number;
  activePlayerId: string;
  phase: 'AIMING' | 'PROJECTILE_FLIGHT' | 'SETTLING' | 'ENDED';
  turnTimeRemaining: number;
  wind: number; // -18..18
  units: UnitState[];
  projectiles: ProjectileState[];
  stats: MatchPlayerStats[];
  winnerTeam: TeamId | null;
  winnerPlayerId: string | null;
  winnerLabel: string | null;
  terrainRle?: string;
}

export interface RoomSnapshot {
  roomId: string;
  code: string;
  config: RoomConfig;
  status: RoomStatus;
  hostId: string;
  players: RoomPlayer[];
  match: MatchStateSnapshot | null;
}

export interface CraterEvent {
  x: number;
  y: number;
  radius: number;
}

export interface ExplosionEvent {
  x: number;
  y: number;
  radius: number;
  weapon: WeaponId;
  hits: Array<{
    playerId: string;
    damage: number;
    newHp: number;
    killed: boolean;
    knockbackVx: number;
    knockbackVy: number;
  }>;
}

// Client -> Server WebSocket messages
export type ClientMessage =
  | { type: 'auth'; sessionToken: string }
  | { type: 'list_rooms' }
  | { type: 'create_room'; config: Partial<RoomConfig> }
  | { type: 'create_solo'; mapPreset: MapPreset; aiDifficulty: AIDifficulty; enemyCount: number }
  | { type: 'join_room'; codeOrId: string }
  | { type: 'leave_room' }
  | { type: 'toggle_ready' }
  | { type: 'switch_team'; team: TeamId }
  | { type: 'update_config'; config: Partial<RoomConfig> }
  | { type: 'add_bot'; difficulty?: AIDifficulty }
  | { type: 'remove_bot'; botId: string }
  | { type: 'start_match' }
  | { type: 'return_to_lobby' }
  | { type: 'rematch' }
  | { type: 'game_move'; direction: -1 | 1 }
  | { type: 'game_aim'; angle: number; power: number }
  | { type: 'game_weapon'; weapon: WeaponId }
  | { type: 'game_fire'; angle: number; power: number; weapon: WeaponId };

// Server -> Client WebSocket messages
export type ServerMessage =
  | {
      type: 'session_ready';
      playerId: string;
      nickname: string;
      room: RoomSnapshot | null;
    }
  | { type: 'public_rooms'; rooms: PublicRoomSummary[] }
  | { type: 'room_joined'; room: RoomSnapshot }
  | { type: 'room_updated'; room: RoomSnapshot }
  | { type: 'room_left'; reason?: string }
  | { type: 'match_started'; room: RoomSnapshot }
  | { type: 'match_tick'; match: MatchStateSnapshot }
  | { type: 'terrain_crater'; craters: CraterEvent[]; explosions: ExplosionEvent[] }
  | { type: 'turn_changed'; activePlayerId: string; round: number; wind: number; turnTimeRemaining: number }
  | { type: 'match_ended'; match: MatchStateSnapshot }
  | { type: 'error'; message: string };
