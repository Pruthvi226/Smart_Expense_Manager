import React, { useEffect, useState } from 'react';
import { Landmark, PiggyBank, Repeat2, Plus } from 'lucide-react';
import { request } from '../services/api';
import { Button, EmptyState, ProgressBar } from '../components/ui';
import { formatCurrency } from '../lib/utils';

interface Account {
  id: number;
  name: string;
  type: string;
  current_balance: number;
  institution?: string;
  is_active: boolean;
}

interface Goal {
  id: number;
  name: string;
  goal_type: string;
  target_amount: number;
  saved_amount: number;
  deadline?: string;
  status: string;
}

interface Recurring {
  id: number;
  name: string;
  type: string;
  amount: number;
  category: string;
  frequency: string;
  next_run_date: string;
  active: boolean;
}

export const PlanningPage: React.FC = () => {
  const [accounts, setAccounts] = useState<Account[]>([]);
  const [goals, setGoals] = useState<Goal[]>([]);
  const [recurring, setRecurring] = useState<Recurring[]>([]);
  const [error, setError] = useState('');
  const [loading, setLoading] = useState(true);

  useEffect(() => {
    const load = async () => {
      setLoading(true);
      setError('');
      try {
        const [accountRows, goalRows, recurringRows] = await Promise.all([
          request<Account[]>('/planning/accounts'),
          request<Goal[]>('/planning/goals'),
          request<Recurring[]>('/planning/recurring'),
        ]);
        setAccounts(accountRows);
        setGoals(goalRows);
        setRecurring(recurringRows);
      } catch (caught) {
        setError(caught instanceof Error ? caught.message : 'Unable to load planning data.');
      } finally {
        setLoading(false);
      }
    };
    void load();
  }, []);

  if (loading) return <p role="status" className="text-zinc-400">Loading accounts and goals…</p>;

  return (
    <div className="space-y-8 animate-fade-in pb-12">
      <div>
        <h1 className="text-2xl font-extrabold text-white">Accounts & Financial Goals</h1>
        <p className="text-sm text-zinc-400 mt-1">Manage manual accounts, transfers, savings targets and recurring payments.</p>
      </div>

      {error && <div role="alert" className="rounded-xl border border-rose-500/30 bg-rose-500/10 p-4 text-sm text-rose-200">{error}</div>}

      <section className="grid grid-cols-1 lg:grid-cols-3 gap-5" aria-labelledby="accounts-heading">
        <div className="lg:col-span-2 glass-card rounded-2xl p-5">
          <div className="flex items-center justify-between mb-4">
            <h2 id="accounts-heading" className="font-bold text-white flex items-center gap-2"><Landmark size={18} className="text-teal-400" /> Accounts</h2>
            <Button size="sm" onClick={() => window.location.assign('/app/settings')}><Plus size={16} /> Manage</Button>
          </div>
          {accounts.length === 0 ? (
            <EmptyState icon={Landmark} title="No accounts yet" description="Create cash, bank, credit card or savings accounts through the planning API." />
          ) : (
            <div className="grid sm:grid-cols-2 gap-3">
              {accounts.map(account => (
                <article key={account.id} className="rounded-xl border border-white/10 bg-white/[0.02] p-4">
                  <p className="text-xs text-zinc-500 uppercase tracking-wider">{account.type}</p>
                  <h3 className="font-semibold text-white mt-1">{account.name}</h3>
                  <p className="text-xl font-extrabold text-teal-300 mt-3">{formatCurrency(account.current_balance)}</p>
                  {account.institution && <p className="text-xs text-zinc-500 mt-1">{account.institution}</p>}
                </article>
              ))}
            </div>
          )}
        </div>

        <aside className="glass-card rounded-2xl p-5">
          <h2 className="font-bold text-white flex items-center gap-2"><Repeat2 size={18} className="text-cyan-400" /> Recurring</h2>
          {recurring.length === 0 ? (
            <p className="text-sm text-zinc-500 mt-4">No recurring payments configured.</p>
          ) : (
            <div className="space-y-3 mt-4">
              {recurring.map(item => (
                <article key={item.id} className="border-b border-white/5 pb-3">
                  <p className="text-sm font-semibold text-white">{item.name}</p>
                  <p className="text-xs text-zinc-400">{formatCurrency(item.amount)} · {item.frequency} · {item.next_run_date}</p>
                </article>
              ))}
            </div>
          )}
        </aside>
      </section>

      <section aria-labelledby="goals-heading">
        <h2 id="goals-heading" className="font-bold text-white flex items-center gap-2 mb-4"><PiggyBank size={18} className="text-emerald-400" /> Savings Goals</h2>
        {goals.length === 0 ? (
          <EmptyState icon={PiggyBank} title="No savings goals" description="Create an emergency fund, education, travel or custom goal." />
        ) : (
          <div className="grid sm:grid-cols-2 lg:grid-cols-3 gap-4">
            {goals.map(goal => {
              const progress = goal.target_amount > 0 ? Math.min(100, (goal.saved_amount / goal.target_amount) * 100) : 0;
              return (
                <article key={goal.id} className="glass-card rounded-2xl p-5">
                  <div className="flex justify-between gap-3">
                    <div>
                      <p className="text-xs text-zinc-500 uppercase tracking-wider">{goal.goal_type}</p>
                      <h3 className="font-semibold text-white mt-1">{goal.name}</h3>
                    </div>
                    <span className="text-xs text-emerald-300">{goal.status}</span>
                  </div>
                  <p className="text-lg font-bold text-white mt-4">{formatCurrency(goal.saved_amount)} <span className="text-xs text-zinc-500">of {formatCurrency(goal.target_amount)}</span></p>
                  <ProgressBar percent={progress} className="mt-3" />
                  {goal.deadline && <p className="text-xs text-zinc-500 mt-3">Deadline: {goal.deadline}</p>}
                </article>
              );
            })}
          </div>
        )}
      </section>
    </div>
  );
};
