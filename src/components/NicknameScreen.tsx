import React, { useState } from 'react';
import { Crosshair } from 'lucide-react';

interface NicknameScreenProps {
  onSubmit: (nickname: string) => Promise<boolean>;
  errorMsg: string | null;
  onClearError: () => void;
}

export const NicknameScreen: React.FC<NicknameScreenProps> = ({ onSubmit, errorMsg, onClearError }) => {
  const [nickname, setNickname] = useState('');
  const [submitting, setSubmitting] = useState(false);

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    if (submitting) return;
    setSubmitting(true);
    await onSubmit(nickname);
    setSubmitting(false);
  };

  return (
    <div className="min-h-screen bg-[#0B1120] text-slate-100 flex flex-col justify-between px-6 py-8">
      <header className="max-w-5xl w-full mx-auto flex items-center justify-between gap-8 pb-4 border-b border-slate-800/80">
        <div className="flex items-center gap-2.5 whitespace-nowrap shrink-0">
          <Crosshair className="w-5 h-5 text-amber-500" />
          <span className="font-[var(--font-display)] text-2xl font-bold tracking-wide text-white">
            Craterfall
          </span>
        </div>
        <span className="text-sm text-slate-400 whitespace-nowrap shrink-0">
          Destructible Terrain Artillery
        </span>
      </header>

      <main className="max-w-5xl w-full mx-auto grid grid-cols-1 lg:grid-cols-12 gap-12 items-center py-10">
        <section className="lg:col-span-7 space-y-6">
          <div className="space-y-4">
            <h1 className="font-[var(--font-display)] text-5xl sm:text-6xl font-bold tracking-tight text-white leading-[1.05] text-balance">
              Carve the terrain. Command the trajectory.
            </h1>
            <p className="text-base text-slate-300 leading-relaxed max-w-xl">
              Jump straight into turn-based ballistics combat with real-time multiplayer rooms or solo skirmishes against tactical AI. No account, no sign-up, and no setup required.
            </p>
          </div>

          <div className="grid grid-cols-1 sm:grid-cols-3 gap-6 pt-4 border-t border-slate-800/80">
            <div>
              <div className="text-sm font-semibold text-white">2D Destructible Maps</div>
              <p className="text-xs text-slate-400 mt-1 leading-relaxed">
                Every shell blasts real craters, tunnels, and ledges across four battlefield presets.
              </p>
            </div>
            <div>
              <div className="text-sm font-semibold text-white">Public &amp; Private Rooms</div>
              <p className="text-xs text-slate-400 mt-1 leading-relaxed">
                Share a 6-character room code with friends or browse open 1v1, 2v2, and free-for-all matches.
              </p>
            </div>
            <div>
              <div className="text-sm font-semibold text-white">Solo vs Tactical AI</div>
              <p className="text-xs text-slate-400 mt-1 leading-relaxed">
                Practice wind compensation and bunker-buster arcs against three AI difficulty tiers.
              </p>
            </div>
          </div>
        </section>

        <section className="lg:col-span-5">
          <form
            onSubmit={handleSubmit}
            className="bg-[#131C31] border border-slate-800 rounded-xl p-6 sm:p-8 space-y-6"
          >
            <div className="space-y-1.5">
              <h2 className="text-xl font-semibold text-white">Choose Your Callsign</h2>
              <p className="text-sm text-slate-400">
                Enter a temporary nickname for this session.
              </p>
            </div>

            <div className="space-y-2">
              <label htmlFor="nickname-input" className="block text-sm font-medium text-slate-200">
                Nickname
              </label>
              <input
                id="nickname-input"
                type="text"
                value={nickname}
                onChange={(e) => {
                  setNickname(e.target.value);
                  if (errorMsg) onClearError();
                }}
                placeholder="e.g. IronSight"
                maxLength={20}
                autoFocus
                required
                className="w-full px-4 py-3 rounded-lg bg-[#0B1120] border border-slate-700 text-white placeholder-slate-500 text-base focus:outline-none focus:border-amber-500 transition-colors"
              />
              <div className="flex items-center justify-between text-xs text-slate-400">
                <span>2 to 20 characters</span>
                <span className="font-mono tabular-nums">{nickname.trim().length}/20</span>
              </div>
            </div>

            {errorMsg && (
              <div
                role="alert"
                className="px-3.5 py-2.5 rounded-lg bg-red-950/60 border border-red-800/70 text-sm text-red-200"
              >
                {errorMsg}
              </div>
            )}

            <button
              type="submit"
              disabled={submitting || nickname.trim().length < 2}
              className="w-full py-3 px-5 rounded-lg bg-amber-500 hover:bg-amber-400 disabled:bg-slate-700 disabled:text-slate-400 text-slate-950 font-semibold text-base transition-colors cursor-pointer disabled:cursor-not-allowed whitespace-nowrap"
            >
              {submitting ? 'Connecting...' : 'Enter Arena'}
            </button>
          </form>
        </section>
      </main>

      <footer className="max-w-5xl w-full mx-auto pt-4 border-t border-slate-800/60 flex flex-wrap items-center justify-between gap-4 text-xs text-slate-500">
        <span>Move: A / D or Left / Right · Aim: W / S or Up / Down · Fire: Space</span>
        <span>Temporary in-memory session</span>
      </footer>
    </div>
  );
};
