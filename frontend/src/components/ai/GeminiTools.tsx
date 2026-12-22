import { useEffect, useState } from 'react';
import { Sparkles } from 'lucide-react';
import { isDemoMode, request } from '../../services/api';
import type { AiQueryResult } from '../../types';

export function GeminiAction({ disabled, onAsk }: { disabled: boolean; onAsk: () => void }) {
  const [enabled, setEnabled] = useState(false);
  useEffect(() => {
    if (isDemoMode()) return;
    let active = true;
    request<{ gemini: boolean }>('/ai/capabilities')
      .then(result => { if (active) setEnabled(result?.gemini === true); })
      .catch(() => { if (active) setEnabled(false); });
    return () => { active = false; };
  }, []);
  if (isDemoMode()) return <p className="text-xs text-amber-300 mb-2">Demo only · Sign in to analyze recorded expenses.</p>;
  if (!enabled) return <p className="text-xs text-zinc-400 mb-2">Local calculations · Gemini unavailable</p>;
  return (
    <div className="mb-3 space-y-1">
      <button type="button" disabled={disabled} onClick={onAsk}
        className="inline-flex items-center gap-1.5 rounded-lg border border-cyan-400/30 px-3 py-1.5 text-xs font-semibold text-cyan-200 hover:bg-cyan-400/10 disabled:opacity-50">
        <Sparkles size={14} /> Interpret with Gemini
      </button>
      <p className="text-[11px] text-zinc-400">
        This button sends only your typed question to Google. Omit private details. Regular Send stays local.
      </p>
    </div>
  );
}

type Details = Pick<AiQueryResult, 'mode' | 'proposedQuery' | 'matchingExpenses'>;
export function CopilotDetails({ result, disabled, onCalculate }: {
  result: Details; disabled: boolean; onCalculate: (question: string) => void;
}) {
  const proposal = result.proposedQuery;
  return (
    <div className="space-y-2 text-xs text-zinc-300">
      {result.mode === 'GEMINI_PREVIEW' && proposal && (
        <div className="rounded-xl bg-cyan-400/5 border border-cyan-400/20 p-3 space-y-2">
          <p className="text-cyan-300 font-semibold">Gemini interpretation</p>
          <p>{proposal}</p>
          <button type="button" disabled={disabled} onClick={() => onCalculate(proposal)}
            className="rounded-lg bg-cyan-300 text-slate-950 font-semibold px-3 py-2 disabled:opacity-50">
            Calculate locally
          </button>
        </div>
      )}
      {result.mode === 'LOCAL_FALLBACK' && <p className="text-amber-300">No Gemini interpretation available. Used the original question locally.</p>}
      {result.mode === 'RULE_BASED' && <p className="text-zinc-400">Local calculation rules</p>}
      {!!result.matchingExpenses?.length && (
        <details className="border-t border-white/10 pt-2">
          <summary className="cursor-pointer text-cyan-300">Supporting expenses · up to 10 most recent</summary>
          {result.matchingExpenses.map(e => (
            <div key={e.id} className="flex justify-between gap-3 py-1.5">
              <span className="break-words min-w-0">{e.expenseDate} · {e.title}</span>
              <span className="tabular-nums">{Number(e.amount).toFixed(2)}</span>
            </div>
          ))}
        </details>
      )}
    </div>
  );
}
