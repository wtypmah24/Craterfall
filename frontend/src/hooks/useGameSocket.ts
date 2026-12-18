import { useCallback, useEffect, useRef, useState } from 'react';
import {
  AIDifficulty,
  ClientMessage,
  CraterEvent,
  ExplosionEvent,
  MapPreset,
  MatchStateSnapshot,
  PublicRoomSummary,
  RoomConfig,
  RoomSnapshot,
  ServerMessage,
  TeamId,
  WeaponId,
} from '../../game-shared/types';
import { soundFx } from '../audio/soundFx';

const SESSION_STORAGE_KEY = 'craterfall_temp_session';

interface StoredSession {
  playerId: string;
  nickname: string;
  sessionToken: string;
}

export type ConnectionState = 'DISCONNECTED' | 'CONNECTING' | 'CONNECTED' | 'RECONNECTING';

export interface CraterBatchListener {
  (craters: CraterEvent[], explosions: ExplosionEvent[], terrainRle?: string): void;
}

export function useGameSocket() {
  const [session, setSession] = useState<StoredSession | null>(() => {
    try {
      const raw = sessionStorage.getItem(SESSION_STORAGE_KEY);
      if (!raw) return null;
      const parsed = JSON.parse(raw) as StoredSession;
      if (parsed?.sessionToken && parsed?.nickname && parsed?.playerId) {
        return parsed;
      }
    } catch {
      // ignore
    }
    return null;
  });

  const [connectionState, setConnectionState] = useState<ConnectionState>('DISCONNECTED');
  const [publicRooms, setPublicRooms] = useState<PublicRoomSummary[]>([]);
  const [room, setRoom] = useState<RoomSnapshot | null>(null);
  const [errorMsg, setErrorMsg] = useState<string | null>(null);

  const wsRef = useRef<WebSocket | null>(null);
  const reconnectTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const terrainListenerRef = useRef<((rle: string) => void) | null>(null);
  const craterListenerRef = useRef<CraterBatchListener | null>(null);
  const intentionalDisconnectRef = useRef(false);
  const sessionRef = useRef(session);
  sessionRef.current = session;

  const clearError = useCallback(() => setErrorMsg(null), []);

  const sendMessage = useCallback((msg: ClientMessage) => {
    const ws = wsRef.current;
    if (ws && ws.readyState === WebSocket.OPEN) {
      ws.send(JSON.stringify(msg));
    }
  }, []);

  const connectSocket = useCallback((activeSession: StoredSession) => {
    if (reconnectTimerRef.current) {
      clearTimeout(reconnectTimerRef.current);
      reconnectTimerRef.current = null;
    }

    if (wsRef.current) {
      intentionalDisconnectRef.current = true;
      try {
        wsRef.current.close();
      } catch {
        // ignore
      }
    }

    intentionalDisconnectRef.current = false;
    setConnectionState((prev) => (prev === 'CONNECTED' ? 'CONNECTED' : 'CONNECTING'));

    const wsUrl = new URL('./ws', window.location.href);
    wsUrl.protocol = wsUrl.protocol === 'https:' ? 'wss:' : 'ws:';
    const ws = new WebSocket(wsUrl.toString());
    wsRef.current = ws;

    ws.onopen = () => {
      setConnectionState('CONNECTED');
      ws.send(JSON.stringify({ type: 'auth', sessionToken: activeSession.sessionToken }));
    };

    ws.onmessage = (evt) => {
      let msg: ServerMessage;
      try {
        msg = JSON.parse(evt.data) as ServerMessage;
      } catch {
        return;
      }

      switch (msg.type) {
        case 'session_ready': {
          setRoom(msg.room);
          if (msg.room?.match?.terrainRle && terrainListenerRef.current) {
            terrainListenerRef.current(msg.room.match.terrainRle);
          }
          break;
        }
        case 'public_rooms': {
          setPublicRooms(msg.rooms);
          break;
        }
        case 'room_joined': {
          setErrorMsg(null);
          setRoom(msg.room);
          if (msg.room.match?.terrainRle && terrainListenerRef.current) {
            terrainListenerRef.current(msg.room.match.terrainRle);
          }
          break;
        }
        case 'room_updated': {
          setRoom((prev) => {
            if (!prev) return msg.room;
            return {
              ...msg.room,
              match: msg.room.match ?? prev.match,
            };
          });
          break;
        }
        case 'room_left': {
          setRoom(null);
          break;
        }
        case 'match_started': {
          setErrorMsg(null);
          setRoom(msg.room);
          if (msg.room.match?.terrainRle && terrainListenerRef.current) {
            terrainListenerRef.current(msg.room.match.terrainRle);
          }
          soundFx.playTurnChime(msg.room.match?.activePlayerId === sessionRef.current?.playerId);
          break;
        }
        case 'match_tick': {
          setRoom((prev) => {
            if (!prev) return prev;
            return {
              ...prev,
              match: mergeMatchTick(prev.match, msg.match),
            };
          });
          break;
        }
        case 'terrain_crater': {
          if (msg.explosions.length > 0) {
            const maxRadius = Math.max(...msg.explosions.map((e) => e.radius));
            soundFx.playExplosion(maxRadius / 24);
          }
          if (craterListenerRef.current) {
            craterListenerRef.current(msg.craters, msg.explosions);
          }
          break;
        }
        case 'turn_changed': {
          soundFx.playTurnChime(msg.activePlayerId === sessionRef.current?.playerId);
          break;
        }
        case 'match_ended': {
          soundFx.playVictory();
          setRoom((prev) => {
            if (!prev) return prev;
            return {
              ...prev,
              status: 'ENDED',
              match: mergeMatchTick(prev.match, msg.match),
            };
          });
          break;
        }
        case 'error': {
          setErrorMsg(msg.message);
          if (msg.message.toLowerCase().includes('session expired')) {
            sessionStorage.removeItem(SESSION_STORAGE_KEY);
            setSession(null);
            setRoom(null);
          }
          break;
        }
      }
    };

    ws.onclose = () => {
      if (intentionalDisconnectRef.current) {
        setConnectionState('DISCONNECTED');
        return;
      }
      if (sessionRef.current) {
        setConnectionState('RECONNECTING');
        reconnectTimerRef.current = setTimeout(() => {
          if (sessionRef.current) {
            connectSocket(sessionRef.current);
          }
        }, 1500);
      } else {
        setConnectionState('DISCONNECTED');
      }
    };
  }, []);

  useEffect(() => {
    if (session) {
      connectSocket(session);
    }
    return () => {
      intentionalDisconnectRef.current = true;
      if (reconnectTimerRef.current) clearTimeout(reconnectTimerRef.current);
      if (wsRef.current) wsRef.current.close();
    };
  }, [session, connectSocket]);

  const registerNickname = useCallback(async (nickname: string): Promise<boolean> => {
    setErrorMsg(null);
    try {
      const sessionUrl = new URL('./api/session', window.location.href);
      const res = await fetch(sessionUrl.toString(), {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ nickname }),
      });
      const data = await res.json();
      if (!res.ok) {
        setErrorMsg(data.error || 'Could not enter arena.');
        return false;
      }
      const nextSession: StoredSession = {
        playerId: data.playerId,
        nickname: data.nickname,
        sessionToken: data.sessionToken,
      };
      sessionStorage.setItem(SESSION_STORAGE_KEY, JSON.stringify(nextSession));
      setSession(nextSession);
      return true;
    } catch {
      setErrorMsg('Network error connecting to game server.');
      return false;
    }
  }, []);

  const switchNickname = useCallback(() => {
    if (room) {
      sendMessage({ type: 'leave_room' });
    }
    intentionalDisconnectRef.current = true;
    if (reconnectTimerRef.current) clearTimeout(reconnectTimerRef.current);
    if (wsRef.current) wsRef.current.close();
    sessionStorage.removeItem(SESSION_STORAGE_KEY);
    setSession(null);
    setRoom(null);
    setPublicRooms([]);
    setConnectionState('DISCONNECTED');
  }, [room, sendMessage]);

  const registerTerrainListeners = useCallback(
    (onFullTerrain: (rle: string) => void, onCraters: CraterBatchListener) => {
      terrainListenerRef.current = onFullTerrain;
      craterListenerRef.current = onCraters;
    },
    []
  );

  return {
    session,
    connectionState,
    publicRooms,
    room,
    errorMsg,
    clearError,
    registerNickname,
    switchNickname,
    registerTerrainListeners,
    refreshRooms: () => sendMessage({ type: 'list_rooms' }),
    createRoom: (config: Partial<RoomConfig>) => sendMessage({ type: 'create_room', config }),
    createSolo: (mapPreset: MapPreset, aiDifficulty: AIDifficulty, enemyCount: number) =>
      sendMessage({ type: 'create_solo', mapPreset, aiDifficulty, enemyCount }),
    joinRoom: (codeOrId: string) => sendMessage({ type: 'join_room', codeOrId }),
    leaveRoom: () => sendMessage({ type: 'leave_room' }),
    toggleReady: () => sendMessage({ type: 'toggle_ready' }),
    switchTeam: (team: TeamId) => sendMessage({ type: 'switch_team', team }),
    updateConfig: (config: Partial<RoomConfig>) => sendMessage({ type: 'update_config', config }),
    addBot: (difficulty?: AIDifficulty) => sendMessage({ type: 'add_bot', difficulty }),
    removeBot: (botId: string) => sendMessage({ type: 'remove_bot', botId }),
    startMatch: () => sendMessage({ type: 'start_match' }),
    returnToLobby: () => sendMessage({ type: 'return_to_lobby' }),
    rematch: () => sendMessage({ type: 'rematch' }),
    sendMove: (direction: -1 | 1) => sendMessage({ type: 'game_move', direction }),
    sendAim: (angle: number, power: number) => sendMessage({ type: 'game_aim', angle, power }),
    sendWeapon: (weapon: WeaponId) => sendMessage({ type: 'game_weapon', weapon }),
    sendFire: (angle: number, power: number, weapon: WeaponId) => {
      soundFx.playCannonFire();
      sendMessage({ type: 'game_fire', angle, power, weapon });
    },
  };
}

function mergeMatchTick(prev: MatchStateSnapshot | null, next: MatchStateSnapshot): MatchStateSnapshot {
  if (!prev) return next;
  return {
    ...next,
    terrainRle: next.terrainRle ?? prev.terrainRle,
  };
}
