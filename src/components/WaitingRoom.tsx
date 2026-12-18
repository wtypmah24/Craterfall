import React, { useState } from 'react';
import { Bot, Check, Copy, LogOut, Play, Plus, Trash2, Users } from 'lucide-react';
import { AIDifficulty, GameMode, MapPreset, RoomConfig, RoomSnapshot, TeamId } from '../../game-shared/types';

interface WaitingRoomProps {
  room: RoomSnapshot;
  myPlayerId: string;
  errorMsg: string | null;
  onClearError: () => void;
  onLeave: () => void;
  onToggleReady: () => void;
  onSwitchTeam: (team: TeamId) => void;
  onUpdateConfig: (config: Partial<RoomConfig>) => void;
  onAddBot: (difficulty?: AIDifficulty) => void;
  onRemoveBot: (botId: string) => void;
  onStartMatch: () => void;
}

const MAP_OPTIONS: Array<{ id: MapPreset; label: string }> = [
  { id: 'ALPINE_RIDGE', label: 'Alpine Ridge' },
  { id: 'CANYON_ARCH', label: 'Canyon Arch' },
  { id: 'TWIN_PEAKS', label: 'Twin Peaks' },
  { id: 'SUNKEN_FORTRESS', label: 'Sunken Fortress' },
];

export const WaitingRoom: React.FC<WaitingRoomProps> = ({
  room,
  myPlayerId,
  errorMsg,
  onClearError,
  onLeave,
  onToggleReady,
  onSwitchTeam,
  onUpdateConfig,
  onAddBot,
  onRemoveBot,
  onStartMatch,
}) => {
  const [copied, setCopied] = useState(false);
  const isHost = room.hostId === myPlayerId;
  const me = room.players.find((p) => p.playerId === myPlayerId);
  const isTeamMode = room.config.mode !== 'FFA';

  const copyCode = async () => {
    try {
      await navigator.clipboard.writeText(room.code);
      setCopied(true);
      setTimeout(() => setCopied(false), 1800);
    } catch {
      // ignore
    }
  };

  const redTeam = room.players.filter((p) => p.team === 'RED');
  const blueTeam = room.players.filter((p) => p.team === 'BLUE');

  return (
    <div className="min-h-screen bg-[#0B1120] text-slate-100 flex flex-col">
      <header className="border-b border-slate-800 bg-[#0F172A]">
        <div className="max-w-6xl mx-auto px-6 py-4 flex items-center justify-between gap-8">
          <div className="min-w-0">
            <h1 className="font-[var(--font-display)] text-2xl font-bold text-white truncate">
              {room.config.name}
            </h1>
            <div className="flex flex-wrap items-center gap-2 text-xs text-slate-400">
              <span>{room.config.visibility === 'PUBLIC' ? 'Public Room' : 'Private Room'}</span>
              <span aria-hidden="true">·</span>
              <span className="tabular-nums">
                {room.players.length}/{room.config.maxPlayers} Combatants
              </span>
              <span aria-hidden="true">·</span>
              <span className="tabular-nums">{room.config.turnSeconds}s Turn</span>
            </div>
          </div>

          <div className="flex items-center gap-3 shrink-0">
            <button
              type="button"
              onClick={copyCode}
              className="inline-flex items-center gap-2 px-3.5 py-2 rounded-lg bg-[#131C31] border border-slate-700 hover:border-amber-500 text-sm font-mono tabular-nums text-white transition-colors cursor-pointer whitespace-nowrap"
            >
              <span>Code: {room.code}</span>
              {copied ? <Check className="w-4 h-4 text-emerald-400" /> : <Copy className="w-4 h-4 text-slate-400" />}
            </button>
            <button
              type="button"
              onClick={onLeave}
              className="inline-flex items-center gap-2 px-3.5 py-2 rounded-lg border border-slate-700 hover:border-red-500/70 text-sm text-slate-300 hover:text-red-300 transition-colors cursor-pointer whitespace-nowrap"
            >
              <LogOut className="w-4 h-4" />
              Leave
            </button>
          </div>
        </div>
      </header>

      <main className="max-w-6xl w-full mx-auto px-6 py-8 flex-1 space-y-6">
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

        <div className="grid grid-cols-1 lg:grid-cols-12 gap-8 items-start">
          {/* Player Roster */}
          <section className="lg:col-span-8 space-y-6">
            {isTeamMode ? (
              <div className="grid grid-cols-1 sm:grid-cols-2 gap-6">
                {(['RED', 'BLUE'] as const).map((team) => {
                  const list = team === 'RED' ? redTeam : blueTeam;
                  const canJoinTeam = me && me.team !== team;
                  return (
                    <div
                      key={team}
                      className="bg-[#131C31] border border-slate-800 rounded-xl p-5 space-y-4"
                    >
                      <div className="flex items-center justify-between gap-3 pb-3 border-b border-slate-800">
                        <div className="flex items-center gap-2">
                          <span
                            className={`w-2.5 h-2.5 rounded-full ${
                              team === 'RED' ? 'bg-red-500' : 'bg-sky-400'
                            }`}
                          />
                          <h2 className="font-[var(--font-display)] text-xl font-bold text-white">
                            {team === 'RED' ? 'Team Red' : 'Team Blue'}
                          </h2>
                        </div>
                        {canJoinTeam && (
                          <button
                            type="button"
                            onClick={() => onSwitchTeam(team)}
                            className="text-xs font-medium text-amber-400 hover:text-amber-300 cursor-pointer whitespace-nowrap"
                          >
                            Switch Here
                          </button>
                        )}
                      </div>

                      {list.length === 0 ? (
                        <p className="text-sm text-slate-500 py-4">No players assigned yet.</p>
                      ) : (
                        <div className="divide-y divide-slate-800/70">
                          {list.map((p) => (
                            <div key={p.playerId} className="py-3 flex items-center justify-between gap-3">
                              <div className="min-w-0">
                                <div className="flex items-center gap-2">
                                  {p.isBot && <Bot className="w-4 h-4 text-slate-400 shrink-0" />}
                                  <span className="text-sm font-semibold text-white truncate">
                                    {p.nickname}
                                  </span>
                                  {p.playerId === myPlayerId && (
                                    <span className="text-xs text-amber-400">(You)</span>
                                  )}
                                </div>
                                <div className="text-xs text-slate-400 mt-0.5">
                                  {p.isHost ? 'Host' : p.isBot ? 'AI Opponent' : 'Player'}
                                  <span aria-hidden="true"> · </span>
                                  <span className={p.connected ? 'text-emerald-400' : 'text-amber-400'}>
                                    {!p.connected
                                      ? 'Reconnecting'
                                      : p.ready
                                        ? 'Ready'
                                        : 'Not Ready'}
                                  </span>
                                </div>
                              </div>

                              {isHost && p.isBot && (
                                <button
                                  type="button"
                                  onClick={() => onRemoveBot(p.playerId)}
                                  title="Remove AI Bot"
                                  className="p-1.5 rounded-md text-slate-400 hover:text-red-400 hover:bg-slate-800 transition-colors cursor-pointer"
                                >
                                  <Trash2 className="w-4 h-4" />
                                </button>
                              )}
                            </div>
                          ))}
                        </div>
                      )}
                    </div>
                  );
                })}
              </div>
            ) : (
              <div className="bg-[#131C31] border border-slate-800 rounded-xl p-6 space-y-4">
                <div className="flex items-center justify-between pb-3 border-b border-slate-800">
                  <div className="flex items-center gap-2">
                    <Users className="w-4 h-4 text-amber-500" />
                    <h2 className="font-[var(--font-display)] text-xl font-bold text-white">
                      Free-for-All Combatants
                    </h2>
                  </div>
                  <span className="text-xs text-slate-400 tabular-nums">
                    {room.players.length}/{room.config.maxPlayers}
                  </span>
                </div>

                <div className="divide-y divide-slate-800/70">
                  {room.players.map((p) => (
                    <div key={p.playerId} className="py-3 flex items-center justify-between gap-3">
                      <div className="flex items-center gap-3 min-w-0">
                        <span
                          className="w-3 h-3 rounded-sm shrink-0"
                          style={{ backgroundColor: p.color }}
                        />
                        <div className="min-w-0">
                          <div className="flex items-center gap-2">
                            {p.isBot && <Bot className="w-4 h-4 text-slate-400 shrink-0" />}
                            <span className="text-sm font-semibold text-white truncate">
                              {p.nickname}
                            </span>
                            {p.playerId === myPlayerId && (
                              <span className="text-xs text-amber-400">(You)</span>
                            )}
                          </div>
                          <div className="text-xs text-slate-400">
                            {p.isHost ? 'Host' : p.isBot ? 'AI Opponent' : 'Player'} ·{' '}
                            <span className={p.ready ? 'text-emerald-400' : 'text-slate-400'}>
                              {p.ready ? 'Ready' : 'Not Ready'}
                            </span>
                          </div>
                        </div>
                      </div>

                      {isHost && p.isBot && (
                        <button
                          type="button"
                          onClick={() => onRemoveBot(p.playerId)}
                          className="p-1.5 rounded-md text-slate-400 hover:text-red-400 hover:bg-slate-800 transition-colors cursor-pointer"
                        >
                          <Trash2 className="w-4 h-4" />
                        </button>
                      )}
                    </div>
                  ))}
                </div>
              </div>
            )}
          </section>

          {/* Room Settings & Actions */}
          <aside className="lg:col-span-4 bg-[#131C31] border border-slate-800 rounded-xl p-6 space-y-5">
            <h2 className="font-[var(--font-display)] text-xl font-bold text-white pb-3 border-b border-slate-800">
              Match Configuration
            </h2>

            <div className="space-y-4">
              <div className="space-y-1.5">
                <label className="block text-xs font-medium text-slate-300">Battlefield Terrain</label>
                <select
                  disabled={!isHost}
                  value={room.config.mapPreset}
                  onChange={(e) => onUpdateConfig({ mapPreset: e.target.value as MapPreset })}
                  className="w-full px-3 py-2 rounded-lg bg-[#0B1120] border border-slate-700 disabled:opacity-70 text-sm text-white focus:outline-none focus:border-amber-500"
                >
                  {MAP_OPTIONS.map((m) => (
                    <option key={m.id} value={m.id}>
                      {m.label}
                    </option>
                  ))}
                </select>
              </div>

              <div className="space-y-1.5">
                <label className="block text-xs font-medium text-slate-300">Mode</label>
                <select
                  disabled={!isHost}
                  value={room.config.mode}
                  onChange={(e) => onUpdateConfig({ mode: e.target.value as GameMode })}
                  className="w-full px-3 py-2 rounded-lg bg-[#0B1120] border border-slate-700 disabled:opacity-70 text-sm text-white focus:outline-none focus:border-amber-500"
                >
                  <option value="DUEL_1V1">1v1 Duel</option>
                  <option value="TEAM_2V2">2v2 Teams</option>
                  <option value="FFA">Free-for-All</option>
                </select>
              </div>

              <div className="space-y-1.5">
                <label className="block text-xs font-medium text-slate-300">Turn Timer</label>
                <div className="grid grid-cols-3 gap-1 p-1 bg-[#0B1120] rounded-lg border border-slate-800">
                  {[20, 30, 45].map((sec) => (
                    <button
                      key={sec}
                      type="button"
                      disabled={!isHost}
                      onClick={() => onUpdateConfig({ turnSeconds: sec })}
                      className={`py-1.5 rounded-md text-xs font-medium tabular-nums transition-colors ${
                        room.config.turnSeconds === sec
                          ? 'bg-slate-800 text-amber-400'
                          : 'text-slate-400'
                      } ${isHost ? 'cursor-pointer hover:text-white' : 'cursor-default'}`}
                    >
                      {sec}s
                    </button>
                  ))}
                </div>
              </div>
            </div>

            {isHost && room.players.length < room.config.maxPlayers && (
              <div className="pt-2 border-t border-slate-800 space-y-2">
                <span className="block text-xs font-medium text-slate-400">Fill Empty Slot</span>
                <div className="grid grid-cols-3 gap-2">
                  {(['EASY', 'MEDIUM', 'HARD'] as AIDifficulty[]).map((diff) => (
                    <button
                      key={diff}
                      type="button"
                      onClick={() => onAddBot(diff)}
                      className="inline-flex items-center justify-center gap-1 py-2 px-2 rounded-lg border border-slate-700 hover:border-slate-500 text-xs font-medium text-slate-200 transition-colors cursor-pointer whitespace-nowrap"
                    >
                      <Plus className="w-3.5 h-3.5" />
                      {diff.charAt(0) + diff.slice(1).toLowerCase()}
                    </button>
                  ))}
                </div>
              </div>
            )}

            <div className="pt-3 border-t border-slate-800 space-y-2.5">
              {!isHost && me && (
                <button
                  type="button"
                  onClick={onToggleReady}
                  className={`w-full py-2.5 px-4 rounded-lg font-semibold text-sm transition-colors cursor-pointer whitespace-nowrap ${
                    me.ready
                      ? 'bg-emerald-600 hover:bg-emerald-500 text-white'
                      : 'bg-amber-500 hover:bg-amber-400 text-slate-950'
                  }`}
                >
                  {me.ready ? 'Ready (Click to Cancel)' : 'Mark Ready'}
                </button>
              )}

              {isHost && (
                <button
                  type="button"
                  onClick={onStartMatch}
                  className="w-full inline-flex items-center justify-center gap-2 py-3 px-4 rounded-lg bg-amber-500 hover:bg-amber-400 text-slate-950 font-semibold text-sm transition-colors cursor-pointer whitespace-nowrap"
                >
                  <Play className="w-4 h-4 fill-current" />
                  Start Match
                </button>
              )}
            </div>
          </aside>
        </div>
      </main>
    </div>
  );
};
