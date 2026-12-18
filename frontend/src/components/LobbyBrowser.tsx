import React, { useState } from 'react';
import { Crosshair, RefreshCw, Search, Shield, Swords, Users } from 'lucide-react';
import {
  AIDifficulty,
  GameMode,
  MapPreset,
  PublicRoomSummary,
  RoomConfig,
  RoomVisibility,
  WEAPONS,
} from '../../game-shared/types';
import { ConnectionState } from '../hooks/useGameSocket';

type LobbyTab = 'BROWSE' | 'CREATE' | 'SOLO' | 'GUIDE';

interface LobbyBrowserProps {
  nickname: string;
  connectionState: ConnectionState;
  publicRooms: PublicRoomSummary[];
  errorMsg: string | null;
  onClearError: () => void;
  onSwitchNickname: () => void;
  onRefreshRooms: () => void;
  onJoinRoom: (codeOrId: string) => void;
  onCreateRoom: (config: Partial<RoomConfig>) => void;
  onCreateSolo: (mapPreset: MapPreset, aiDifficulty: AIDifficulty, enemyCount: number) => void;
}

const MAP_LABELS: Record<MapPreset, { name: string; desc: string }> = {
  ALPINE_RIDGE: { name: 'Alpine Ridge', desc: 'Central mountain crest separating teams' },
  CANYON_ARCH: { name: 'Canyon Arch', desc: 'Suspended stone bridge over a deep gorge' },
  TWIN_PEAKS: { name: 'Twin Peaks', desc: 'Two steep spires flanking a central valley' },
  SUNKEN_FORTRESS: { name: 'Sunken Fortress', desc: 'Defensive earthwork bastions across flat ground' },
};

const MODE_LABELS: Record<GameMode, string> = {
  DUEL_1V1: '1v1 Duel',
  TEAM_2V2: '2v2 Teams',
  FFA: 'Free-for-All',
  SOLO_VS_AI: 'Solo vs AI',
};

export const LobbyBrowser: React.FC<LobbyBrowserProps> = ({
  nickname,
  connectionState,
  publicRooms,
  errorMsg,
  onClearError,
  onSwitchNickname,
  onRefreshRooms,
  onJoinRoom,
  onCreateRoom,
  onCreateSolo,
}) => {
  const [activeTab, setActiveTab] = useState<LobbyTab>('BROWSE');
  const [joinCode, setJoinCode] = useState('');

  // Create Room state
  const [roomName, setRoomName] = useState(`${nickname}'s Room`);
  const [visibility, setVisibility] = useState<RoomVisibility>('PUBLIC');
  const [mode, setMode] = useState<GameMode>('DUEL_1V1');
  const [mapPreset, setMapPreset] = useState<MapPreset>('ALPINE_RIDGE');
  const [turnSeconds, setTurnSeconds] = useState(30);
  const [maxPlayers, setMaxPlayers] = useState(2);

  // Solo vs AI state
  const [soloMap, setSoloMap] = useState<MapPreset>('ALPINE_RIDGE');
  const [soloDifficulty, setSoloDifficulty] = useState<AIDifficulty>('MEDIUM');
  const [soloEnemies, setSoloEnemies] = useState(1);

  const handleJoinByCode = (e: React.FormEvent) => {
    e.preventDefault();
    if (!joinCode.trim()) return;
    onClearError();
    onJoinRoom(joinCode.trim());
  };

  const handleCreateSubmit = (e: React.FormEvent) => {
    e.preventDefault();
    onClearError();
    onCreateRoom({
      name: roomName.trim() || `${nickname}'s Room`,
      visibility,
      mode,
      mapPreset,
      turnSeconds,
      maxPlayers: mode === 'DUEL_1V1' ? 2 : maxPlayers,
    });
  };

  return (
    <div className="min-h-screen bg-[#0B1120] text-slate-100 flex flex-col">
      {/* Three-Zone Top Bar */}
      <header className="border-b border-slate-800 bg-[#0F172A]">
        <div className="max-w-6xl mx-auto px-6 py-4 flex items-center justify-between gap-8">
          <div className="flex items-center gap-2.5 whitespace-nowrap shrink-0">
            <Crosshair className="w-5 h-5 text-amber-500" />
            <span className="font-[var(--font-display)] text-2xl font-bold tracking-wide text-white">
              Craterfall
            </span>
          </div>

          <nav className="hidden md:flex items-center gap-6 text-sm font-medium">
            <button
              type="button"
              onClick={() => setActiveTab('BROWSE')}
              className={`whitespace-nowrap shrink-0 py-1 transition-colors cursor-pointer ${
                activeTab === 'BROWSE' ? 'text-amber-400' : 'text-slate-300 hover:text-white'
              }`}
            >
              Browse Rooms
            </button>
            <button
              type="button"
              onClick={() => setActiveTab('CREATE')}
              className={`whitespace-nowrap shrink-0 py-1 transition-colors cursor-pointer ${
                activeTab === 'CREATE' ? 'text-amber-400' : 'text-slate-300 hover:text-white'
              }`}
            >
              Create Match
            </button>
            <button
              type="button"
              onClick={() => setActiveTab('SOLO')}
              className={`whitespace-nowrap shrink-0 py-1 transition-colors cursor-pointer ${
                activeTab === 'SOLO' ? 'text-amber-400' : 'text-slate-300 hover:text-white'
              }`}
            >
              Solo vs AI
            </button>
            <button
              type="button"
              onClick={() => setActiveTab('GUIDE')}
              className={`whitespace-nowrap shrink-0 py-1 transition-colors cursor-pointer ${
                activeTab === 'GUIDE' ? 'text-amber-400' : 'text-slate-300 hover:text-white'
              }`}
            >
              How to Play
            </button>
          </nav>

          <div className="flex items-center gap-4 shrink-0">
            <span className="text-sm text-slate-300 whitespace-nowrap">
              {nickname}
            </span>
            <button
              type="button"
              onClick={onSwitchNickname}
              className="px-3.5 py-1.5 rounded-lg border border-slate-700 hover:border-slate-500 text-xs font-medium text-slate-200 transition-colors cursor-pointer whitespace-nowrap shrink-0"
            >
              Switch Name
            </button>
          </div>
        </div>

        {/* Mobile Nav Row */}
        <div className="md:hidden border-t border-slate-800/80 px-4 py-2 flex items-center gap-3 overflow-x-auto text-sm">
          {(['BROWSE', 'CREATE', 'SOLO', 'GUIDE'] as LobbyTab[]).map((tab) => (
            <button
              key={tab}
              type="button"
              onClick={() => setActiveTab(tab)}
              className={`px-3 py-1.5 rounded-md whitespace-nowrap shrink-0 ${
                activeTab === tab ? 'bg-slate-800 text-amber-400 font-medium' : 'text-slate-400'
              }`}
            >
              {tab === 'BROWSE'
                ? 'Browse Rooms'
                : tab === 'CREATE'
                  ? 'Create Match'
                  : tab === 'SOLO'
                    ? 'Solo vs AI'
                    : 'How to Play'}
            </button>
          ))}
        </div>
      </header>

      <main className="max-w-6xl w-full mx-auto px-6 py-8 flex-1 space-y-6">
        <div className="flex flex-wrap items-center justify-between gap-4">
          <div className="flex items-center gap-3 text-xs text-slate-400">
            <span
              className={`w-2 h-2 rounded-full ${
                connectionState === 'CONNECTED'
                  ? 'bg-emerald-400'
                  : connectionState === 'RECONNECTING'
                    ? 'bg-amber-400 animate-pulse'
                    : 'bg-slate-500'
              }`}
            />
            <span>
              {connectionState === 'CONNECTED'
                ? 'Connected to live room server'
                : connectionState === 'RECONNECTING'
                  ? 'Reconnecting to server...'
                  : 'Connecting...'}
            </span>
          </div>

          <form onSubmit={handleJoinByCode} className="flex items-center gap-2">
            <div className="relative">
              <Search className="w-4 h-4 text-slate-500 absolute left-3 top-1/2 -translate-y-1/2 pointer-events-none" />
              <input
                type="text"
                value={joinCode}
                onChange={(e) => setJoinCode(e.target.value.toUpperCase())}
                placeholder="Enter room code"
                maxLength={8}
                className="pl-9 pr-3 py-2 w-44 rounded-lg bg-[#131C31] border border-slate-700 text-sm font-mono uppercase tracking-wider text-white placeholder-slate-500 focus:outline-none focus:border-amber-500"
              />
            </div>
            <button
              type="submit"
              disabled={!joinCode.trim()}
              className="px-4 py-2 rounded-lg bg-amber-500 hover:bg-amber-400 disabled:bg-slate-800 disabled:text-slate-500 text-slate-950 font-semibold text-sm transition-colors cursor-pointer whitespace-nowrap shrink-0"
            >
              Join Code
            </button>
          </form>
        </div>

        {errorMsg && (
          <div
            role="alert"
            className="flex items-center justify-between gap-4 px-4 py-3 rounded-lg bg-red-950/60 border border-red-800/70 text-sm text-red-200"
          >
            <span>{errorMsg}</span>
            <button
              type="button"
              onClick={onClearError}
              className="text-xs text-red-300 hover:text-white underline cursor-pointer whitespace-nowrap"
            >
              Dismiss
            </button>
          </div>
        )}

        {activeTab === 'BROWSE' && (
          <div className="grid grid-cols-1 lg:grid-cols-12 gap-8 items-start">
            <section className="lg:col-span-8 bg-[#131C31] border border-slate-800 rounded-xl p-6 space-y-5">
              <div className="flex items-center justify-between gap-4 pb-4 border-b border-slate-800">
                <div>
                  <h1 className="font-[var(--font-display)] text-2xl font-bold text-white">
                    Public Rooms
                  </h1>
                  <p className="text-sm text-slate-400 mt-0.5">
                    Active open lobbies hosted in memory. Join immediately or start your own.
                  </p>
                </div>
                <button
                  type="button"
                  onClick={onRefreshRooms}
                  className="inline-flex items-center gap-2 px-3.5 py-2 rounded-lg border border-slate-700 hover:border-slate-500 text-xs font-medium text-slate-200 transition-colors cursor-pointer whitespace-nowrap shrink-0"
                >
                  <RefreshCw className="w-3.5 h-3.5" />
                  Refresh
                </button>
              </div>

              {publicRooms.length === 0 ? (
                <div className="py-12 text-center space-y-4">
                  <p className="text-slate-300 font-medium">No public rooms are open right now.</p>
                  <p className="text-sm text-slate-400 max-w-md mx-auto">
                    Create a public room to wait for challengers, or launch an instant Solo vs AI match.
                  </p>
                  <div className="flex flex-wrap items-center justify-center gap-3 pt-2">
                    <button
                      type="button"
                      onClick={() => setActiveTab('CREATE')}
                      className="px-4 py-2 rounded-lg bg-amber-500 hover:bg-amber-400 text-slate-950 font-semibold text-sm transition-colors cursor-pointer whitespace-nowrap"
                    >
                      Create Room
                    </button>
                    <button
                      type="button"
                      onClick={() => onCreateSolo('ALPINE_RIDGE', 'MEDIUM', 1)}
                      className="px-4 py-2 rounded-lg border border-slate-700 hover:border-slate-500 text-slate-200 font-medium text-sm transition-colors cursor-pointer whitespace-nowrap"
                    >
                      Quick Solo vs AI
                    </button>
                  </div>
                </div>
              ) : (
                <div className="divide-y divide-slate-800/80">
                  {publicRooms.map((r) => {
                    const isJoinable = r.status === 'LOBBY' && r.playerCount < r.maxPlayers;
                    return (
                      <div
                        key={r.roomId}
                        className="py-4 flex flex-wrap items-center justify-between gap-4"
                      >
                        <div className="space-y-1 min-w-0">
                          <div className="flex items-center gap-3">
                            <span className="text-base font-semibold text-white truncate">
                              {r.name}
                            </span>
                            <span className="font-mono text-xs text-slate-400 tabular-nums">
                              {r.code}
                            </span>
                          </div>
                          <div className="flex flex-wrap items-center gap-2 text-xs text-slate-400">
                            <span>{MODE_LABELS[r.mode]}</span>
                            <span aria-hidden="true">·</span>
                            <span>{MAP_LABELS[r.mapPreset].name}</span>
                            <span aria-hidden="true">·</span>
                            <span className="tabular-nums">
                              {r.playerCount}/{r.maxPlayers} Players
                            </span>
                            <span aria-hidden="true">·</span>
                            <span>Host: {r.hostNickname}</span>
                            <span aria-hidden="true">·</span>
                            <span className={r.status === 'LOBBY' ? 'text-emerald-400' : 'text-amber-400'}>
                              {r.status === 'LOBBY' ? 'Waiting' : r.status === 'PLAYING' ? 'In Match' : 'Finished'}
                            </span>
                          </div>
                        </div>

                        <button
                          type="button"
                          disabled={!isJoinable}
                          onClick={() => onJoinRoom(r.code)}
                          className="px-4 py-2 rounded-lg bg-amber-500 hover:bg-amber-400 disabled:bg-slate-800 disabled:text-slate-500 text-slate-950 font-semibold text-sm transition-colors cursor-pointer disabled:cursor-not-allowed whitespace-nowrap shrink-0"
                        >
                          {isJoinable ? 'Join Room' : r.status !== 'LOBBY' ? 'In Progress' : 'Full'}
                        </button>
                      </div>
                    );
                  })}
                </div>
              )}
            </section>

            {/* Quick Launch Sidebar */}
            <aside className="lg:col-span-4 bg-[#131C31] border border-slate-800 rounded-xl p-6 space-y-5">
              <div className="space-y-1">
                <h2 className="font-[var(--font-display)] text-2xl font-bold text-white">
                  Instant Solo Skirmish
                </h2>
                <p className="text-sm text-slate-400">
                  Play immediately against tactical AI with full destructible terrain.
                </p>
              </div>

              <div className="space-y-4">
                <div className="space-y-1.5">
                  <label className="block text-xs font-medium text-slate-300">Battlefield</label>
                  <select
                    value={soloMap}
                    onChange={(e) => setSoloMap(e.target.value as MapPreset)}
                    className="w-full px-3 py-2.5 rounded-lg bg-[#0B1120] border border-slate-700 text-sm text-white focus:outline-none focus:border-amber-500"
                  >
                    {(Object.keys(MAP_LABELS) as MapPreset[]).map((m) => (
                      <option key={m} value={m}>
                        {MAP_LABELS[m].name}
                      </option>
                    ))}
                  </select>
                </div>

                <div className="space-y-1.5">
                  <label className="block text-xs font-medium text-slate-300">AI Difficulty</label>
                  <div className="grid grid-cols-3 gap-1 p-1 bg-[#0B1120] rounded-lg border border-slate-800">
                    {(['EASY', 'MEDIUM', 'HARD'] as AIDifficulty[]).map((d) => (
                      <button
                        key={d}
                        type="button"
                        onClick={() => setSoloDifficulty(d)}
                        className={`py-1.5 rounded-md text-xs font-medium transition-colors cursor-pointer whitespace-nowrap ${
                          soloDifficulty === d
                            ? 'bg-slate-800 text-amber-400'
                            : 'text-slate-400 hover:text-white'
                        }`}
                      >
                        {d.charAt(0) + d.slice(1).toLowerCase()}
                      </button>
                    ))}
                  </div>
                </div>

                <div className="space-y-1.5">
                  <label className="block text-xs font-medium text-slate-300">AI Opponents</label>
                  <div className="grid grid-cols-3 gap-1 p-1 bg-[#0B1120] rounded-lg border border-slate-800">
                    {[1, 2, 3].map((n) => (
                      <button
                        key={n}
                        type="button"
                        onClick={() => setSoloEnemies(n)}
                        className={`py-1.5 rounded-md text-xs font-medium tabular-nums transition-colors cursor-pointer whitespace-nowrap ${
                          soloEnemies === n
                            ? 'bg-slate-800 text-amber-400'
                            : 'text-slate-400 hover:text-white'
                        }`}
                      >
                        {n} {n === 1 ? 'Bot' : 'Bots'}
                      </button>
                    ))}
                  </div>
                </div>

                <button
                  type="button"
                  onClick={() => onCreateSolo(soloMap, soloDifficulty, soloEnemies)}
                  className="w-full py-2.5 px-4 rounded-lg bg-amber-500 hover:bg-amber-400 text-slate-950 font-semibold text-sm transition-colors cursor-pointer whitespace-nowrap"
                >
                  Start Solo Match
                </button>
              </div>
            </aside>
          </div>
        )}

        {activeTab === 'CREATE' && (
          <form
            onSubmit={handleCreateSubmit}
            className="max-w-2xl bg-[#131C31] border border-slate-800 rounded-xl p-6 sm:p-8 space-y-6"
          >
            <div className="space-y-1 pb-4 border-b border-slate-800">
              <h1 className="font-[var(--font-display)] text-2xl font-bold text-white">
                Create Multiplayer Room
              </h1>
              <p className="text-sm text-slate-400">
                Host a public match or a private room with an invite code.
              </p>
            </div>

            <div className="grid grid-cols-1 sm:grid-cols-2 gap-5">
              <div className="sm:col-span-2 space-y-1.5">
                <label className="block text-sm font-medium text-slate-200">Room Name</label>
                <input
                  type="text"
                  value={roomName}
                  onChange={(e) => setRoomName(e.target.value)}
                  maxLength={32}
                  required
                  className="w-full px-3.5 py-2.5 rounded-lg bg-[#0B1120] border border-slate-700 text-sm text-white focus:outline-none focus:border-amber-500"
                />
              </div>

              <div className="space-y-1.5">
                <label className="block text-sm font-medium text-slate-200">Visibility</label>
                <div className="grid grid-cols-2 gap-1 p-1 bg-[#0B1120] rounded-lg border border-slate-800">
                  {(['PUBLIC', 'PRIVATE'] as RoomVisibility[]).map((v) => (
                    <button
                      key={v}
                      type="button"
                      onClick={() => setVisibility(v)}
                      className={`py-2 rounded-md text-xs font-medium transition-colors cursor-pointer whitespace-nowrap ${
                        visibility === v ? 'bg-slate-800 text-amber-400' : 'text-slate-400 hover:text-white'
                      }`}
                    >
                      {v === 'PUBLIC' ? 'Public Lobby' : 'Private Code'}
                    </button>
                  ))}
                </div>
              </div>

              <div className="space-y-1.5">
                <label className="block text-sm font-medium text-slate-200">Game Mode</label>
                <select
                  value={mode}
                  onChange={(e) => {
                    const m = e.target.value as GameMode;
                    setMode(m);
                    if (m === 'DUEL_1V1') setMaxPlayers(2);
                    else if (m === 'TEAM_2V2') setMaxPlayers(4);
                  }}
                  className="w-full px-3.5 py-2.5 rounded-lg bg-[#0B1120] border border-slate-700 text-sm text-white focus:outline-none focus:border-amber-500"
                >
                  <option value="DUEL_1V1">1v1 Duel</option>
                  <option value="TEAM_2V2">2v2 Teams</option>
                  <option value="FFA">Free-for-All</option>
                </select>
              </div>

              <div className="space-y-1.5">
                <label className="block text-sm font-medium text-slate-200">Battlefield Terrain</label>
                <select
                  value={mapPreset}
                  onChange={(e) => setMapPreset(e.target.value as MapPreset)}
                  className="w-full px-3.5 py-2.5 rounded-lg bg-[#0B1120] border border-slate-700 text-sm text-white focus:outline-none focus:border-amber-500"
                >
                  {(Object.keys(MAP_LABELS) as MapPreset[]).map((m) => (
                    <option key={m} value={m}>
                      {MAP_LABELS[m].name}
                    </option>
                  ))}
                </select>
              </div>

              <div className="space-y-1.5">
                <label className="block text-sm font-medium text-slate-200">Turn Timer</label>
                <div className="grid grid-cols-3 gap-1 p-1 bg-[#0B1120] rounded-lg border border-slate-800">
                  {[20, 30, 45].map((sec) => (
                    <button
                      key={sec}
                      type="button"
                      onClick={() => setTurnSeconds(sec)}
                      className={`py-2 rounded-md text-xs font-medium tabular-nums transition-colors cursor-pointer whitespace-nowrap ${
                        turnSeconds === sec
                          ? 'bg-slate-800 text-amber-400'
                          : 'text-slate-400 hover:text-white'
                      }`}
                    >
                      {sec}s
                    </button>
                  ))}
                </div>
              </div>

              {mode !== 'DUEL_1V1' && (
                <div className="sm:col-span-2 space-y-1.5">
                  <label className="block text-sm font-medium text-slate-200">
                    Max Players ({maxPlayers})
                  </label>
                  <div className="grid grid-cols-5 gap-1 p-1 bg-[#0B1120] rounded-lg border border-slate-800">
                    {[2, 3, 4, 5, 6].map((n) => (
                      <button
                        key={n}
                        type="button"
                        onClick={() => setMaxPlayers(n)}
                        className={`py-2 rounded-md text-xs font-medium tabular-nums transition-colors cursor-pointer ${
                          maxPlayers === n
                            ? 'bg-slate-800 text-amber-400'
                            : 'text-slate-400 hover:text-white'
                        }`}
                      >
                        {n}
                      </button>
                    ))}
                  </div>
                </div>
              )}
            </div>

            <div className="pt-2 flex items-center justify-end gap-3">
              <button
                type="button"
                onClick={() => setActiveTab('BROWSE')}
                className="px-4 py-2.5 rounded-lg border border-slate-700 hover:border-slate-500 text-sm font-medium text-slate-300 transition-colors cursor-pointer whitespace-nowrap"
              >
                Cancel
              </button>
              <button
                type="submit"
                className="px-5 py-2.5 rounded-lg bg-amber-500 hover:bg-amber-400 text-slate-950 font-semibold text-sm transition-colors cursor-pointer whitespace-nowrap"
              >
                Create Room
              </button>
            </div>
          </form>
        )}

        {activeTab === 'SOLO' && (
          <div className="max-w-3xl bg-[#131C31] border border-slate-800 rounded-xl p-6 sm:p-8 space-y-6">
            <div className="space-y-1 pb-4 border-b border-slate-800">
              <h1 className="font-[var(--font-display)] text-2xl font-bold text-white">
                Solo vs Tactical AI
              </h1>
              <p className="text-sm text-slate-400">
                Launch an instant offline-ready skirmish against server-driven AI artillery bots.
              </p>
            </div>

            <div className="grid grid-cols-1 sm:grid-cols-2 gap-4">
              {(Object.keys(MAP_LABELS) as MapPreset[]).map((m) => (
                <button
                  key={m}
                  type="button"
                  onClick={() => setSoloMap(m)}
                  className={`text-left p-4 rounded-lg border transition-colors cursor-pointer ${
                    soloMap === m
                      ? 'bg-[#1A2642] border-amber-500'
                      : 'bg-[#0B1120] border-slate-800 hover:border-slate-600'
                  }`}
                >
                  <div className="text-sm font-semibold text-white">{MAP_LABELS[m].name}</div>
                  <div className="text-xs text-slate-400 mt-1">{MAP_LABELS[m].desc}</div>
                </button>
              ))}
            </div>

            <div className="grid grid-cols-1 sm:grid-cols-2 gap-5">
              <div className="space-y-1.5">
                <label className="block text-sm font-medium text-slate-200">AI Difficulty</label>
                <div className="grid grid-cols-3 gap-1 p-1 bg-[#0B1120] rounded-lg border border-slate-800">
                  {(['EASY', 'MEDIUM', 'HARD'] as AIDifficulty[]).map((d) => (
                    <button
                      key={d}
                      type="button"
                      onClick={() => setSoloDifficulty(d)}
                      className={`py-2 rounded-md text-xs font-medium transition-colors cursor-pointer ${
                        soloDifficulty === d
                          ? 'bg-slate-800 text-amber-400'
                          : 'text-slate-400 hover:text-white'
                      }`}
                    >
                      {d.charAt(0) + d.slice(1).toLowerCase()}
                    </button>
                  ))}
                </div>
              </div>

              <div className="space-y-1.5">
                <label className="block text-sm font-medium text-slate-200">AI Opponents</label>
                <div className="grid grid-cols-3 gap-1 p-1 bg-[#0B1120] rounded-lg border border-slate-800">
                  {[1, 2, 3].map((n) => (
                    <button
                      key={n}
                      type="button"
                      onClick={() => setSoloEnemies(n)}
                      className={`py-2 rounded-md text-xs font-medium tabular-nums transition-colors cursor-pointer ${
                        soloEnemies === n
                          ? 'bg-slate-800 text-amber-400'
                          : 'text-slate-400 hover:text-white'
                      }`}
                    >
                      {n} {n === 1 ? 'Bot' : 'Bots'}
                    </button>
                  ))}
                </div>
              </div>
            </div>

            <div className="pt-2 flex justify-end">
              <button
                type="button"
                onClick={() => onCreateSolo(soloMap, soloDifficulty, soloEnemies)}
                className="px-6 py-2.5 rounded-lg bg-amber-500 hover:bg-amber-400 text-slate-950 font-semibold text-sm transition-colors cursor-pointer whitespace-nowrap"
              >
                Launch Match
              </button>
            </div>
          </div>
        )}

        {activeTab === 'GUIDE' && (
          <div className="grid grid-cols-1 lg:grid-cols-12 gap-8">
            <section className="lg:col-span-6 bg-[#131C31] border border-slate-800 rounded-xl p-6 space-y-4">
              <div className="flex items-center gap-2 text-white">
                <Swords className="w-5 h-5 text-amber-500" />
                <h2 className="font-[var(--font-display)] text-2xl font-bold">Battlefield Controls</h2>
              </div>
              <div className="divide-y divide-slate-800 text-sm">
                <div className="py-3 flex justify-between gap-4">
                  <span className="text-slate-300">Move Tank (uses turn fuel)</span>
                  <span className="font-mono text-amber-400">A / D or Left / Right</span>
                </div>
                <div className="py-3 flex justify-between gap-4">
                  <span className="text-slate-300">Adjust Barrel Angle</span>
                  <span className="font-mono text-amber-400">W / S or Up / Down</span>
                </div>
                <div className="py-3 flex justify-between gap-4">
                  <span className="text-slate-300">Adjust Shot Power</span>
                  <span className="font-mono text-amber-400">Q / E or Slider</span>
                </div>
                <div className="py-3 flex justify-between gap-4">
                  <span className="text-slate-300">Select Munition</span>
                  <span className="font-mono text-amber-400">Keys 1 – 4</span>
                </div>
                <div className="py-3 flex justify-between gap-4">
                  <span className="text-slate-300">Fire Cannon</span>
                  <span className="font-mono text-amber-400">Space or Fire Button</span>
                </div>
              </div>
            </section>

            <section className="lg:col-span-6 bg-[#131C31] border border-slate-800 rounded-xl p-6 space-y-4">
              <div className="flex items-center gap-2 text-white">
                <Shield className="w-5 h-5 text-amber-500" />
                <h2 className="font-[var(--font-display)] text-2xl font-bold">Munitions Arsenal</h2>
              </div>
              <div className="divide-y divide-slate-800">
                {Object.values(WEAPONS).map((w) => (
                  <div key={w.id} className="py-3 flex items-start justify-between gap-4">
                    <div>
                      <div className="text-sm font-semibold text-white">{w.name}</div>
                      <div className="text-xs text-slate-400 mt-0.5">{w.shortDesc}</div>
                    </div>
                    <div className="text-right text-xs font-mono tabular-nums text-slate-300 shrink-0">
                      <div>DMG {w.damage}{w.clusterCount > 1 ? ` ×${w.clusterCount}` : ''}</div>
                      <div className="text-slate-400">
                        {w.initialAmmo < 0 ? 'Unlimited' : `${w.initialAmmo} per match`}
                      </div>
                    </div>
                  </div>
                ))}
              </div>
              <div className="pt-2 flex items-center gap-2 text-xs text-slate-400">
                <Users className="w-4 h-4 text-slate-500 shrink-0" />
                <span>Wind shifts every turn and curves projectiles in flight. Watch the wind gauge at the top center.</span>
              </div>
            </section>
          </div>
        )}
      </main>
    </div>
  );
};
