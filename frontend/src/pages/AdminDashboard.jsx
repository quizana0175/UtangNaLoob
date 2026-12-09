import React, { useState, useEffect } from 'react';
import { adminApi } from '../services/api';

export default function AdminDashboard() {
  const [metrics, setMetrics] = useState(null);
  const [users, setUsers] = useState([]);
  const [parameters, setParameters] = useState([]);
  const [auditLogs, setAuditLogs] = useState([]);
  const [activeTab, setActiveTab] = useState('portfolio');
  const [loading, setLoading] = useState(true);
  const [actionMsg, setActionMsg] = useState(null);
  const [editingParam, setEditingParam] = useState(null);
  const [paramValueInput, setParamValueInput] = useState('');
  const [loadError, setLoadError] = useState('');
  const [busyUserId, setBusyUserId] = useState(null);
  const [savingParam, setSavingParam] = useState(false);
  const [usersPage, setUsersPage] = useState({ page: 0, totalPages: 1, total: 0 });
  const [logsPage, setLogsPage] = useState({ page: 0, totalPages: 1, total: 0 });
  const PAGE_SIZE = 50;

  const loadAllData = async (userPageNo = usersPage.page, logPageNo = logsPage.page) => {
    setLoadError('');
    try {
      const [m, u, p, l] = await Promise.all([
        adminApi.getMetrics(),
        adminApi.getUsers(userPageNo, PAGE_SIZE),
        adminApi.getParameters(),
        adminApi.getAuditLogs(logPageNo, PAGE_SIZE)
      ]);
      setMetrics(m);
      setUsers(u.items);
      setUsersPage({ page: u.page, totalPages: Math.max(1, u.totalPages), total: u.total });
      setParameters(p);
      setAuditLogs(l.items);
      setLogsPage({ page: l.page, totalPages: Math.max(1, l.totalPages), total: l.total });
    } catch (err) {
      setLoadError(err.message || 'Could not load the admin console. Please try again.');
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    loadAllData(0, 0);
  }, []);

  const userLabel = (userId) => {
    const u = users.find((x) => x.id === userId);
    return u ? `${u.firstName} ${u.lastName} (${u.email})` : `user #${userId}`;
  };

  const handleToggleStatus = async (userId, currentStatus) => {
    const locking = currentStatus === 'ACTIVE';
    const ok = window.confirm(locking
      ? `Lock ${userLabel(userId)}? They will be signed out and cannot sign in until the account is activated again.`
      : `Activate ${userLabel(userId)}? They will be able to sign in again.`);
    if (!ok) return;
    setActionMsg(null);
    setBusyUserId(userId);
    try {
      await adminApi.toggleUserStatus(userId);
      setActionMsg({ type: 'success', text: locking ? 'Account locked.' : 'Account activated.' });
      await loadAllData();
    } catch (err) {
      setActionMsg({ type: 'error', text: err.message || 'Failed to toggle user status.' });
    } finally {
      setBusyUserId(null);
    }
  };

  const handleRoleChange = async (userId, newRole) => {
    if (!window.confirm(`Change the role of ${userLabel(userId)} to ${newRole}? This changes what they can see and do.`)) {
      return;
    }
    setActionMsg(null);
    setBusyUserId(userId);
    try {
      await adminApi.updateUserRoles(userId, [newRole]);
      setActionMsg({ type: 'success', text: `User role updated to ${newRole}.` });
      await loadAllData();
    } catch (err) {
      setActionMsg({ type: 'error', text: err.message || 'Failed to update user role.' });
    } finally {
      setBusyUserId(null);
    }
  };

  const handleSaveParam = async () => {
    if (!editingParam || savingParam) return;
    setActionMsg(null);
    setSavingParam(true);
    try {
      await adminApi.updateParameter(editingParam.paramKey, paramValueInput);
      setActionMsg({ type: 'success', text: `Parameter '${editingParam.paramKey}' updated to ${paramValueInput}.` });
      setEditingParam(null);
      await loadAllData();
    } catch (err) {
      setActionMsg({ type: 'error', text: err.message || 'Failed to update parameter.' });
    } finally {
      setSavingParam(false);
    }
  };

  const Pager = ({ state, onPage }) => (
    state.totalPages > 1 ? (
      <div className="flex items-center justify-end gap-2 mt-4 text-xs text-slate-400">
        <span>Page {state.page + 1} of {state.totalPages} ({state.total} total)</span>
        <button type="button" disabled={state.page === 0} onClick={() => onPage(state.page - 1)}
          className="px-3 py-1 rounded-lg border border-slate-700 bg-slate-800 disabled:opacity-40">Previous</button>
        <button type="button" disabled={state.page + 1 >= state.totalPages} onClick={() => onPage(state.page + 1)}
          className="px-3 py-1 rounded-lg border border-slate-700 bg-slate-800 disabled:opacity-40">Next</button>
      </div>
    ) : null
  );

  if (loading) {
    return (
      <div className="max-w-7xl mx-auto px-4 py-16 text-center">
        <div className="w-10 h-10 border-4 border-purple-500 border-t-transparent rounded-full animate-spin mx-auto mb-3"></div>
        <p className="text-slate-400">Loading system administration console...</p>
      </div>
    );
  }

  return (
    <div className="max-w-7xl mx-auto px-4 sm:px-6 lg:px-8 py-8 space-y-8">
      <div className="bg-gradient-to-r from-slate-900 via-purple-950/40 to-slate-900 border border-slate-800 rounded-3xl p-6 sm:p-8 flex flex-col md:flex-row justify-between items-start md:items-center gap-4 shadow-xl">
        <div>
          <div className="flex items-center space-x-3 mb-1">
            <h1 className="text-2xl sm:text-3xl font-extrabold text-white">
              System Administration &amp; Executive Analytics
            </h1>
            <span className="text-xs px-2.5 py-1 rounded font-semibold border bg-purple-500/10 text-purple-400 border-purple-500/30">
              Admin
            </span>
          </div>
          <p className="text-slate-400 text-sm">
            Portfolio risk KPIs (FR-035), RBAC user controls, financial parameters (FR-034), and immutable audit logs (FR-036)
          </p>
        </div>

        <div className="flex bg-slate-950/80 p-1 rounded-xl border border-slate-800">
          {[
            { id: 'portfolio', label: 'Portfolio' },
            { id: 'users', label: `Users (${users.length})` },
            { id: 'parameters', label: 'Parameters' },
            { id: 'logs', label: 'Audit Logs' }
          ].map((tab) => (
            <button
              key={tab.id}
              onClick={() => setActiveTab(tab.id)}
              className={`px-3 py-1.5 rounded-lg text-xs font-semibold transition ${
                activeTab === tab.id ? 'bg-purple-600 text-white' : 'text-slate-400 hover:text-white'
              }`}
            >
              {tab.label}
            </button>
          ))}
        </div>
      </div>

      {loadError && (
        <div role="alert" className="p-4 rounded-xl border text-sm bg-rose-500/10 border-rose-500/30 text-rose-300 flex items-center justify-between gap-3">
          <span>{loadError}</span>
          <button type="button" onClick={() => loadAllData()} className="px-3 py-1 rounded-lg border border-rose-500/40 text-xs">Try again</button>
        </div>
      )}

      {actionMsg && (
        <div className={`p-4 rounded-xl border text-sm flex items-center space-x-3 ${
          actionMsg.type === 'success'
            ? 'bg-emerald-500/10 border-emerald-500/30 text-emerald-300'
            : 'bg-rose-500/10 border-rose-500/30 text-rose-300'
        }`}>
          <span className="font-bold">{actionMsg.type === 'success' ? '✓' : '!'}</span>
          <span>{actionMsg.text}</span>
        </div>
      )}

      {/* Tab 1: Executive Portfolio Analytics (FR-035) */}
      {activeTab === 'portfolio' && (
        <div className="space-y-6">
          <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-5 gap-4">
            <div className="bg-slate-900 border border-slate-800 rounded-2xl p-5 shadow-lg">
              <span className="text-xs font-semibold text-slate-400 uppercase block mb-1">Active Borrowers</span>
              <span className="text-2xl font-black text-emerald-400">{metrics?.totalActiveBorrowers ?? metrics?.verifiedKycCount ?? 0}</span>
              <span className="text-xs text-slate-500 block mt-1">Active lines: {metrics?.activeCreditLines || 0}</span>
            </div>

            <div className="bg-slate-900 border border-slate-800 rounded-2xl p-5 shadow-lg">
              <span className="text-xs font-semibold text-slate-400 uppercase block mb-1">Total Disbursed Capital</span>
              <span className="text-2xl font-black text-blue-400">₱ {Number(metrics?.totalDisbursedFunds || 0).toLocaleString()}</span>
              <span className="text-xs text-slate-500 block mt-1">Active loans: {metrics?.activeLoansCount || 0}</span>
            </div>

            <div className="bg-slate-900 border border-slate-800 rounded-2xl p-5 shadow-lg">
              <span className="text-xs font-semibold text-slate-400 uppercase block mb-1">Total Recovered Capital</span>
              <span className="text-2xl font-black text-emerald-400">₱ {Number(metrics?.totalCollectedPayments || 0).toLocaleString()}</span>
              <span className="text-xs text-slate-500 block mt-1">Recovery rate: {metrics?.repaymentRecoveryRate ?? 100}%</span>
            </div>

            <div className="bg-slate-900 border border-slate-800 rounded-2xl p-5 shadow-lg">
              <span className="text-xs font-semibold text-slate-400 uppercase block mb-1">Outstanding Balance</span>
              <span className="text-2xl font-black text-amber-400">₱ {Number(metrics?.totalOutstandingBalance || 0).toLocaleString()}</span>
              <span className="text-xs text-slate-500 block mt-1">Approved ceiling: ₱{Number(metrics?.totalApprovedCredit || 0).toLocaleString()}</span>
            </div>

            <div className="bg-slate-900 border border-rose-500/20 rounded-2xl p-5 shadow-lg">
              <span className="text-xs font-semibold text-slate-400 uppercase block mb-1">NPL Ratio (Past Due)</span>
              <span className="text-2xl font-black text-rose-400">{metrics?.nonPerformingLoanRatio ?? 0}%</span>
              <span className="text-xs text-slate-500 block mt-1">
                Overdue installments: {metrics?.overdueInstallmentsCount || 0} (&gt;30d NPL: {metrics?.npl30PlusRatio ?? 0}%)
              </span>
            </div>
          </div>

          <div className="grid grid-cols-1 md:grid-cols-3 gap-6">
            <div className="bg-slate-900 border border-slate-800 rounded-2xl p-6 shadow-lg text-center">
              <span className="text-xs text-slate-400 uppercase font-semibold block mb-1">Total Registered Users</span>
              <span className="text-3xl font-extrabold text-white">{metrics?.totalUsers || 0}</span>
            </div>
            <div className="bg-slate-900 border border-slate-800 rounded-2xl p-6 shadow-lg text-center">
              <span className="text-xs text-slate-400 uppercase font-semibold block mb-1">Total Borrowers</span>
              <span className="text-3xl font-extrabold text-emerald-400">{metrics?.totalBorrowers || 0}</span>
            </div>
            <div className="bg-slate-900 border border-slate-800 rounded-2xl p-6 shadow-lg text-center">
              <span className="text-xs text-slate-400 uppercase font-semibold block mb-1">Pending KYC Queue</span>
              <span className="text-3xl font-extrabold text-amber-400">{metrics?.pendingKycCount || 0}</span>
            </div>
          </div>
        </div>
      )}

      {/* Tab 2: User Accounts & Roles Management */}
      {activeTab === 'users' && (
        <div className="bg-slate-900 border border-slate-800 rounded-2xl p-6 shadow-xl">
          <div className="flex items-center justify-between mb-6">
            <div>
              <h2 className="text-lg font-bold text-white">Registered User Accounts &amp; Access Control</h2>
              <p className="text-xs text-slate-400">View registered users, assign roles, and toggle account access</p>
            </div>
            <button onClick={() => loadAllData()} className="px-3 py-1.5 bg-slate-800 hover:bg-slate-700 text-slate-300 rounded-lg text-xs font-medium border border-slate-700 transition">Refresh</button>
          </div>
          <div className="overflow-x-auto">
            <table className="w-full text-left text-sm text-slate-300">
              <thead className="bg-slate-950/60 text-xs uppercase text-slate-400 border-b border-slate-800">
                <tr>
                  <th className="py-3 px-4 font-semibold">User</th>
                  <th className="py-3 px-4 font-semibold">Contact</th>
                  <th className="py-3 px-4 font-semibold">Current Role</th>
                  <th className="py-3 px-4 font-semibold">Status</th>
                  <th className="py-3 px-4 font-semibold">Change Role</th>
                  <th className="py-3 px-4 font-semibold text-right">Access Action</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-slate-800">
                {users.map((u) => {
                  const roleStr = u.roles?.includes('ROLE_ADMIN') ? 'ADMIN'
                    : u.roles?.includes('ROLE_UNDERWRITER') ? 'UNDERWRITER' : 'BORROWER';
                  return (
                    <tr key={u.id} className="hover:bg-slate-800/40 transition">
                      <td className="py-3.5 px-4 font-medium text-white">
                        <div>{u.firstName} {u.lastName}</div>
                        <div className="text-xs text-slate-400">{u.email}</div>
                      </td>
                      <td className="py-3.5 px-4 text-xs">
                        <div>{u.phoneNumber || 'N/A'}</div>
                        <div className="text-slate-400">{u.employmentStatus || 'N/A'}</div>
                      </td>
                      <td className="py-3.5 px-4">
                        <span className={`text-xs px-2.5 py-0.5 rounded font-semibold border ${
                          roleStr === 'ADMIN' ? 'bg-purple-500/10 text-purple-400 border-purple-500/30'
                            : roleStr === 'UNDERWRITER' ? 'bg-blue-500/10 text-blue-400 border-blue-500/30'
                              : 'bg-emerald-500/10 text-emerald-400 border-emerald-500/30'
                        }`}>{roleStr}</span>
                      </td>
                      <td className="py-3.5 px-4">
                        <span className={`text-xs px-2 py-0.5 rounded font-medium ${
                          u.accountStatus === 'ACTIVE' ? 'bg-emerald-500/10 text-emerald-400' : 'bg-rose-500/10 text-rose-400'
                        }`}>{u.accountStatus}</span>
                      </td>
                      <td className="py-3.5 px-4 text-xs">
                        <select
                          value={roleStr}
                          disabled={busyUserId === u.id}
                          onChange={(e) => handleRoleChange(u.id, e.target.value)}
                          className="disabled:opacity-50 px-2.5 py-1 bg-slate-950 border border-slate-700 rounded-lg text-slate-200 text-xs"
                        >
                          <option value="BORROWER">Borrower</option>
                          <option value="UNDERWRITER">Underwriter</option>
                          <option value="ADMIN">Admin</option>
                        </select>
                      </td>
                      <td className="py-3.5 px-4 text-right">
                        <button
                          onClick={() => handleToggleStatus(u.id, u.accountStatus)}
                          disabled={busyUserId === u.id}
                          className={`disabled:opacity-50 disabled:cursor-not-allowed px-3 py-1 rounded-lg text-xs font-semibold border transition ${
                            u.accountStatus === 'ACTIVE'
                              ? 'bg-rose-950/40 text-rose-300 border-rose-800/40 hover:bg-rose-900/60'
                              : 'bg-emerald-950/40 text-emerald-300 border-emerald-800/40 hover:bg-emerald-900/60'
                          }`}
                        >
                          {busyUserId === u.id ? 'Working…' : u.accountStatus === 'ACTIVE' ? 'Lock Account' : 'Activate Account'}
                        </button>
                      </td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
          <Pager state={usersPage} onPage={(n) => loadAllData(n, logsPage.page)} />
        </div>
      )}

      {/* Tab 3: Financial Parameters (FR-034) */}
      {activeTab === 'parameters' && (
        <div className="bg-slate-900 border border-slate-800 rounded-2xl p-6 shadow-xl">
          <div className="flex items-center justify-between mb-6">
            <div>
              <h2 className="text-lg font-bold text-white">System-Wide Financial Parameters Configuration</h2>
              <p className="text-xs text-slate-400">Configure interest rates, late penalties, grace periods, and DTI thresholds</p>
            </div>
            <button onClick={() => loadAllData()} className="px-3 py-1.5 bg-slate-800 hover:bg-slate-700 text-slate-300 rounded-lg text-xs font-medium border border-slate-700 transition">Refresh</button>
          </div>
          <div className="space-y-3">
            {parameters.map((param) => (
              <div key={param.id} className="p-4 rounded-xl bg-slate-950 border border-slate-800 flex flex-col sm:flex-row justify-between items-start sm:items-center gap-4">
                <div className="space-y-1">
                  <div className="flex items-center space-x-2">
                    <span className="text-sm font-bold text-purple-400 font-mono">{param.paramKey}</span>
                    <span className="text-xs px-2 py-0.5 rounded bg-slate-800 text-white font-mono font-bold">{param.paramValue}</span>
                  </div>
                  <p className="text-xs text-slate-400">{param.description}</p>
                  <span className="text-[10px] text-slate-500 block">Last updated by: {param.updatedBy || 'SYSTEM'}</span>
                </div>
                <button
                  onClick={() => { setEditingParam(param); setParamValueInput(param.paramValue); }}
                  className="px-3 py-1.5 bg-slate-800 hover:bg-slate-700 text-purple-300 rounded-lg text-xs font-semibold border border-purple-500/20 transition"
                >
                  Edit Value
                </button>
              </div>
            ))}
          </div>

          {editingParam && (
            <div className="fixed inset-0 z-50 bg-black/80 backdrop-blur-sm flex items-center justify-center p-4">
              <div className="bg-slate-900 border border-slate-800 rounded-2xl max-w-md w-full p-6 shadow-2xl">
                <h3 className="text-lg font-bold text-white mb-2">Edit System Parameter</h3>
                <p className="text-xs text-slate-400 font-mono mb-4">{editingParam.paramKey}</p>
                <div className="space-y-4">
                  <input
                    type="text"
                    value={paramValueInput}
                    onChange={(e) => setParamValueInput(e.target.value)}
                    className="w-full px-3.5 py-2 bg-slate-950 border border-slate-700 rounded-xl text-white font-mono text-sm"
                  />
                  <div className="flex justify-end space-x-3 pt-2">
                    <button type="button" onClick={() => setEditingParam(null)} className="px-4 py-2 bg-slate-800 text-slate-300 rounded-xl text-xs font-semibold">Cancel</button>
                    <button type="button" onClick={handleSaveParam} disabled={savingParam} className="px-4 py-2 bg-purple-600 hover:bg-purple-500 disabled:opacity-50 text-white rounded-xl text-xs font-bold">{savingParam ? 'Saving…' : 'Save Parameter'}</button>
                  </div>
                </div>
              </div>
            </div>
          )}
        </div>
      )}

      {/* Tab 4: Immutable Audit Logs (FR-036) */}
      {activeTab === 'logs' && (
        <div className="bg-slate-900 border border-slate-800 rounded-2xl p-6 shadow-xl">
          <div className="flex items-center justify-between mb-6">
            <div>
              <h2 className="text-lg font-bold text-white">Immutable System Audit Trail</h2>
              <p className="text-xs text-slate-400">Tracks credit limit overrides, loan status transitions, and parameter updates with prior &amp; new values</p>
            </div>
            <button onClick={() => loadAllData()} className="px-3 py-1.5 bg-slate-800 hover:bg-slate-700 text-slate-300 rounded-lg text-xs font-medium border border-slate-700 transition">Refresh</button>
          </div>
          <div className="overflow-x-auto">
            <table className="w-full text-left text-xs text-slate-300">
              <thead className="bg-slate-950/60 uppercase text-slate-400 border-b border-slate-800">
                <tr>
                  <th className="py-3 px-3">Timestamp</th>
                  <th className="py-3 px-3">Action</th>
                  <th className="py-3 px-3">Actor</th>
                  <th className="py-3 px-3">Target</th>
                  <th className="py-3 px-3">Prior → New Value</th>
                  <th className="py-3 px-3">Details</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-slate-800">
                {auditLogs.map((log) => (
                  <tr key={log.id} className="hover:bg-slate-800/40 transition">
                    <td className="py-3 px-3 text-slate-400 whitespace-nowrap">
                      {log.timestamp ? new Date(log.timestamp).toLocaleString() : '—'}
                    </td>
                    <td className="py-3 px-3">
                      <span className="font-mono font-semibold px-2 py-0.5 rounded bg-slate-800 border border-slate-700 text-purple-300">
                        {log.action}
                      </span>
                    </td>
                    <td className="py-3 px-3 text-slate-200 font-medium">{log.performedBy}</td>
                    <td className="py-3 px-3 text-slate-400">{log.targetUser || '—'}</td>
                    <td className="py-3 px-3 font-mono text-[11px]">
                      {log.priorValue || log.newValue ? (
                        <span>
                          <span className="text-slate-400">{log.priorValue || '—'}</span>
                          <span className="text-slate-600 mx-1">→</span>
                          <span className="text-emerald-400">{log.newValue || '—'}</span>
                        </span>
                      ) : '—'}
                    </td>
                    <td className="py-3 px-3 text-slate-300 max-w-xs truncate">{log.details}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          <Pager state={logsPage} onPage={(n) => loadAllData(usersPage.page, n)} />
        </div>
      )}
    </div>
  );
}
