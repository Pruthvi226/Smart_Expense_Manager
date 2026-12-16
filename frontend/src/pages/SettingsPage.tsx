import React, { useEffect, useState } from 'react';
import { User, Shield, Download, LogOut, Check, RefreshCw, Lock } from 'lucide-react';
import { useAuth } from '../context/AuthContext';
import { useNotifications } from '../context/NotificationContext';
import { useExpenses } from '../context/ExpenseContext';
import { API_BASE, request, isDemoMode, getToken } from '../services/api';
import { Button, Card, CardHeader } from '../components/ui';
import type { User as UserType } from '../types';

type Section = 'profile' | 'security' | 'export';

export const SettingsPage: React.FC = () => {
  const { user, updateUser, logout } = useAuth();
  const { addNotification } = useNotifications();
  const { expenses, budgets } = useExpenses();

  const [section, setSection] = useState<Section>('profile');
  const [name, setName] = useState(user?.name ?? '');
  const [email, setEmail] = useState(user?.email ?? '');
  const [saving, setSaving] = useState(false);
  const [totpCode, setTotpCode] = useState('');
  const [totpSetup, setTotpSetup] = useState<{ secret: string; provisioningUri: string } | null>(null);
  const [totpEnabled, setTotpEnabled] = useState(false);
  const [deletePassword, setDeletePassword] = useState('');

  useEffect(() => {
    if (isDemoMode()) return;
    void request<{ totpEnabled: boolean }>('/users/security/totp')
      .then(status => setTotpEnabled(status.totpEnabled))
      .catch(() => setTotpEnabled(false));
  }, []);

  const nav: { id: Section; label: string; icon: typeof User }[] = [
    { id: 'profile', label: 'Profile', icon: User },
    { id: 'security', label: 'Security', icon: Shield },
    { id: 'export', label: 'Data export', icon: Download },
  ];

  const saveProfile = async () => {
    if (name.trim().length < 2) {
      addNotification('Invalid name', 'Name must be at least 2 characters.', 'WARNING');
      return;
    }
    setSaving(true);
    try {
      if (isDemoMode()) {
        updateUser({ name: name.trim(), email: email.trim() });
        addNotification('Profile updated', 'Saved locally in demo mode.', 'SUCCESS');
      } else {
        const updated = await request<UserType>('/users/profile', {
          method: 'PUT',
          body: JSON.stringify({ name: name.trim(), email: email.trim() }),
        });
        updateUser(updated);
        addNotification('Profile updated', 'Your account details were saved.', 'SUCCESS');
      }
    } catch {
      addNotification('Save failed', 'Could not update profile. Is the API running?', 'ALERT');
    } finally {
      setSaving(false);
    }
  };

  const exportJson = () => {
    const blob = new Blob([JSON.stringify({ user, expenses, budgets }, null, 2)], {
      type: 'application/json',
    });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = `smartexpense-${new Date().toISOString().slice(0, 10)}.json`;
    a.click();
    URL.revokeObjectURL(url);
    addNotification('Export ready', 'JSON archive downloaded from this session.', 'SUCCESS');
  };

  const exportCsv = () => {
    const headers = ['id', 'title', 'amount', 'category', 'date', 'paymentMethod', 'location'];
    const rows = expenses.map((e) =>
      [e.id, e.title, e.amount, e.category, e.expenseDate, e.paymentMethod ?? '', e.location ?? '']
        .map((v) => `"${String(v).replaceAll('"', '""')}"`)
        .join(','),
    );
    const blob = new Blob([[headers.join(','), ...rows].join('\n')], { type: 'text/csv' });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = `smartexpense-transactions-${new Date().toISOString().slice(0, 10)}.csv`;
    a.click();
    URL.revokeObjectURL(url);
    addNotification('Export ready', `${expenses.length} transactions exported as CSV.`, 'SUCCESS');
  };

  const setupTotp = async () => {
    if (isDemoMode()) {
      addNotification('Demo mode', 'TOTP setup is unavailable in offline demo mode.', 'WARNING');
      return;
    }
    try {
      const result = await request<{ secret: string; provisioningUri: string }>('/users/security/totp/setup', { method: 'POST' });
      setTotpSetup(result);
      addNotification('TOTP setup ready', 'Add the secret to an authenticator app, then verify the first code.', 'INFO');
    } catch (caught) {
      addNotification('TOTP setup failed', caught instanceof Error ? caught.message : 'Unable to start setup.', 'ALERT');
    }
  };

  const verifyTotp = async () => {
    if (!/^\d{6}$/.test(totpCode)) {
      addNotification('Invalid code', 'Enter the six-digit authenticator code.', 'WARNING');
      return;
    }
    try {
      await request('/users/security/totp/enable', {
        method: 'POST',
        body: JSON.stringify({ code: totpCode }),
      });
      setTotpEnabled(true);
      setTotpSetup(null);
      setTotpCode('');
      addNotification('Two-factor enabled', 'Your account now requires an authenticator code at login.', 'SUCCESS');
    } catch (caught) {
      addNotification('Verification failed', caught instanceof Error ? caught.message : 'The code was invalid.', 'ALERT');
    }
  };

  const disableTotp = async () => {
    if (!/^\d{6}$/.test(totpCode)) {
      addNotification('Invalid code', 'Enter the six-digit authenticator code.', 'WARNING');
      return;
    }
    try {
      await request('/users/security/totp/disable', {
        method: 'POST',
        body: JSON.stringify({ code: totpCode }),
      });
      setTotpEnabled(false);
      setTotpCode('');
      addNotification('Two-factor disabled', 'Authenticator codes are no longer required.', 'SUCCESS');
    } catch (caught) {
      addNotification('Disable failed', caught instanceof Error ? caught.message : 'The code was invalid.', 'ALERT');
    }
  };

  const downloadAccountArchive = async () => {
    if (isDemoMode()) {
      addNotification('Demo mode', 'Full account archive is only available for a live account.', 'WARNING');
      return;
    }
    const token = getToken();
    const response = await fetch(`${API_BASE}/users/export`, {
      headers: token ? { Authorization: `Bearer ${token}` } : {},
    });
    if (!response.ok) {
      addNotification('Export failed', 'Could not create the account archive.', 'ALERT');
      return;
    }
    const blob = await response.blob();
    const url = URL.createObjectURL(blob);
    const anchor = document.createElement('a');
    anchor.href = url;
    anchor.download = 'smart-expense-account-export.json';
    anchor.click();
    URL.revokeObjectURL(url);
    addNotification('Archive ready', 'Your complete live account export was downloaded.', 'SUCCESS');
  };

  const deleteAccount = async () => {
    if (!deletePassword) {
      addNotification('Password required', 'Enter your password to confirm account deletion.', 'WARNING');
      return;
    }
    if (!window.confirm('Delete this account permanently? This removes all financial records and cannot be undone.')) return;
    try {
      await request('/users/account', {
        method: 'DELETE',
        body: JSON.stringify({ password: deletePassword }),
      });
      logout();
      window.history.replaceState({}, '', '/');
      window.dispatchEvent(new PopStateEvent('popstate'));
    } catch (caught) {
      addNotification('Deletion failed', caught instanceof Error ? caught.message : 'Password confirmation failed.', 'ALERT');
    }
  };

  return (
    <div className="space-y-6 animate-fade-in pb-12">
      <div>
        <h1 className="text-2xl font-extrabold tracking-tight">Settings</h1>
        <p className="text-xs text-zinc-400 mt-1">Account details, security facts, and local data export.</p>
      </div>

      <div className="flex flex-col md:flex-row gap-6">
        <nav className="md:w-52 shrink-0 space-y-1">
          {nav.map(({ id, label, icon: Icon }) => (
            <button
              key={id}
              type="button"
              onClick={() => setSection(id)}
              className={`w-full flex items-center gap-2 px-3 py-2 rounded-xl text-xs font-semibold ${
                section === id
                  ? 'bg-teal-500/15 text-teal-300 border border-teal-500/30'
                  : 'text-zinc-400 hover:bg-white/5 border border-transparent'
              }`}
            >
              <Icon size={14} />
              {label}
            </button>
          ))}
        </nav>

        <div className="flex-1 space-y-5 min-w-0">
          {section === 'profile' && (
            <Card className="space-y-4">
              <CardHeader title="Profile" subtitle="Updates name and email via PUT /api/v1/users/profile." />
              <label className="block text-xs font-semibold text-zinc-400">
                Name
                <input className="field-input mt-1.5" value={name} onChange={(e) => setName(e.target.value)} />
              </label>
              <label className="block text-xs font-semibold text-zinc-400">
                Email
                <input
                  type="email"
                  className="field-input mt-1.5"
                  value={email}
                  onChange={(e) => setEmail(e.target.value)}
                />
              </label>
              <p className="text-[11px] text-zinc-500">Role: {user?.role ?? '—'}</p>
              <Button onClick={() => void saveProfile()} loading={saving} size="sm">
                {saving ? <RefreshCw size={14} className="animate-spin" /> : <Check size={14} />}
                Save profile
              </Button>
            </Card>
          )}

          {section === 'security' && (
            <Card className="space-y-4">
              <CardHeader
                title="Authentication"
                subtitle="What this API actually implements — not a placeholder toggle."
              />
              <ul className="space-y-3 text-xs text-zinc-300">
                <li className="flex gap-2">
                  <Lock size={14} className="text-teal-300 mt-0.5 shrink-0" />
                  JWT access tokens with refresh-token rotation (`/auth/refresh`).
                </li>
                <li className="flex gap-2">
                  <Lock size={14} className="text-teal-300 mt-0.5 shrink-0" />
                  BCrypt password hashing and lockout after 5 failed login attempts (15 minutes).
                </li>
                <li className="flex gap-2">
                  <Lock size={14} className="text-teal-300 mt-0.5 shrink-0" />
                  Idempotency-Key on writes and token-bucket rate limiting on the API.
                </li>
              </ul>
              <div className="rounded-xl border border-white/10 bg-white/[0.02] p-4 space-y-3">
                <div className="flex items-center justify-between gap-3">
                  <div>
                    <p className="text-sm font-semibold text-white">Authenticator app (TOTP)</p>
                    <p className="text-[11px] text-zinc-500">{totpEnabled ? 'Enabled: a six-digit code is required at login.' : 'Disabled.'}</p>
                  </div>
                  {!totpEnabled && <Button size="sm" onClick={() => void setupTotp()}>Set up</Button>}
                </div>
                {totpSetup && (
                  <div className="space-y-3 border-t border-white/10 pt-3">
                    <p className="text-xs text-zinc-300">Add this secret to your authenticator app:</p>
                    <code className="block break-all rounded-lg bg-black/20 p-3 text-xs text-teal-300">{totpSetup.secret}</code>
                    <p className="text-[11px] text-zinc-500">Provisioning URI: {totpSetup.provisioningUri}</p>
                  </div>
                )}
                {(totpSetup || totpEnabled) && (
                  <div className="flex items-end gap-2">
                    <label className="block flex-1 text-xs text-zinc-400">
                      Six-digit code
                      <input
                        className="field-input mt-1.5"
                        inputMode="numeric"
                        pattern="[0-9]{6}"
                        value={totpCode}
                        onChange={(event) => setTotpCode(event.target.value.replace(/\D/g, '').slice(0, 6))}
                        placeholder="123456"
                      />
                    </label>
                    {totpSetup
                      ? <Button size="sm" onClick={() => void verifyTotp()}>Verify & enable</Button>
                      : <Button variant="danger" size="sm" onClick={() => void disableTotp()}>Disable</Button>}
                  </div>
                )}
              </div>
              <p className="text-[11px] text-zinc-500 leading-relaxed">
                Password changes use the forgot/reset-token flow (`/auth/forgot-password`, `/auth/reset-password`).
              </p>
              <Button variant="danger" size="sm" onClick={logout}>
                <LogOut size={14} />
                Sign out
              </Button>
            </Card>
          )}

          {section === 'export' && (
            <Card className="space-y-4">
              <CardHeader
                title="Account data"
                subtitle="Download a complete live archive or permanently delete this account."
              />
              <div className="flex flex-wrap gap-3">
                <Button size="sm" onClick={() => void downloadAccountArchive()}>
                  <Download size={14} />
                  Complete account archive
                </Button>
                <Button variant="secondary" size="sm" onClick={exportCsv}>
                  Download loaded CSV
                </Button>
                <Button variant="secondary" size="sm" onClick={exportJson}>
                  Download session JSON
                </Button>
              </div>
              <p className="text-[11px] text-zinc-500">
                {expenses.length} expenses · {budgets.length} budgets in memory.
              </p>
              <div className="border-t border-rose-500/20 pt-4 space-y-3">
                <p className="text-sm font-semibold text-rose-300">Delete account</p>
                <p className="text-xs text-zinc-500">Enter your password, then confirm the permanent deletion dialog.</p>
                <input
                  type="password"
                  className="field-input"
                  autoComplete="current-password"
                  value={deletePassword}
                  onChange={(event) => setDeletePassword(event.target.value)}
                  placeholder="Current password"
                />
                <Button variant="danger" size="sm" onClick={() => void deleteAccount()}>
                  Permanently delete account
                </Button>
              </div>
            </Card>
          )}
        </div>
      </div>
    </div>
  );
};
