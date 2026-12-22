// Resolve only narrow follow-ups from the active conversation. Never attach history to Gemini.
export function localQuestion(query: string, previous?: string): string {
  const follow = /^(?:and |what about |how about )?(last month|this month|yesterday|today|(?:the )?last (?:7|30) days)\??$/i.exec(query.trim());
  if (!follow || !previous || /\b(compare|forecast|predict|versus|vs|next|\d{4}|january|february|march|april|may|june|july|august|september|october|november|december)\b/i.test(previous)) return query;
  const base = previous.trim().replace(/[?.!]+$/, '').replace(/\s+(?:(?:in|for|during|over) )?(?:this month|last month|today|yesterday|(?:the )?(?:last|past) \d+ days)$/i, '');
  if (!/\b(spend|spending|spent|income|earned|expenses?|cash flow|statistics|budgets?)\b/i.test(base)) return query;
  const resolved = base + ' ' + follow[1] + '?';
  return resolved.length <= 500 ? resolved : query;
}
