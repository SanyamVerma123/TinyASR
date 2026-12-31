import React from 'react';
import { BookMarked, Clock, Cpu } from 'lucide-react';
import type { AppTab } from '../types/tinyflow';
import { LotusIcon } from './LotusIcon';

interface NavigationChromeProps {
  activeTab: AppTab;
  onSelectTab: (tab: AppTab) => void;
  historyCount: number;
}

const NAV_ITEMS: Array<{
  id: AppTab;
  label: string;
}> = [
  { id: 'floating', label: 'Floating Bar' },
  { id: 'models', label: 'Models' },
  { id: 'history', label: 'History' },
  { id: 'library', label: 'Library' },
];

function TabIcon({ id, active }: { id: AppTab; active: boolean }) {
  const cls = `w-5 h-5 transition-colors ${active ? 'text-sky-700' : 'text-slate-500'}`;
  switch (id) {
    case 'floating':
      return <LotusIcon className={cls} strokeWidth={2.5} />;
    case 'models':
      return <Cpu className={cls} strokeWidth={2} />;
    case 'history':
      return <Clock className={cls} strokeWidth={2} />;
    case 'library':
      return <BookMarked className={cls} strokeWidth={2} />;
  }
}

export const NavigationChrome: React.FC<NavigationChromeProps> = ({
  activeTab,
  onSelectTab,
  historyCount,
}) => {
  return (
    <>
      {/* Desktop Frosted Navigation Rail */}
      <aside
        aria-label="Primary Navigation Rail"
        className="hidden lg:flex flex-col justify-between w-60 shrink-0 glass-nav rounded-3xl p-4 h-[calc(100vh-2.5rem)] sticky top-5"
      >
        <div>
          <div className="flex items-center gap-3 px-3 py-2.5 mb-6">
            <div className="w-10 h-10 rounded-2xl bg-white shadow-sm flex items-center justify-center text-sky-600 border border-white/90">
              <LotusIcon className="w-6 h-6" strokeWidth={2.5} />
            </div>
            <span className="font-display text-lg font-semibold tracking-tight text-slate-900 whitespace-nowrap">
              TinyFlow
            </span>
          </div>

          <nav className="flex flex-col gap-1.5" aria-label="Main destinations">
            {NAV_ITEMS.map((item) => {
              const active = activeTab === item.id;
              return (
                <button
                  key={item.id}
                  type="button"
                  onClick={() => onSelectTab(item.id)}
                  aria-current={active ? 'page' : undefined}
                  className={`flex items-center justify-between w-full px-3.5 py-3 rounded-2xl text-sm font-medium transition-all duration-150 min-h-[44px] whitespace-nowrap focus-visible:outline-2 focus-visible:outline-sky-600 ${
                    active
                      ? 'bg-white/95 text-slate-900 shadow-sm'
                      : 'text-slate-600 hover:bg-white/55 hover:text-slate-900'
                  }`}
                >
                  <span className="flex items-center gap-3">
                    <TabIcon id={item.id} active={active} />
                    <span>{item.label}</span>
                  </span>
                  {item.id === 'history' && historyCount > 0 ? (
                    <span className="font-mono-tabular text-xs text-slate-500">
                      {historyCount}
                    </span>
                  ) : null}
                </button>
              );
            })}
          </nav>
        </div>

        <div className="px-3.5 py-3 rounded-2xl bg-white/55 text-xs text-slate-600 leading-relaxed">
          <p className="font-medium text-slate-800">Single-tap dictation</p>
          <p className="mt-0.5 text-slate-500">
            Tap the edge-docked orb to start listening, tap again to refine and save.
          </p>
        </div>
      </aside>

      {/* Mobile Frosted Bottom Navigation Bar (compact <= 15% mobile viewport) */}
      <nav
        aria-label="Bottom Navigation"
        className="lg:hidden fixed bottom-3 left-3 right-3 z-40 glass-nav rounded-3xl px-2 py-1.5"
      >
        <div className="grid grid-cols-4 items-center gap-1">
          {NAV_ITEMS.map((item) => {
            const active = activeTab === item.id;
            return (
              <button
                key={item.id}
                type="button"
                onClick={() => onSelectTab(item.id)}
                aria-current={active ? 'page' : undefined}
                className={`flex flex-col items-center justify-center py-1.5 px-1 rounded-2xl min-h-[48px] transition-colors focus-visible:outline-2 focus-visible:outline-sky-600 ${
                  active
                    ? 'bg-white/95 text-sky-700 shadow-sm'
                    : 'text-slate-600 hover:text-slate-900'
                }`}
              >
                <TabIcon id={item.id} active={active} />
                <span className="text-[11px] font-medium tracking-tight mt-0.5 whitespace-nowrap">
                  {item.label}
                </span>
              </button>
            );
          })}
        </div>
      </nav>
    </>
  );
};
