import React, { useState } from 'react';
import { Check, Pencil, Plus, Trash2, X } from 'lucide-react';
import type { LibrarySnippet, LibraryStyle, VocabularyTerm } from '../types/tinyflow';

interface LibraryScreenProps {
  snippets: LibrarySnippet[];
  styles: LibraryStyle[];
  vocabulary: VocabularyTerm[];
  onAddSnippet: (trigger: string, expansion: string) => void;
  onUpdateSnippet: (id: string, trigger: string, expansion: string) => void;
  onToggleSnippet: (id: string) => void;
  onDeleteSnippet: (id: string) => void;
  onAddStyle: (name: string, instruction: string) => void;
  onUpdateStyle: (id: string, name: string, instruction: string) => void;
  onDeleteStyle: (id: string) => void;
  onAddVocabulary: (term: string, phoneticHint: string) => void;
  onUpdateVocabulary: (id: string, term: string, phoneticHint: string) => void;
  onDeleteVocabulary: (id: string) => void;
}

type LibrarySection = 'snippets' | 'styles' | 'vocabulary';

export const LibraryScreen: React.FC<LibraryScreenProps> = ({
  snippets,
  styles,
  vocabulary,
  onAddSnippet,
  onUpdateSnippet,
  onToggleSnippet,
  onDeleteSnippet,
  onAddStyle,
  onUpdateStyle,
  onDeleteStyle,
  onAddVocabulary,
  onUpdateVocabulary,
  onDeleteVocabulary,
}) => {
  const [section, setSection] = useState<LibrarySection>('snippets');

  const [trigger, setTrigger] = useState('');
  const [expansion, setExpansion] = useState('');

  const [styleName, setStyleName] = useState('');
  const [styleInstruction, setStyleInstruction] = useState('');

  const [term, setTerm] = useState('');
  const [phoneticHint, setPhoneticHint] = useState('');
  const [formError, setFormError] = useState('');

  const [editingSnippetId, setEditingSnippetId] = useState<string | null>(null);
  const [editTrigger, setEditTrigger] = useState('');
  const [editExpansion, setEditExpansion] = useState('');

  const [editingStyleId, setEditingStyleId] = useState<string | null>(null);
  const [editStyleName, setEditStyleName] = useState('');
  const [editStyleInstruction, setEditStyleInstruction] = useState('');

  const [editingVocabId, setEditingVocabId] = useState<string | null>(null);
  const [editVocabTerm, setEditVocabTerm] = useState('');
  const [editVocabHint, setEditVocabHint] = useState('');

  const [editError, setEditError] = useState('');

  const clearEdits = () => {
    setEditingSnippetId(null);
    setEditingStyleId(null);
    setEditingVocabId(null);
    setEditError('');
  };

  const handleSubmitSnippet = (e: React.FormEvent) => {
    e.preventDefault();
    if (!trigger.trim() || !expansion.trim()) {
      setFormError('Enter both a spoken trigger phrase and its expansion.');
      return;
    }
    onAddSnippet(trigger.trim(), expansion.trim());
    setTrigger('');
    setExpansion('');
    setFormError('');
  };

  const handleSubmitStyle = (e: React.FormEvent) => {
    e.preventDefault();
    if (!styleName.trim() || !styleInstruction.trim()) {
      setFormError('Enter both a style name and formatting instruction.');
      return;
    }
    onAddStyle(styleName.trim(), styleInstruction.trim());
    setStyleName('');
    setStyleInstruction('');
    setFormError('');
  };

  const handleSubmitVocabulary = (e: React.FormEvent) => {
    e.preventDefault();
    if (!term.trim()) {
      setFormError('Enter the canonical spelling of the word or name.');
      return;
    }
    onAddVocabulary(term.trim(), phoneticHint.trim());
    setTerm('');
    setPhoneticHint('');
    setFormError('');
  };

  const startEditSnippet = (snippet: LibrarySnippet) => {
    clearEdits();
    setEditingSnippetId(snippet.id);
    setEditTrigger(snippet.trigger);
    setEditExpansion(snippet.expansion);
  };

  const saveEditSnippet = (id: string) => {
    if (!editTrigger.trim() || !editExpansion.trim()) {
      setEditError('Enter both a spoken trigger phrase and its expansion.');
      return;
    }
    onUpdateSnippet(id, editTrigger.trim(), editExpansion.trim());
    clearEdits();
  };

  const startEditStyle = (style: LibraryStyle) => {
    clearEdits();
    setEditingStyleId(style.id);
    setEditStyleName(style.name);
    setEditStyleInstruction(style.instruction);
  };

  const saveEditStyle = (id: string) => {
    if (!editStyleName.trim() || !editStyleInstruction.trim()) {
      setEditError('Enter both a style name and formatting instruction.');
      return;
    }
    onUpdateStyle(id, editStyleName.trim(), editStyleInstruction.trim());
    clearEdits();
  };

  const startEditVocabulary = (item: VocabularyTerm) => {
    clearEdits();
    setEditingVocabId(item.id);
    setEditVocabTerm(item.term);
    setEditVocabHint(item.phoneticHint);
  };

  const saveEditVocabulary = (id: string) => {
    if (!editVocabTerm.trim()) {
      setEditError('Enter the preferred spelling of the term.');
      return;
    }
    onUpdateVocabulary(id, editVocabTerm.trim(), editVocabHint.trim());
    clearEdits();
  };

  return (
    <div className="space-y-6">
      <header className="flex flex-col sm:flex-row sm:items-end sm:justify-between gap-3">
        <div>
          <h1 className="font-display text-2xl sm:text-3xl font-semibold tracking-tight text-slate-900">
            Library
          </h1>
          <p className="text-sm text-slate-600 mt-1">
            Voice shortcuts, AI formatting styles, and custom spelling vocabulary.
          </p>
        </div>

        <div
          className="flex items-center gap-1 p-1 rounded-2xl glass-card self-start sm:self-auto"
          role="tablist"
          aria-label="Library sections"
        >
          {(
            [
              { id: 'snippets', label: `Snippets (${snippets.length})` },
              { id: 'styles', label: `Styles (${styles.length})` },
              { id: 'vocabulary', label: `Vocabulary (${vocabulary.length})` },
            ] as const
          ).map((tab) => {
            const active = section === tab.id;
            return (
              <button
                key={tab.id}
                type="button"
                role="tab"
                aria-selected={active}
                onClick={() => {
                  setSection(tab.id);
                  setFormError('');
                  clearEdits();
                }}
                className={`px-3.5 py-2 rounded-xl text-xs font-medium min-h-[38px] whitespace-nowrap transition-colors ${
                  active
                    ? 'bg-white text-slate-900 shadow-xs'
                    : 'text-slate-600 hover:text-slate-900'
                }`}
              >
                {tab.label}
              </button>
            );
          })}
        </div>
      </header>

      {section === 'snippets' ? (
        <div className="grid grid-cols-1 lg:grid-cols-12 gap-6 items-start">
          <form
            onSubmit={handleSubmitSnippet}
            className="lg:col-span-5 glass-card rounded-3xl p-5 sm:p-6 space-y-4"
          >
            <h2 className="font-display text-base font-semibold text-slate-900">
              Add Voice Snippet
            </h2>
            <div>
              <label htmlFor="snippet-trigger" className="block text-xs font-medium text-slate-700 mb-1.5">
                Spoken Trigger Phrase
              </label>
              <input
                id="snippet-trigger"
                type="text"
                value={trigger}
                onChange={(e) => setTrigger(e.target.value)}
                placeholder="e.g. insert zoom link"
                className="w-full px-3.5 py-2.5 rounded-2xl bg-white/85 text-sm text-slate-900 border border-white focus-visible:outline-2 focus-visible:outline-sky-600"
              />
            </div>
            <div>
              <label htmlFor="snippet-expansion" className="block text-xs font-medium text-slate-700 mb-1.5">
                Expands To
              </label>
              <textarea
                id="snippet-expansion"
                rows={3}
                value={expansion}
                onChange={(e) => setExpansion(e.target.value)}
                placeholder="https://meet.tinyflow.app/room"
                className="w-full px-3.5 py-2.5 rounded-2xl bg-white/85 text-sm text-slate-900 border border-white focus-visible:outline-2 focus-visible:outline-sky-600"
              />
            </div>
            {formError ? <p className="text-xs text-rose-600">{formError}</p> : null}
            <button
              type="submit"
              className="w-full inline-flex items-center justify-center gap-2 px-4 py-2.5 rounded-2xl bg-sky-600 hover:bg-sky-700 text-white text-sm font-medium min-h-[44px] transition-colors"
            >
              <Plus className="w-4 h-4" />
              <span>Save Snippet</span>
            </button>
          </form>

          <div className="lg:col-span-7 space-y-3">
            {snippets.map((snippet) => {
              const isEditing = editingSnippetId === snippet.id;
              return (
                <div
                  key={snippet.id}
                  className="glass-card rounded-3xl p-4 sm:p-5"
                >
                  {isEditing ? (
                    <div className="space-y-3">
                      <div>
                        <label
                          htmlFor={`edit-snippet-trigger-${snippet.id}`}
                          className="block text-xs font-medium text-slate-700 mb-1"
                        >
                          Spoken Trigger Phrase
                        </label>
                        <input
                          id={`edit-snippet-trigger-${snippet.id}`}
                          type="text"
                          value={editTrigger}
                          onChange={(e) => setEditTrigger(e.target.value)}
                          className="w-full px-3.5 py-2 rounded-2xl bg-white/90 text-sm text-slate-900 border border-white focus-visible:outline-2 focus-visible:outline-sky-600"
                        />
                      </div>
                      <div>
                        <label
                          htmlFor={`edit-snippet-expansion-${snippet.id}`}
                          className="block text-xs font-medium text-slate-700 mb-1"
                        >
                          Expands To
                        </label>
                        <textarea
                          id={`edit-snippet-expansion-${snippet.id}`}
                          rows={2}
                          value={editExpansion}
                          onChange={(e) => setEditExpansion(e.target.value)}
                          className="w-full px-3.5 py-2 rounded-2xl bg-white/90 text-sm text-slate-900 border border-white focus-visible:outline-2 focus-visible:outline-sky-600"
                        />
                      </div>
                      {editError ? <p className="text-xs text-rose-600">{editError}</p> : null}
                      <div className="flex items-center justify-end gap-2">
                        <button
                          type="button"
                          onClick={clearEdits}
                          className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-xl bg-white/75 hover:bg-white text-xs font-medium text-slate-700 min-h-[36px]"
                        >
                          <X className="w-3.5 h-3.5" />
                          <span>Cancel</span>
                        </button>
                        <button
                          type="button"
                          onClick={() => saveEditSnippet(snippet.id)}
                          className="inline-flex items-center gap-1.5 px-3.5 py-1.5 rounded-xl bg-sky-600 hover:bg-sky-700 text-xs font-medium text-white min-h-[36px]"
                        >
                          <Check className="w-3.5 h-3.5" />
                          <span>Save Changes</span>
                        </button>
                      </div>
                    </div>
                  ) : (
                    <div className="flex items-start justify-between gap-4">
                      <div className="min-w-0 flex-1">
                        <p className="text-sm font-semibold text-slate-900">
                          “{snippet.trigger}”
                        </p>
                        <p className="text-sm text-slate-600 mt-1 break-words">
                          {snippet.expansion}
                        </p>
                      </div>
                      <div className="flex items-center gap-1.5 shrink-0">
                        <button
                          type="button"
                          role="switch"
                          aria-checked={snippet.enabled}
                          aria-label={`Toggle snippet ${snippet.trigger}`}
                          onClick={() => onToggleSnippet(snippet.id)}
                          className={`relative w-11 h-6 rounded-full transition-colors mr-1 ${
                            snippet.enabled ? 'bg-sky-600' : 'bg-slate-300'
                          }`}
                        >
                          <span
                            className={`block w-4 h-4 rounded-full bg-white shadow-sm transition-transform ${
                              snippet.enabled ? 'translate-x-6' : 'translate-x-1'
                            }`}
                          />
                        </button>
                        <button
                          type="button"
                          onClick={() => startEditSnippet(snippet)}
                          aria-label={`Edit snippet ${snippet.trigger}`}
                          className="p-2 rounded-xl text-slate-500 hover:text-sky-700 hover:bg-white/70 min-h-[40px] min-w-[40px] flex items-center justify-center"
                        >
                          <Pencil className="w-4 h-4" />
                        </button>
                        <button
                          type="button"
                          onClick={() => onDeleteSnippet(snippet.id)}
                          aria-label={`Delete snippet ${snippet.trigger}`}
                          className="p-2 rounded-xl text-slate-500 hover:text-rose-700 hover:bg-white/70 min-h-[40px] min-w-[40px] flex items-center justify-center"
                        >
                          <Trash2 className="w-4 h-4" />
                        </button>
                      </div>
                    </div>
                  )}
                </div>
              );
            })}
          </div>
        </div>
      ) : null}

      {section === 'styles' ? (
        <div className="grid grid-cols-1 lg:grid-cols-12 gap-6 items-start">
          <form
            onSubmit={handleSubmitStyle}
            className="lg:col-span-5 glass-card rounded-3xl p-5 sm:p-6 space-y-4"
          >
            <h2 className="font-display text-base font-semibold text-slate-900">
              Add Formatting Style
            </h2>
            <div>
              <label htmlFor="style-name" className="block text-xs font-medium text-slate-700 mb-1.5">
                Style Name
              </label>
              <input
                id="style-name"
                type="text"
                value={styleName}
                onChange={(e) => setStyleName(e.target.value)}
                placeholder="e.g. Concise Slack Update"
                className="w-full px-3.5 py-2.5 rounded-2xl bg-white/85 text-sm text-slate-900 border border-white focus-visible:outline-2 focus-visible:outline-sky-600"
              />
            </div>
            <div>
              <label htmlFor="style-instruction" className="block text-xs font-medium text-slate-700 mb-1.5">
                Refinement Prompt
              </label>
              <textarea
                id="style-instruction"
                rows={3}
                value={styleInstruction}
                onChange={(e) => setStyleInstruction(e.target.value)}
                placeholder="Summarize into two direct sentences with active verbs."
                className="w-full px-3.5 py-2.5 rounded-2xl bg-white/85 text-sm text-slate-900 border border-white focus-visible:outline-2 focus-visible:outline-sky-600"
              />
            </div>
            {formError ? <p className="text-xs text-rose-600">{formError}</p> : null}
            <button
              type="submit"
              className="w-full inline-flex items-center justify-center gap-2 px-4 py-2.5 rounded-2xl bg-sky-600 hover:bg-sky-700 text-white text-sm font-medium min-h-[44px] transition-colors"
            >
              <Plus className="w-4 h-4" />
              <span>Save Style</span>
            </button>
          </form>

          <div className="lg:col-span-7 space-y-3">
            {styles.map((style) => {
              const isEditing = editingStyleId === style.id;
              return (
                <div
                  key={style.id}
                  className="glass-card rounded-3xl p-4 sm:p-5"
                >
                  {isEditing ? (
                    <div className="space-y-3">
                      <div>
                        <label
                          htmlFor={`edit-style-name-${style.id}`}
                          className="block text-xs font-medium text-slate-700 mb-1"
                        >
                          Style Name
                        </label>
                        <input
                          id={`edit-style-name-${style.id}`}
                          type="text"
                          value={editStyleName}
                          onChange={(e) => setEditStyleName(e.target.value)}
                          className="w-full px-3.5 py-2 rounded-2xl bg-white/90 text-sm text-slate-900 border border-white focus-visible:outline-2 focus-visible:outline-sky-600"
                        />
                      </div>
                      <div>
                        <label
                          htmlFor={`edit-style-instruction-${style.id}`}
                          className="block text-xs font-medium text-slate-700 mb-1"
                        >
                          Refinement Prompt
                        </label>
                        <textarea
                          id={`edit-style-instruction-${style.id}`}
                          rows={2}
                          value={editStyleInstruction}
                          onChange={(e) => setEditStyleInstruction(e.target.value)}
                          className="w-full px-3.5 py-2 rounded-2xl bg-white/90 text-sm text-slate-900 border border-white focus-visible:outline-2 focus-visible:outline-sky-600"
                        />
                      </div>
                      {editError ? <p className="text-xs text-rose-600">{editError}</p> : null}
                      <div className="flex items-center justify-end gap-2">
                        <button
                          type="button"
                          onClick={clearEdits}
                          className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-xl bg-white/75 hover:bg-white text-xs font-medium text-slate-700 min-h-[36px]"
                        >
                          <X className="w-3.5 h-3.5" />
                          <span>Cancel</span>
                        </button>
                        <button
                          type="button"
                          onClick={() => saveEditStyle(style.id)}
                          className="inline-flex items-center gap-1.5 px-3.5 py-1.5 rounded-xl bg-sky-600 hover:bg-sky-700 text-xs font-medium text-white min-h-[36px]"
                        >
                          <Check className="w-3.5 h-3.5" />
                          <span>Save Changes</span>
                        </button>
                      </div>
                    </div>
                  ) : (
                    <div className="flex items-start justify-between gap-4">
                      <div className="min-w-0 flex-1">
                        <p className="text-sm font-semibold text-slate-900">
                          {style.name}
                          {style.isDefault ? (
                            <span className="ml-2 text-xs font-normal text-slate-500">· Built-in</span>
                          ) : null}
                        </p>
                        <p className="text-sm text-slate-600 mt-1">{style.instruction}</p>
                      </div>
                      <div className="flex items-center gap-1 shrink-0">
                        <button
                          type="button"
                          onClick={() => startEditStyle(style)}
                          aria-label={`Edit style ${style.name}`}
                          className="p-2 rounded-xl text-slate-500 hover:text-sky-700 hover:bg-white/70 min-h-[40px] min-w-[40px] flex items-center justify-center"
                        >
                          <Pencil className="w-4 h-4" />
                        </button>
                        {!style.isDefault ? (
                          <button
                            type="button"
                            onClick={() => onDeleteStyle(style.id)}
                            aria-label={`Delete style ${style.name}`}
                            className="p-2 rounded-xl text-slate-500 hover:text-rose-700 hover:bg-white/70 min-h-[40px] min-w-[40px] flex items-center justify-center"
                          >
                            <Trash2 className="w-4 h-4" />
                          </button>
                        ) : null}
                      </div>
                    </div>
                  )}
                </div>
              );
            })}
          </div>
        </div>
      ) : null}

      {section === 'vocabulary' ? (
        <div className="grid grid-cols-1 lg:grid-cols-12 gap-6 items-start">
          <form
            onSubmit={handleSubmitVocabulary}
            className="lg:col-span-5 glass-card rounded-3xl p-5 sm:p-6 space-y-4"
          >
            <h2 className="font-display text-base font-semibold text-slate-900">
              Add Personal Term
            </h2>
            <div>
              <label htmlFor="vocab-term" className="block text-xs font-medium text-slate-700 mb-1.5">
                Preferred Spelling
              </label>
              <input
                id="vocab-term"
                type="text"
                value={term}
                onChange={(e) => setTerm(e.target.value)}
                placeholder="e.g. RoomDatabase"
                className="w-full px-3.5 py-2.5 rounded-2xl bg-white/85 text-sm text-slate-900 border border-white focus-visible:outline-2 focus-visible:outline-sky-600"
              />
            </div>
            <div>
              <label htmlFor="vocab-hint" className="block text-xs font-medium text-slate-700 mb-1.5">
                Spoken Variants (comma-separated, optional)
              </label>
              <input
                id="vocab-hint"
                type="text"
                value={phoneticHint}
                onChange={(e) => setPhoneticHint(e.target.value)}
                placeholder="e.g. room database, room db"
                className="w-full px-3.5 py-2.5 rounded-2xl bg-white/85 text-sm text-slate-900 border border-white focus-visible:outline-2 focus-visible:outline-sky-600"
              />
            </div>
            {formError ? <p className="text-xs text-rose-600">{formError}</p> : null}
            <button
              type="submit"
              className="w-full inline-flex items-center justify-center gap-2 px-4 py-2.5 rounded-2xl bg-sky-600 hover:bg-sky-700 text-white text-sm font-medium min-h-[44px] transition-colors"
            >
              <Plus className="w-4 h-4" />
              <span>Save Term</span>
            </button>
          </form>

          <div className="lg:col-span-7 space-y-3">
            {vocabulary.map((item) => {
              const isEditing = editingVocabId === item.id;
              return (
                <div
                  key={item.id}
                  className="glass-card rounded-3xl p-4 sm:p-5"
                >
                  {isEditing ? (
                    <div className="space-y-3">
                      <div>
                        <label
                          htmlFor={`edit-vocab-term-${item.id}`}
                          className="block text-xs font-medium text-slate-700 mb-1"
                        >
                          Preferred Spelling
                        </label>
                        <input
                          id={`edit-vocab-term-${item.id}`}
                          type="text"
                          value={editVocabTerm}
                          onChange={(e) => setEditVocabTerm(e.target.value)}
                          className="w-full px-3.5 py-2 rounded-2xl bg-white/90 text-sm text-slate-900 border border-white focus-visible:outline-2 focus-visible:outline-sky-600"
                        />
                      </div>
                      <div>
                        <label
                          htmlFor={`edit-vocab-hint-${item.id}`}
                          className="block text-xs font-medium text-slate-700 mb-1"
                        >
                          Spoken Variants (comma-separated, optional)
                        </label>
                        <input
                          id={`edit-vocab-hint-${item.id}`}
                          type="text"
                          value={editVocabHint}
                          onChange={(e) => setEditVocabHint(e.target.value)}
                          className="w-full px-3.5 py-2 rounded-2xl bg-white/90 text-sm text-slate-900 border border-white focus-visible:outline-2 focus-visible:outline-sky-600"
                        />
                      </div>
                      {editError ? <p className="text-xs text-rose-600">{editError}</p> : null}
                      <div className="flex items-center justify-end gap-2">
                        <button
                          type="button"
                          onClick={clearEdits}
                          className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-xl bg-white/75 hover:bg-white text-xs font-medium text-slate-700 min-h-[36px]"
                        >
                          <X className="w-3.5 h-3.5" />
                          <span>Cancel</span>
                        </button>
                        <button
                          type="button"
                          onClick={() => saveEditVocabulary(item.id)}
                          className="inline-flex items-center gap-1.5 px-3.5 py-1.5 rounded-xl bg-sky-600 hover:bg-sky-700 text-xs font-medium text-white min-h-[36px]"
                        >
                          <Check className="w-3.5 h-3.5" />
                          <span>Save Changes</span>
                        </button>
                      </div>
                    </div>
                  ) : (
                    <div className="flex items-center justify-between gap-4">
                      <div className="min-w-0 flex-1">
                        <p className="text-sm font-semibold text-slate-900">{item.term}</p>
                        {item.phoneticHint ? (
                          <p className="text-xs text-slate-500 mt-0.5">
                            Matches: {item.phoneticHint}
                          </p>
                        ) : null}
                      </div>
                      <div className="flex items-center gap-1 shrink-0">
                        <button
                          type="button"
                          onClick={() => startEditVocabulary(item)}
                          aria-label={`Edit vocabulary term ${item.term}`}
                          className="p-2 rounded-xl text-slate-500 hover:text-sky-700 hover:bg-white/70 min-h-[40px] min-w-[40px] flex items-center justify-center"
                        >
                          <Pencil className="w-4 h-4" />
                        </button>
                        <button
                          type="button"
                          onClick={() => onDeleteVocabulary(item.id)}
                          aria-label={`Delete vocabulary term ${item.term}`}
                          className="p-2 rounded-xl text-slate-500 hover:text-rose-700 hover:bg-white/70 min-h-[40px] min-w-[40px] flex items-center justify-center"
                        >
                          <Trash2 className="w-4 h-4" />
                        </button>
                      </div>
                    </div>
                  )}
                </div>
              );
            })}
          </div>
        </div>
      ) : null}
    </div>
  );
};
