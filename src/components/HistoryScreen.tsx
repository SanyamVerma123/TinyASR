import React, { useMemo, useState } from 'react';
import { Check, Copy, Edit3, Search, Trash2 } from 'lucide-react';
import type { DictationEntry, LibraryStyle } from '../types/tinyflow';
import { filterHistoryEntries } from '../utils/dictationEngine';

interface HistoryScreenProps {
  entries: DictationEntry[];
  styles: LibraryStyle[];
  onDeleteEntry: (id: string) => void;
  onUpdateEntry: (id: string, nextText: string) => void;
  onClearAll: () => void;
}

function formatTimestamp(iso: string): string {
  try {
    const date = new Date(iso);
    return date.toLocaleString([], {
      month: 'short',
      day: 'numeric',
      hour: 'numeric',
      minute: '2-digit',
    });
  } catch {
    return iso;
  }
}

export const HistoryScreen: React.FC<HistoryScreenProps> = ({
  entries,
  styles,
  onDeleteEntry,
  onUpdateEntry,
  onClearAll,
}) => {
  const [query, setQuery] = useState('');
  const [styleFilter, setStyleFilter] = useState('All');
  const [copiedId, setCopiedId] = useState<string | null>(null);
  const [showRawIds, setShowRawIds] = useState<Record<string, boolean>>({});
  const [editingId, setEditingId] = useState<string | null>(null);
  const [editDraft, setEditDraft] = useState('');
  const [confirmClear, setConfirmClear] = useState(false);

  const filtered = useMemo(
    () => filterHistoryEntries(entries, query, styleFilter),
    [entries, query, styleFilter]
  );

  const handleCopy = async (entry: DictationEntry) => {
    const text = showRawIds[entry.id] ? entry.rawText : entry.refinedText;
    try {
      await navigator.clipboard.writeText(text);
    } catch {
      // Clipboard fallback in headless environments
    }
    setCopiedId(entry.id);
    window.setTimeout(() => setCopiedId(null), 1600);
  };

  const startEdit = (entry: DictationEntry) => {
    setEditingId(entry.id);
    setEditDraft(entry.refinedText);
  };

  const saveEdit = (id: string) => {
    if (editDraft.trim()) {
      onUpdateEntry(id, editDraft.trim());
    }
    setEditingId(null);
  };

  return (
    <div className="space-y-6">
      <header className="flex flex-col sm:flex-row sm:items-end sm:justify-between gap-3">
        <div>
          <h1 className="font-display text-2xl sm:text-3xl font-semibold tracking-tight text-slate-900">
            History
          </h1>
          <p className="text-sm text-slate-600 mt-1">
            All voice dictations saved locally with raw and refined transcripts.
          </p>
        </div>

        {entries.length > 0 ? (
          confirmClear ? (
            <div className="flex items-center gap-2">
              <button
                type="button"
                onClick={() => {
                  onClearAll();
                  setConfirmClear(false);
                }}
                className="px-3.5 py-2 rounded-xl bg-rose-600 text-white text-xs font-medium min-h-[40px] whitespace-nowrap"
              >
                Confirm Clear All
              </button>
              <button
                type="button"
                onClick={() => setConfirmClear(false)}
                className="px-3.5 py-2 rounded-xl glass-card text-slate-700 text-xs font-medium min-h-[40px] whitespace-nowrap"
              >
                Cancel
              </button>
            </div>
          ) : (
            <button
              type="button"
              onClick={() => setConfirmClear(true)}
              className="self-start sm:self-auto px-3.5 py-2 rounded-xl glass-card text-xs font-medium text-slate-700 hover:text-rose-700 min-h-[40px] whitespace-nowrap"
            >
              Clear All
            </button>
          )
        ) : null}
      </header>

      {/* Search & Filter Bar */}
      <div className="glass-card rounded-3xl p-4 flex flex-col md:flex-row md:items-center gap-3">
        <div className="relative flex-1">
          <Search
            className="w-4 h-4 text-slate-400 absolute left-3.5 top-1/2 -translate-y-1/2 pointer-events-none"
            aria-hidden="true"
          />
          <input
            type="search"
            value={query}
            onChange={(e) => setQuery(e.target.value)}
            placeholder="Search transcripts, models, or styles..."
            aria-label="Search dictation history"
            className="w-full pl-10 pr-4 py-2.5 rounded-2xl bg-white/80 text-sm text-slate-900 placeholder:text-slate-400 border border-white focus-visible:outline-2 focus-visible:outline-sky-600"
          />
        </div>

        <div
          className="flex items-center gap-1 p-1 rounded-2xl bg-slate-900/5 overflow-x-auto"
          role="tablist"
          aria-label="Filter history by style"
        >
          {['All', ...styles.map((s) => s.name)].map((styleName) => {
            const active = styleFilter === styleName;
            return (
              <button
                key={styleName}
                type="button"
                role="tab"
                aria-selected={active}
                onClick={() => setStyleFilter(styleName)}
                className={`px-3 py-1.5 rounded-xl text-xs font-medium whitespace-nowrap min-h-[36px] transition-colors ${
                  active
                    ? 'bg-white text-slate-900 shadow-xs'
                    : 'text-slate-600 hover:text-slate-900'
                }`}
              >
                {styleName}
              </button>
            );
          })}
        </div>
      </div>

      {/* History List */}
      {filtered.length === 0 ? (
        <div className="glass-card rounded-3xl p-10 text-center">
          <p className="font-display text-base font-semibold text-slate-800">
            {entries.length === 0 ? 'No dictations saved yet' : 'No matching transcripts'}
          </p>
          <p className="text-sm text-slate-500 mt-1">
            {entries.length === 0
              ? 'Tap the floating orb on the edge of your screen to record your first note.'
              : 'Try clearing your search filter or choosing another style.'}
          </p>
        </div>
      ) : (
        <ul className="space-y-4" aria-label="Dictation entries">
          {filtered.map((entry) => {
            const showingRaw = Boolean(showRawIds[entry.id]);
            const isEditing = editingId === entry.id;
            return (
              <li key={entry.id} className="glass-card rounded-3xl p-5 sm:p-6">
                <div className="flex flex-wrap items-center justify-between gap-2 text-xs text-slate-500 mb-3">
                  <span className="font-mono-tabular">
                    {formatTimestamp(entry.createdAt)} · {entry.durationSec}s · {entry.wordCount} words ·{' '}
                    {entry.styleName} · {entry.modelName}
                  </span>

                  <button
                    type="button"
                    onClick={() =>
                      setShowRawIds((prev) => ({
                        ...prev,
                        [entry.id]: !prev[entry.id],
                      }))
                    }
                    className="text-xs font-medium text-sky-700 hover:underline whitespace-nowrap"
                  >
                    {showingRaw ? 'Show Refined' : 'Show Raw'}
                  </button>
                </div>

                {isEditing ? (
                  <div className="space-y-3">
                    <textarea
                      value={editDraft}
                      onChange={(e) => setEditDraft(e.target.value)}
                      rows={3}
                      aria-label="Edit dictation text"
                      className="w-full p-3 rounded-2xl bg-white/90 text-sm text-slate-900 border border-sky-200 focus-visible:outline-2 focus-visible:outline-sky-600"
                    />
                    <div className="flex items-center gap-2">
                      <button
                        type="button"
                        onClick={() => saveEdit(entry.id)}
                        className="px-4 py-2 rounded-xl bg-sky-600 text-white text-xs font-medium min-h-[36px]"
                      >
                        Save Changes
                      </button>
                      <button
                        type="button"
                        onClick={() => setEditingId(null)}
                        className="px-4 py-2 rounded-xl bg-white/80 text-slate-700 text-xs font-medium min-h-[36px]"
                      >
                        Cancel
                      </button>
                    </div>
                  </div>
                ) : (
                  <p className="text-[15px] text-slate-900 leading-relaxed whitespace-pre-line">
                    {showingRaw ? entry.rawText : entry.refinedText}
                  </p>
                )}

                <div className="flex items-center justify-end gap-2 mt-4 pt-3 border-t border-slate-900/6">
                  <button
                    type="button"
                    onClick={() => handleCopy(entry)}
                    aria-label={`Copy transcript from ${formatTimestamp(entry.createdAt)}`}
                    className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-xl bg-white/75 hover:bg-white text-xs font-medium text-slate-800 min-h-[36px]"
                  >
                    {copiedId === entry.id ? (
                      <>
                        <Check className="w-3.5 h-3.5 text-teal-700" />
                        <span>Copied</span>
                      </>
                    ) : (
                      <>
                        <Copy className="w-3.5 h-3.5 text-slate-600" />
                        <span>Copy</span>
                      </>
                    )}
                  </button>

                  {!isEditing ? (
                    <button
                      type="button"
                      onClick={() => startEdit(entry)}
                      aria-label={`Edit transcript from ${formatTimestamp(entry.createdAt)}`}
                      className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-xl bg-white/75 hover:bg-white text-xs font-medium text-slate-800 min-h-[36px]"
                    >
                      <Edit3 className="w-3.5 h-3.5 text-slate-600" />
                      <span>Edit</span>
                    </button>
                  ) : null}

                  <button
                    type="button"
                    onClick={() => onDeleteEntry(entry.id)}
                    aria-label={`Delete transcript from ${formatTimestamp(entry.createdAt)}`}
                    className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-xl bg-white/75 hover:bg-rose-50 text-xs font-medium text-slate-600 hover:text-rose-700 min-h-[36px]"
                  >
                    <Trash2 className="w-3.5 h-3.5" />
                    <span>Delete</span>
                  </button>
                </div>
              </li>
            );
          })}
        </ul>
      )}
    </div>
  );
};
