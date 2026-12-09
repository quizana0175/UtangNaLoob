import React, { useState, useEffect } from 'react';
import { underwriterApi } from '../services/api';
import SecureDocumentViewer from '../components/SecureDocumentViewer';

function computeAppendixALimit(monthlyIncome, employmentStatus) {
  const inc = Number(monthlyIncome) || 0;
  let mu = 1.0;
  const emp = (employmentStatus || '').toUpperCase();
  if (emp.includes('GOV') || emp.includes('MULTINATIONAL')) mu = 1.2;
  else if (emp.includes('SELF') || emp.includes('FREELANCE')) mu = 0.8;
  const raw = inc * 0.30 * mu;
  const rounded = Math.min(Math.round(raw / 500) * 500, 50000);
  return Math.max(rounded, 2000);
}

const REJECTION_PRESETS = [
  'Blurry or unreadable government ID image',
  'Expired or invalid government ID submitted',
  'Declared monthly income does not match uploaded proof of income',
  'Missing or incomplete proof of income document'
];

export default function UnderwriterDashboard() {
  const [activeTab, setActiveTab] = useState('queue'); // queue, borrowers, delinquencies
  const [queue, setQueue] = useState([]);
  const [borrowers, setBorrowers] = useState([]);
  const [delinquencies, setDelinquencies] = useState([]);
  const [penaltyLogs, setPenaltyLogs] = useState([]);
  const [loading, setLoading] = useState(true);
  const [selectedApplicant, setSelectedApplicant] = useState(null);
  const [reviewForm, setReviewForm] = useState({
    decision: 'VERIFIED',
    verifiedMonthlyIncome: '',
    approvedCreditLimit: '',
    notesOrRejectionReason: ''
  });
  const [overrideTarget, setOverrideTarget] = useState(null);
  const [overrideForm, setOverrideForm] = useState({ newCreditLimit: '', justification: '' });
  const [actionMsg, setActionMsg] = useState(null);
  const [submitting, setSubmitting] = useState(false);
  const [runningJob, setRunningJob] = useState(null);
  const [loadError, setLoadError] = useState('');

  const loadAll = async () => {
    setLoadError('');
    const failures = [];
    const safe = (label, promise) => promise.catch((err) => {
      failures.push(`${label}: ${err.message}`);
      return [];
    });
    try {
      const [q, b, d, pl] = await Promise.all([
        safe('KYC queue', underwriterApi.getQueue()),
        safe('Borrowers', underwriterApi.getVerifiedBorrowers()),
        safe('Delinquencies', underwriterApi.getDelinquencies()),
        safe('Penalty logs', underwriterApi.getPenaltyLogs())
      ]);
      setQueue(Array.isArray(q) ? q : []);
      setBorrowers(Array.isArray(b) ? b : []);
      setDelinquencies(Array.isArray(d) ? d : []);
      setPenaltyLogs(Array.isArray(pl) ? pl : []);
      if (failures.length) {
        setLoadError(`Some data could not be loaded. ${failures.join(' · ')}`);
      }
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    loadAll();
  }, []);

  const handleOpenReview = (applicant) => {
    setSelectedApplicant(applicant);
    const recLimit = applicant.recommendedCreditLimit || computeAppendixALimit(applicant.monthlyIncome, applicant.employmentStatus);
    setReviewForm({
      decision: 'VERIFIED',
      verifiedMonthlyIncome: applicant.monthlyIncome || '',
      approvedCreditLimit: recLimit,
      notesOrRejectionReason: ''
    });
    setActionMsg(null);
  };

  const handleSubmitReview = async (e) => {
    e.preventDefault();
    if (!selectedApplicant) return;
    if (reviewForm.decision === 'REJECTED' && !reviewForm.notesOrRejectionReason.trim()) {
      setActionMsg({ type: 'error', text: 'An itemized rejection reason is required when rejecting KYC.' });
      return;
    }
    const name = `${selectedApplicant.firstName || ''} ${selectedApplicant.lastName || ''}`.trim() || selectedApplicant.email;
    const confirmText = reviewForm.decision === 'REJECTED'
      ? `Reject the KYC submission of ${name}? This decision is final and the borrower will be notified.`
      : `Approve ${name} with a credit limit of PHP ${Number(reviewForm.approvedCreditLimit || 0).toLocaleString()}?`;
    if (!window.confirm(confirmText)) return;

    setSubmitting(true);
    setActionMsg(null);
    try {
      const payload = {
        decision: reviewForm.decision,
        verifiedMonthlyIncome: parseFloat(reviewForm.verifiedMonthlyIncome) || null,
        approvedCreditLimit: reviewForm.decision === 'VERIFIED' ? parseFloat(reviewForm.approvedCreditLimit) : null,
        notesOrRejectionReason: reviewForm.notesOrRejectionReason || null
      };

      const res = await underwriterApi.reviewApplicant(selectedApplicant.id, payload);
      setActionMsg({ type: 'success', text: res.message });
      setSelectedApplicant(null);
      await loadAll();
    } catch (err) {
      setActionMsg({ type: 'error', text: err.message || 'Failed to submit underwriting review.' });
    } finally {
      setSubmitting(false);
    }
  };

  const handleOverrideSubmit = async (e) => {
    e.preventDefault();
    if (!overrideTarget) return;
    if (!window.confirm(`Change the credit limit to PHP ${Number(overrideForm.newCreditLimit || 0).toLocaleString()}? This is recorded in the audit log.`)) {
      return;
    }
    setSubmitting(true);
    setActionMsg(null);
    try {
      const res = await underwriterApi.overrideCreditLimit(overrideTarget.id, {
        newCreditLimit: parseFloat(overrideForm.newCreditLimit),
        justification: overrideForm.justification
      });
      setActionMsg({ type: 'success', text: res.message });
      setOverrideTarget(null);
      await loadAll();
    } catch (err) {
      setActionMsg({ type: 'error', text: err.message || 'Failed to override credit limit.' });
    } finally {
      setSubmitting(false);
    }
  };

  const handleRunDelinquencyCheck = async () => {
    if (runningJob) return;
    setActionMsg(null);
    setRunningJob('delinquency');
    try {
      const res = await underwriterApi.runDelinquencyCheck();
      setActionMsg({
        type: 'success',
        text: `Delinquency scan complete: ${res.markedOverdue} newly overdue, ${res.penaltiesApplied} penalty updates applied.`
      });
      await loadAll();
    } catch (err) {
      setActionMsg({ type: 'error', text: err.message });
    } finally {
      setRunningJob(null);
    }
  };

  const handleDispatchReminders = async () => {
    if (runningJob) return;
    setActionMsg(null);
    setRunningJob('reminders');
    try {
      const res = await underwriterApi.dispatchReminders();
      setActionMsg({
        type: 'success',
        text: `Due-date reminder job executed (${res.remindersDispatched || 0} live emails sent; sandbox notifications logged).`
      });
    } catch (err) {
      setActionMsg({ type: 'error', text: err.message });
    } finally {
      setRunningJob(null);
    }
  };

  return (
    <div className="max-w-7xl mx-auto px-4 sm:px-6 lg:px-8 py-8 space-y-6">
      {/* Header */}
      <div className="bg-gradient-to-r from-slate-900 via-blue-950/40 to-slate-900 border border-slate-800 rounded-3xl p-6 sm:p-8 flex flex-col md:flex-row justify-between items-start md:items-center gap-4 shadow-xl">
        <div>
          <div className="flex items-center space-x-3 mb-1">
            <h1 className="text-2xl sm:text-3xl font-extrabold text-white">
              Underwriting &amp; Credit Risk Console
            </h1>
            <span className="text-xs px-2.5 py-1 rounded font-semibold border bg-blue-500/10 text-blue-400 border-blue-500/30">
              Loan Officer
            </span>
          </div>
          <p className="text-slate-400 text-sm">
            Chronological KYC vetting, Appendix A scoring &amp; overrides, and automated delinquency audits
          </p>
        </div>

        <div className="flex items-center space-x-3 text-sm">
          <div className="px-4 py-2 bg-slate-950/80 border border-slate-800 rounded-xl text-center">
            <span className="text-xs text-slate-400 block uppercase">KYC Queue</span>
            <span className="text-xl font-black text-amber-400">{queue.length}</span>
          </div>
          <div className="px-4 py-2 bg-slate-950/80 border border-rose-900/40 rounded-xl text-center">
            <span className="text-xs text-slate-400 block uppercase">Overdue</span>
            <span className="text-xl font-black text-rose-400">{delinquencies.length}</span>
          </div>
        </div>
      </div>

      {/* Tabs */}
      <div className="flex flex-wrap gap-2 border-b border-slate-800">
        <button
          onClick={() => setActiveTab('queue')}
          className={`px-4 py-2.5 text-sm font-semibold border-b-2 transition ${
            activeTab === 'queue' ? 'border-emerald-500 text-emerald-400' : 'border-transparent text-slate-400 hover:text-slate-200'
          }`}
        >
          Pending KYC Queue ({queue.length})
        </button>
        <button
          onClick={() => setActiveTab('borrowers')}
          className={`px-4 py-2.5 text-sm font-semibold border-b-2 transition ${
            activeTab === 'borrowers' ? 'border-blue-500 text-blue-400' : 'border-transparent text-slate-400 hover:text-slate-200'
          }`}
        >
          Verified Borrowers &amp; Limits ({borrowers.length})
        </button>
        <button
          onClick={() => setActiveTab('delinquencies')}
          className={`px-4 py-2.5 text-sm font-semibold border-b-2 transition ${
            activeTab === 'delinquencies' ? 'border-rose-500 text-rose-400' : 'border-transparent text-slate-400 hover:text-slate-200'
          }`}
        >
          Delinquent Accounts &amp; Penalty Logs ({delinquencies.length})
        </button>
      </div>

      {loadError && (
        <div role="alert" className="p-4 rounded-xl border text-sm bg-rose-500/10 border-rose-500/30 text-rose-300 flex items-center justify-between gap-3">
          <span>{loadError}</span>
          <button type="button" onClick={loadAll} className="px-3 py-1 rounded-lg border border-rose-500/40 text-xs">Try again</button>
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

      {/* Tab 1: Chronological KYC Queue */}
      {activeTab === 'queue' && (
        <div className="bg-slate-900 border border-slate-800 rounded-2xl p-6 shadow-xl">
          <div className="flex items-center justify-between mb-6">
            <div>
              <h2 className="text-lg font-bold text-white">Pending KYC Submissions Queue (Chronological FIFO)</h2>
              <p className="text-xs text-slate-400">Inspect identity &amp; income documents side-by-side and approve or reject</p>
            </div>
            <button
              onClick={loadAll}
              className="px-3 py-1.5 bg-slate-800 hover:bg-slate-700 text-slate-300 rounded-lg text-xs font-medium border border-slate-700 transition"
            >
              Refresh Queue
            </button>
          </div>

          {loading ? (
            <div className="py-12 text-center text-slate-400">Loading underwriting queue...</div>
          ) : queue.length === 0 ? (
            <div className="py-12 text-center border border-dashed border-slate-800 rounded-xl">
              <div className="text-2xl mb-2 text-emerald-400">✓</div>
              <h3 className="text-base font-semibold text-white">All Caught Up!</h3>
              <p className="text-slate-400 text-xs mt-1">There are no pending applicant KYC verifications in the queue.</p>
            </div>
          ) : (
            <div className="overflow-x-auto">
              <table className="w-full text-left text-sm text-slate-300">
                <thead className="bg-slate-950/60 text-xs uppercase text-slate-400 border-b border-slate-800">
                  <tr>
                    <th className="py-3.5 px-4 font-semibold">Applicant</th>
                    <th className="py-3.5 px-4 font-semibold">Submitted</th>
                    <th className="py-3.5 px-4 font-semibold">Employment</th>
                    <th className="py-3.5 px-4 font-semibold">Declared Income</th>
                    <th className="py-3.5 px-4 font-semibold">Algo Limit</th>
                    <th className="py-3.5 px-4 font-semibold text-right">Action</th>
                  </tr>
                </thead>
                <tbody className="divide-y divide-slate-800">
                  {queue.map((applicant) => {
                    const algoLimit = applicant.recommendedCreditLimit || computeAppendixALimit(applicant.monthlyIncome, applicant.employmentStatus);
                    return (
                      <tr key={applicant.id} className="hover:bg-slate-800/40 transition">
                        <td className="py-4 px-4 font-medium text-white">
                          <div>{applicant.firstName} {applicant.lastName}</div>
                          <div className="text-xs text-slate-400">{applicant.email}</div>
                        </td>
                        <td className="py-4 px-4 text-xs text-slate-400">
                          {applicant.submittedAt ? new Date(applicant.submittedAt).toLocaleString() : '—'}
                        </td>
                        <td className="py-4 px-4 text-xs">
                          <span className="px-2 py-0.5 rounded bg-slate-800 border border-slate-700 text-slate-300">
                            {applicant.employmentStatus || 'EMPLOYED'}
                          </span>
                        </td>
                        <td className="py-4 px-4 font-semibold text-emerald-400">
                          ₱ {(applicant.monthlyIncome || 0).toLocaleString()}
                        </td>
                        <td className="py-4 px-4 font-bold text-white">
                          ₱ {Number(algoLimit).toLocaleString()}
                        </td>
                        <td className="py-4 px-4 text-right">
                          <button
                            onClick={() => handleOpenReview(applicant)}
                            className="px-3.5 py-1.5 bg-blue-600 hover:bg-blue-500 text-white rounded-lg text-xs font-semibold shadow-md transition"
                          >
                            Inspect &amp; Review
                          </button>
                        </td>
                      </tr>
                    );
                  })}
                </tbody>
              </table>
            </div>
          )}
        </div>
      )}

      {/* Tab 2: Verified Borrowers & Manual Credit Limit Override (FR-033 / FR-036) */}
      {activeTab === 'borrowers' && (
        <div className="bg-slate-900 border border-slate-800 rounded-2xl p-6 shadow-xl">
          <div className="mb-4">
            <h2 className="text-lg font-bold text-white">Verified Borrowers &amp; Revolving Credit Limits</h2>
            <p className="text-xs text-slate-400">Override assigned credit limits with mandatory audit justification</p>
          </div>
          <div className="overflow-x-auto">
            <table className="w-full text-left text-xs text-slate-300">
              <thead className="bg-slate-950 uppercase text-slate-400">
                <tr>
                  <th className="p-3">Borrower</th>
                  <th className="p-3">Verified Income</th>
                  <th className="p-3">Assigned Limit</th>
                  <th className="p-3">Utilized</th>
                  <th className="p-3">Available</th>
                  <th className="p-3">Status</th>
                  <th className="p-3 text-right">Action</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-slate-800">
                {borrowers.map((b) => (
                  <tr key={b.id} className="hover:bg-slate-800/40">
                    <td className="p-3 font-semibold text-white">
                      {b.firstName} {b.lastName}
                      <div className="text-slate-400 font-normal">{b.email}</div>
                    </td>
                    <td className="p-3">₱{Number(b.verifiedMonthlyIncome || b.monthlyIncome || 0).toLocaleString()}</td>
                    <td className="p-3 font-bold text-white">₱{Number(b.approvedCreditLimit || 0).toLocaleString()}</td>
                    <td className="p-3 text-amber-400">₱{Number(b.drawnBalance || 0).toLocaleString()}</td>
                    <td className="p-3 text-emerald-400 font-semibold">₱{Number(b.availableBalance || 0).toLocaleString()}</td>
                    <td className="p-3">
                      <span className={`px-2 py-0.5 rounded font-semibold ${
                        b.creditLineStatus === 'ACTIVE' ? 'bg-emerald-500/10 text-emerald-400' : 'bg-rose-500/10 text-rose-400'
                      }`}>
                        {b.creditLineStatus || b.accountStatus}
                      </span>
                    </td>
                    <td className="p-3 text-right">
                      <button
                        onClick={() => {
                          setOverrideTarget(b);
                          setOverrideForm({ newCreditLimit: b.approvedCreditLimit || 10000, justification: '' });
                        }}
                        className="px-3 py-1 bg-slate-800 hover:bg-slate-700 text-blue-300 border border-blue-500/30 rounded-lg font-semibold"
                      >
                        Override Limit
                      </button>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </div>
      )}

      {/* Tab 3: Delinquent Accounts & Penalty Logs */}
      {activeTab === 'delinquencies' && (
        <div className="space-y-6">
          <div className="bg-slate-900 border border-slate-800 rounded-2xl p-6 shadow-xl">
            <div className="flex flex-col sm:flex-row justify-between items-start sm:items-center gap-3 mb-4">
              <div>
                <h2 className="text-lg font-bold text-white">Delinquent &amp; Overdue Accounts</h2>
                <p className="text-xs text-slate-400">Installments past due date + grace period with automated late penalties</p>
              </div>
              <div className="flex flex-wrap gap-2">
                <button
                  onClick={handleDispatchReminders}
                  disabled={Boolean(runningJob)}
                  className="disabled:opacity-50 px-3.5 py-2 bg-slate-800 hover:bg-slate-700 text-slate-200 border border-slate-700 font-semibold rounded-xl text-xs"
                >
                  {runningJob === 'reminders' ? 'Sending reminders…' : 'Dispatch 3d/1d Reminders'}
                </button>
                <button
                  onClick={handleRunDelinquencyCheck}
                  disabled={Boolean(runningJob)}
                  className="disabled:opacity-50 px-4 py-2 bg-amber-500 hover:bg-amber-400 text-slate-950 font-bold rounded-xl text-xs"
                >
                  {runningJob === 'delinquency' ? 'Running check…' : <>Run Overdue &amp; Penalty Check</>}
                </button>
              </div>
            </div>

            {delinquencies.length === 0 ? (
              <div className="py-8 text-center border border-dashed border-slate-800 rounded-xl text-slate-400 text-sm">
                No overdue installments found across active loans.
              </div>
            ) : (
              <div className="overflow-x-auto">
                <table className="w-full text-left text-xs text-slate-300">
                  <thead className="bg-slate-950 uppercase text-slate-400">
                    <tr>
                      <th className="p-3">Borrower</th>
                      <th className="p-3">Loan / Inst #</th>
                      <th className="p-3">Due Date</th>
                      <th className="p-3">Days Overdue</th>
                      <th className="p-3">Base Due</th>
                      <th className="p-3">Penalty Fee</th>
                      <th className="p-3">Total Due</th>
                    </tr>
                  </thead>
                  <tbody className="divide-y divide-slate-800">
                    {delinquencies.map((d) => (
                      <tr key={d.installmentId} className="hover:bg-slate-800/40">
                        <td className="p-3 font-semibold text-white">
                          {d.borrowerName}
                          <div className="text-slate-400 font-normal">{d.borrowerEmail}</div>
                        </td>
                        <td className="p-3">{d.loanReferenceNo || `Loan #${d.loanId}`} • #{d.installmentNumber}</td>
                        <td className="p-3 text-rose-300">{d.dueDate}</td>
                        <td className="p-3">
                          <span className="px-2 py-0.5 rounded bg-rose-500/10 text-rose-400 font-bold">{d.daysOverdue} days</span>
                        </td>
                        <td className="p-3">₱{Number(d.baseDue).toLocaleString()}</td>
                        <td className="p-3 text-rose-400 font-bold">+₱{Number(d.penaltyFee).toFixed(2)}</td>
                        <td className="p-3 text-white font-bold">₱{Number(d.totalDueWithPenalty).toLocaleString()}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            )}
          </div>

          <div className="bg-slate-900 border border-slate-800 rounded-2xl p-6 shadow-xl">
            <h2 className="text-lg font-bold text-white mb-1">Automated Penalty Logs</h2>
            <p className="text-xs text-slate-400 mb-4">System-generated audit entries for late penalty assessments</p>
            {penaltyLogs.length === 0 ? (
              <div className="py-6 text-center text-slate-400 text-sm">No automated penalty logs recorded yet.</div>
            ) : (
              <div className="overflow-x-auto">
                <table className="w-full text-left text-xs text-slate-300">
                  <thead className="bg-slate-950 uppercase text-slate-400">
                    <tr>
                      <th className="p-3">Timestamp</th>
                      <th className="p-3">Borrower</th>
                      <th className="p-3">Details</th>
                    </tr>
                  </thead>
                  <tbody className="divide-y divide-slate-800">
                    {penaltyLogs.map((log, i) => (
                      <tr key={log.id || i} className="hover:bg-slate-800/40">
                        <td className="p-3 text-slate-400 whitespace-nowrap">{log.timestamp ? new Date(log.timestamp).toLocaleString() : '—'}</td>
                        <td className="p-3 font-semibold text-white">{log.targetUser || '—'}</td>
                        <td className="p-3 text-rose-300">{log.details}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            )}
          </div>
        </div>
      )}

      {/* Side-by-Side Document Viewer & Review Modal (FR-032 / FR-033 / FR-009) */}
      {selectedApplicant && (
        <div className="fixed inset-0 z-50 bg-black/80 backdrop-blur-sm flex items-center justify-center p-4 overflow-y-auto">
          <div className="bg-slate-900 border border-slate-800 rounded-3xl max-w-3xl w-full p-6 sm:p-8 shadow-2xl my-8">
            <div className="flex justify-between items-center mb-5 border-b border-slate-800 pb-4">
              <div>
                <h3 className="text-xl font-bold text-white">
                  KYC Document Inspector: {selectedApplicant.firstName} {selectedApplicant.lastName}
                </h3>
                <span className="text-xs text-slate-400">
                  {selectedApplicant.email} • {selectedApplicant.phoneNumber} • {selectedApplicant.employmentStatus} • Declared Income: ₱{Number(selectedApplicant.monthlyIncome || 0).toLocaleString()}/mo
                </span>
              </div>
              <button onClick={() => setSelectedApplicant(null)} className="text-slate-400 hover:text-white text-lg font-bold">✕</button>
            </div>

            <div className="grid grid-cols-1 sm:grid-cols-2 gap-4 mb-6">
              <div className="bg-slate-950 border border-slate-800 rounded-xl p-3">
                <span className="text-xs font-semibold text-emerald-400 block mb-2">
                  Gov&apos;t ID: {selectedApplicant.idType} ({selectedApplicant.idNumber || 'No number'})
                </span>
                <SecureDocumentViewer url={selectedApplicant.idDocumentUrl} label="Government ID" className="w-full h-48" />
              </div>

              <div className="bg-slate-950 border border-slate-800 rounded-xl p-3">
                <span className="text-xs font-semibold text-blue-400 block mb-2">
                  Proof of Income: {selectedApplicant.proofOfIncomeType}
                </span>
                <SecureDocumentViewer url={selectedApplicant.proofOfIncomeUrl} label="Proof of Income" className="w-full h-48" />
              </div>
            </div>

            <form onSubmit={handleSubmitReview} className="space-y-4">
              <div className="grid grid-cols-1 sm:grid-cols-2 gap-4">
                <div>
                  <label className="block text-xs font-semibold text-slate-300 uppercase mb-1">Decision *</label>
                  <select
                    value={reviewForm.decision}
                    onChange={(e) => setReviewForm({ ...reviewForm, decision: e.target.value })}
                    className="w-full px-3.5 py-2.5 bg-slate-950 border border-slate-700 rounded-xl text-white text-sm"
                  >
                    <option value="VERIFIED">Approve &amp; Activate Credit Line</option>
                    <option value="REJECTED">Reject Application</option>
                  </select>
                </div>

                <div>
                  <label className="block text-xs font-semibold text-slate-300 uppercase mb-1">Verified Monthly Income (₱)</label>
                  <input
                    type="number"
                    value={reviewForm.verifiedMonthlyIncome}
                    onChange={(e) => {
                      const inc = parseFloat(e.target.value) || 0;
                      const rec = computeAppendixALimit(inc, selectedApplicant.employmentStatus);
                      setReviewForm({
                        ...reviewForm,
                        verifiedMonthlyIncome: e.target.value,
                        approvedCreditLimit: rec
                      });
                    }}
                    className="w-full px-3.5 py-2.5 bg-slate-950 border border-slate-700 rounded-xl text-white text-sm"
                  />
                </div>
              </div>

              {reviewForm.decision === 'VERIFIED' && (
                <div>
                  <label className="block text-xs font-semibold text-emerald-400 uppercase mb-1">
                    Assigned Revolving Credit Limit (₱) *
                  </label>
                  <input
                    type="number"
                    required
                    min="1000"
                    step="500"
                    value={reviewForm.approvedCreditLimit}
                    onChange={(e) => setReviewForm({ ...reviewForm, approvedCreditLimit: e.target.value })}
                    className="w-full px-3.5 py-2.5 bg-slate-950 border border-emerald-500/50 rounded-xl text-emerald-300 font-bold text-sm"
                  />
                  <p className="text-xs text-slate-400 mt-1">
                    Appendix A algorithmic score (30% DTI × tier multiplier): ₱{computeAppendixALimit(reviewForm.verifiedMonthlyIncome, selectedApplicant.employmentStatus).toLocaleString()}
                  </p>
                </div>
              )}

              {reviewForm.decision === 'REJECTED' && (
                <div>
                  <span className="block text-[11px] font-semibold text-slate-400 uppercase mb-1.5">Quick Rejection Reason Presets</span>
                  <div className="flex flex-wrap gap-1.5 mb-2">
                    {REJECTION_PRESETS.map((preset) => (
                      <button
                        key={preset}
                        type="button"
                        onClick={() => setReviewForm({ ...reviewForm, notesOrRejectionReason: preset })}
                        className="px-2.5 py-1 bg-slate-800 hover:bg-slate-700 text-rose-200 rounded-lg text-[11px] border border-slate-700"
                      >
                        {preset}
                      </button>
                    ))}
                  </div>
                </div>
              )}

              <div>
                <label className="block text-xs font-semibold text-slate-300 uppercase mb-1">
                  {reviewForm.decision === 'REJECTED' ? 'Itemized Rejection Reason *' : 'Underwriter Notes / Override Justification'}
                </label>
                <textarea
                  rows="2"
                  required={reviewForm.decision === 'REJECTED'}
                  value={reviewForm.notesOrRejectionReason}
                  onChange={(e) => setReviewForm({ ...reviewForm, notesOrRejectionReason: e.target.value })}
                  placeholder={reviewForm.decision === 'REJECTED' ? 'Provide itemized rejection feedback...' : 'Optional justification if overriding algorithmic limit...'}
                  className="w-full px-3.5 py-2 bg-slate-950 border border-slate-700 rounded-xl text-white text-sm"
                />
              </div>

              <div className="pt-2 flex justify-end space-x-3">
                <button
                  type="button"
                  onClick={() => setSelectedApplicant(null)}
                  className="px-4 py-2.5 bg-slate-800 hover:bg-slate-700 text-slate-300 rounded-xl text-sm font-semibold"
                >
                  Cancel
                </button>
                <button
                  type="submit"
                  disabled={submitting}
                  className={`px-5 py-2.5 rounded-xl text-sm font-bold shadow-md transition ${
                    reviewForm.decision === 'VERIFIED'
                      ? 'bg-emerald-500 hover:bg-emerald-400 text-slate-950 shadow-emerald-500/20'
                      : 'bg-rose-600 hover:bg-rose-500 text-white shadow-rose-600/20'
                  }`}
                >
                  {submitting ? 'Processing...' : reviewForm.decision === 'VERIFIED' ? 'Confirm Approval' : 'Confirm Rejection'}
                </button>
              </div>
            </form>
          </div>
        </div>
      )}

      {/* Manual Credit Limit Override Modal */}
      {overrideTarget && (
        <div className="fixed inset-0 z-50 bg-black/80 backdrop-blur-sm flex items-center justify-center p-4">
          <div className="bg-slate-900 border border-slate-800 rounded-3xl max-w-md w-full p-6 shadow-2xl">
            <div className="flex justify-between items-center mb-4">
              <h3 className="text-lg font-bold text-white">Override Credit Limit</h3>
              <button onClick={() => setOverrideTarget(null)} className="text-slate-400 hover:text-white font-bold">✕</button>
            </div>
            <p className="text-xs text-slate-400 mb-4">
              {overrideTarget.firstName} {overrideTarget.lastName} ({overrideTarget.email}) • Current Limit: ₱{Number(overrideTarget.approvedCreditLimit || 0).toLocaleString()}
            </p>
            <form onSubmit={handleOverrideSubmit} className="space-y-4">
              <div>
                <label className="block text-xs font-semibold text-slate-300 uppercase mb-1">New Credit Limit (₱) *</label>
                <input
                  type="number"
                  required
                  min="1000"
                  step="500"
                  value={overrideForm.newCreditLimit}
                  onChange={(e) => setOverrideForm({ ...overrideForm, newCreditLimit: e.target.value })}
                  className="w-full px-3.5 py-2.5 bg-slate-950 border border-slate-700 rounded-xl text-white text-sm"
                />
              </div>
              <div>
                <label className="block text-xs font-semibold text-slate-300 uppercase mb-1">Administrative Justification *</label>
                <textarea
                  rows="2"
                  required
                  value={overrideForm.justification}
                  onChange={(e) => setOverrideForm({ ...overrideForm, justification: e.target.value })}
                  placeholder="Reason for overriding algorithmic credit ceiling..."
                  className="w-full px-3.5 py-2 bg-slate-950 border border-slate-700 rounded-xl text-white text-sm"
                />
              </div>
              <div className="flex justify-end gap-2">
                <button type="button" onClick={() => setOverrideTarget(null)} className="px-4 py-2 bg-slate-800 text-slate-300 rounded-xl text-xs">Cancel</button>
                <button type="submit" disabled={submitting} className="px-4 py-2 bg-blue-600 hover:bg-blue-500 text-white font-bold rounded-xl text-xs">
                  {submitting ? 'Saving...' : 'Save Override'}
                </button>
              </div>
            </form>
          </div>
        </div>
      )}
    </div>
  );
}
