import React, { useState, useEffect } from 'react';
import { useAuth } from '../context/AuthContext';
import { borrowerApi, checkoutApi } from '../services/api';
import SecureDocumentViewer from '../components/SecureDocumentViewer';
import PaymentReceiptModal from '../components/PaymentReceiptModal';

export default function BorrowerDashboard({ onNavigate }) {
  const { user } = useAuth();
  const [profile, setProfile] = useState(null);
  const [loans, setLoans] = useState([]);
  const [payments, setPayments] = useState([]);
  const [receiptFor, setReceiptFor] = useState(null);
  const [alerts, setAlerts] = useState([]);
  const [notifications, setNotifications] = useState([]);
  const [loanConfig, setLoanConfig] = useState({
    monthlyInterestRate: 0.02,
    processingFeeRate: 0.015,
    minLoanAmount: 1000,
    gracePeriodDays: 3,
    dailyLatePenaltyRate: 0.005
  });
  const [loading, setLoading] = useState(true);
  const [actionMsg, setActionMsg] = useState(null);

  // Multi-Step KYC Wizard (FR-005 / FR-006 / FR-007)
  const [showKycModal, setShowKycModal] = useState(false);
  const [kycStep, setKycStep] = useState(1);
  const [kycForm, setKycForm] = useState({
    phoneNumber: '',
    dateOfBirth: '',
    address: '',
    employmentStatus: 'EMPLOYED',
    monthlyIncome: 35000,
    idType: 'UMID',
    idNumber: '',
    idDocumentUrl: '',
    idDocumentPublicId: '',
    proofOfIncomeType: 'PAYSLIP',
    proofOfIncomeUrl: '',
    proofOfIncomePublicId: ''
  });
  const [uploadingIdDoc, setUploadingIdDoc] = useState(false);
  const [uploadingIncomeDoc, setUploadingIncomeDoc] = useState(false);
  const [isSubmittingKyc, setIsSubmittingKyc] = useState(false);

  // Loan Simulator & Request Modal (FR-014 / FR-015 / FR-017)
  const [showLoanModal, setShowLoanModal] = useState(false);
  const [loanForm, setLoanForm] = useState({
    amount: 5000,
    installmentTermMonths: 3,
    repaymentFrequency: 'MONTHLY',
    loanPurpose: 'Personal / Emergency Cash Advance',
    disbursementChannel: 'GCASH',
    disbursementAccount: ''
  });
  const [simulation, setSimulation] = useState(null);
  const [simulating, setSimulating] = useState(false);
  const [isSubmittingLoan, setIsSubmittingLoan] = useState(false);

  // Hosted Checkout / Repayment Modal (FR-018)
  const [selectedInstallment, setSelectedInstallment] = useState(null);
  const [selectedLoan, setSelectedLoan] = useState(null);
  const [payMethod, setPayMethod] = useState('GCASH');
  const [isSubmittingPayment, setIsSubmittingPayment] = useState(false);

  // Notifications Inbox Toggle
  const [showNotifications, setShowNotifications] = useState(false);

  const loadData = async () => {
    try {
      const synced = await checkoutApi.sync().catch(() => null);
      const [prof, userLoans, userPayments, userAlerts, cfg, userNotifs] = await Promise.all([
        borrowerApi.getDashboard(),
        borrowerApi.getMyLoans().catch(() => []),
        borrowerApi.getPaymentHistory().catch(() => []),
        borrowerApi.getAlerts().catch(() => []),
        borrowerApi.getConfig().catch(() => null),
        borrowerApi.getNotifications().catch(() => [])
      ]);
      setProfile(prof);
      setLoans(Array.isArray(userLoans) ? userLoans : []);
      setPayments(Array.isArray(userPayments) ? userPayments : []);
      // A payment confirmed just now (e.g. back from Stripe): show its receipt.
      const newRefs = synced?.references || [];
      const justPaid = newRefs.length && Array.isArray(userPayments) ? userPayments.find((x) => newRefs.includes(x.transactionReference)) : null;
      if (justPaid) setReceiptFor(justPaid);
      setAlerts(Array.isArray(userAlerts) ? userAlerts : []);
      setNotifications(Array.isArray(userNotifs) ? userNotifs : []);
      if (cfg) setLoanConfig(cfg);
      setKycForm((prev) => ({
        ...prev,
        phoneNumber: prof.phoneNumber || prev.phoneNumber,
        dateOfBirth: prof.dateOfBirth || prev.dateOfBirth,
        address: prof.address || prev.address,
        employmentStatus: prof.employmentStatus || prev.employmentStatus,
        monthlyIncome: prof.monthlyIncome || prev.monthlyIncome,
        idType: prof.idType || prev.idType,
        idNumber: prof.idNumber || prev.idNumber,
        idDocumentUrl: prof.idDocumentUrl || prev.idDocumentUrl,
        idDocumentPublicId: prof.idDocumentPublicId || prev.idDocumentPublicId,
        proofOfIncomeType: prof.proofOfIncomeType || prev.proofOfIncomeType,
        proofOfIncomeUrl: prof.proofOfIncomeUrl || prev.proofOfIncomeUrl,
        proofOfIncomePublicId: prof.proofOfIncomePublicId || prev.proofOfIncomePublicId
      }));
      setLoanForm((prev) => ({
        ...prev,
        disbursementAccount: prev.disbursementAccount || prof.phoneNumber || ''
      }));
    } catch (err) {
      console.error('Failed to load borrower data:', err);
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    loadData();
  }, []);

  // Server-side deterministic amortization simulation whenever loan simulator changes (FR-015)
  useEffect(() => {
    if (!showLoanModal) return;
    const minLoan = Number(loanConfig?.minLoanAmount) || 1000;
    if (Number(loanForm.amount) < minLoan) {
      setSimulation(null);
      return;
    }
    let cancelled = false;
    setSimulating(true);
    borrowerApi.simulateLoan({
      amount: Number(loanForm.amount),
      installmentTermMonths: Number(loanForm.installmentTermMonths),
      repaymentFrequency: loanForm.repaymentFrequency
    })
      .then((res) => { if (!cancelled) setSimulation(res); })
      .catch(() => { if (!cancelled) setSimulation(null); })
      .finally(() => { if (!cancelled) setSimulating(false); });
    return () => { cancelled = true; };
  }, [showLoanModal, loanForm.amount, loanForm.installmentTermMonths, loanForm.repaymentFrequency, loanConfig]);

  const handleFileUpload = async (file, docCategory) => {
    if (!file) return;
    if (file.size > 5 * 1024 * 1024) {
      setActionMsg({ type: 'error', text: 'File exceeds the 5MB maximum size limit (FR-006).' });
      return;
    }
    const isId = docCategory === 'ID_DOCUMENT';
    if (isId) setUploadingIdDoc(true);
    else setUploadingIncomeDoc(true);
    setActionMsg(null);
    try {
      const uploaded = await borrowerApi.uploadKycDocument(file, docCategory);
      if (isId) {
        setKycForm((prev) => ({ ...prev, idDocumentUrl: uploaded.url, idDocumentPublicId: uploaded.publicId }));
      } else {
        setKycForm((prev) => ({ ...prev, proofOfIncomeUrl: uploaded.url, proofOfIncomePublicId: uploaded.publicId }));
      }
    } catch (err) {
      setActionMsg({ type: 'error', text: err.message || 'Document upload failed.' });
    } finally {
      if (isId) setUploadingIdDoc(false);
      else setUploadingIncomeDoc(false);
    }
  };

  const handleKycSubmit = async (e) => {
    e.preventDefault();
    if (!kycForm.idDocumentUrl || !kycForm.proofOfIncomeUrl) {
      setActionMsg({ type: 'error', text: 'Please upload both your Government ID and Proof of Income documents.' });
      return;
    }
    setIsSubmittingKyc(true);
    setActionMsg(null);
    try {
      const res = await borrowerApi.submitKyc(kycForm);
      setActionMsg({ type: 'success', text: res.message });
      setShowKycModal(false);
      setKycStep(1);
      await loadData();
    } catch (err) {
      setActionMsg({ type: 'error', text: err.message || 'Failed to submit KYC documentation.' });
    } finally {
      setIsSubmittingKyc(false);
    }
  };

  const handleLoanSubmit = async (e) => {
    e.preventDefault();
    if (isSubmittingLoan) return;
    if (!window.confirm(`Request a cash loan of PHP ${Number(loanForm.amount || 0).toLocaleString()} over ${loanForm.installmentTermMonths} month(s)? The amount is disbursed immediately.`)) {
      return;
    }
    setIsSubmittingLoan(true);
    setActionMsg(null);
    try {
      const res = await borrowerApi.requestLoan(loanForm);
      setActionMsg({
        type: 'success',
        text: `Cash advance ${res.loanReferenceNo || `#${res.id}`} of ₱${res.principalAmount?.toLocaleString()} disbursed via ${res.disbursementChannel || 'GCASH'} (Ref: ${res.disbursementReference || 'LOGGED'})!`
      });
      setShowLoanModal(false);
      await loadData();
    } catch (err) {
      setActionMsg({ type: 'error', text: err.message || 'Failed to process loan request.' });
    } finally {
      setIsSubmittingLoan(false);
    }
  };

  const handleStartHostedCheckout = async (e) => {
    e.preventDefault();
    if (!selectedLoan || !selectedInstallment) return;
    setIsSubmittingPayment(true);
    setActionMsg(null);
    try {
      const dueAmount = Number(selectedInstallment.totalDue || 0)
        + Number(selectedInstallment.penaltyFee || 0)
        - Number(selectedInstallment.amountPaid || 0);
      const session = await borrowerApi.createCheckoutSession({
        loanId: selectedLoan.id,
        installmentId: selectedInstallment.id,
        amount: Math.max(1, Number(dueAmount.toFixed(2))),
        paymentMethod: payMethod
      });
      setSelectedInstallment(null);
      setSelectedLoan(null);
      if (session.checkoutUrl && session.checkoutUrl.startsWith('http')) {
        window.open(session.checkoutUrl, '_blank', 'noopener,noreferrer');
      } else if (onNavigate) {
        onNavigate(`/checkout/${session.sessionId}`);
      } else {
        window.location.hash = `/checkout/${session.sessionId}`;
      }
    } catch (err) {
      setActionMsg({ type: 'error', text: err.message || 'Failed to initialize hosted checkout session.' });
    } finally {
      setIsSubmittingPayment(false);
    }
  };

  const handlePrintStatement = (loan) => {
    const rows = (loan.installments || []).map((i) => `
      <tr>
        <td style="padding:8px;border:1px solid #cbd5e1;">#${i.installmentNumber}</td>
        <td style="padding:8px;border:1px solid #cbd5e1;">${i.dueDate}</td>
        <td style="padding:8px;border:1px solid #cbd5e1;">PHP ${Number(i.principalDue || 0).toLocaleString()}</td>
        <td style="padding:8px;border:1px solid #cbd5e1;">PHP ${Number(i.interestDue || 0).toLocaleString()}</td>
        <td style="padding:8px;border:1px solid #cbd5e1;">PHP ${Number(i.feeDue || 0).toLocaleString()}</td>
        <td style="padding:8px;border:1px solid #cbd5e1;">PHP ${Number(i.penaltyFee || 0).toLocaleString()}</td>
        <td style="padding:8px;border:1px solid #cbd5e1;">PHP ${Number(i.totalDue || 0).toLocaleString()}</td>
        <td style="padding:8px;border:1px solid #cbd5e1;">${i.status}</td>
      </tr>`).join('');
    const win = window.open('', '_blank', 'width=900,height=700');
    if (!win) return;
    win.document.write(`<!DOCTYPE html><html><head><title>Statement of Account - ${loan.loanReferenceNo || `Loan #${loan.id}`}</title></head><body style="font-family:Arial,sans-serif;padding:32px;color:#0f172a;">
      <h2 style="margin:0 0 4px;">Utang na Loob &mdash; Statement of Account &amp; Amortization Schedule</h2>
      <p style="margin:0 0 12px;color:#475569;font-size:13px;">Reference: ${loan.loanReferenceNo || `Loan #${loan.id}`} &bull; Purpose: ${loan.loanPurpose || 'Cash Advance'} &bull; Status: ${loan.status}</p>
      <p style="font-size:13px;"><strong>Principal:</strong> PHP ${Number(loan.principalAmount || 0).toLocaleString()} &nbsp;|&nbsp; <strong>Interest:</strong> PHP ${Number(loan.totalInterestAmount || 0).toLocaleString()} &nbsp;|&nbsp; <strong>Processing Fee:</strong> PHP ${Number(loan.processingFee || 0).toLocaleString()} &nbsp;|&nbsp; <strong>Total Repayment:</strong> PHP ${Number(loan.totalRepaymentAmount || 0).toLocaleString()} &nbsp;|&nbsp; <strong>Outstanding:</strong> PHP ${Number(loan.outstandingBalance || 0).toLocaleString()}</p>
      <table style="width:100%;border-collapse:collapse;font-size:12px;margin-top:16px;">
        <thead><tr style="background:#f1f5f9;">
          <th style="padding:8px;border:1px solid #cbd5e1;text-align:left;">#</th>
          <th style="padding:8px;border:1px solid #cbd5e1;text-align:left;">Due Date</th>
          <th style="padding:8px;border:1px solid #cbd5e1;text-align:left;">Principal</th>
          <th style="padding:8px;border:1px solid #cbd5e1;text-align:left;">Interest</th>
          <th style="padding:8px;border:1px solid #cbd5e1;text-align:left;">Fee</th>
          <th style="padding:8px;border:1px solid #cbd5e1;text-align:left;">Penalty</th>
          <th style="padding:8px;border:1px solid #cbd5e1;text-align:left;">Total Due</th>
          <th style="padding:8px;border:1px solid #cbd5e1;text-align:left;">Status</th>
        </tr></thead>
        <tbody>${rows}</tbody>
      </table>
    </body></html>`);
    win.document.close();
    win.print();
  };

  if (loading) {
    return (
      <div className="max-w-7xl mx-auto px-4 py-16 text-center">
        <div className="w-10 h-10 border-4 border-emerald-500 border-t-transparent rounded-full animate-spin mx-auto mb-3"></div>
        <p className="text-slate-400">Loading your revolving credit dashboard...</p>
      </div>
    );
  }

  const approvedLimit = profile?.approvedCreditLimit || 0;
  const availableBalance = profile?.availableBalance || 0;
  const drawnBalance = profile?.drawnBalance || 0;
  const kycStatus = profile?.kycStatus || 'UNSUBMITTED';
  const isKycVerified = kycStatus === 'VERIFIED';
  const isDelinquent = profile?.accountStatus === 'DELINQUENT' || profile?.creditLineStatus === 'DELINQUENT';
  const minLoan = Number(loanConfig?.minLoanAmount) || 1000;

  return (
    <div className="max-w-7xl mx-auto px-4 sm:px-6 lg:px-8 py-8 space-y-6">
      {/* Welcome Banner */}
      <div className="bg-gradient-to-r from-slate-900 via-slate-800 to-slate-900 border border-slate-800 rounded-3xl p-6 sm:p-8 flex flex-col md:flex-row justify-between items-start md:items-center gap-4 shadow-xl">
        <div>
          <div className="flex flex-wrap items-center gap-2 mb-1">
            <h1 className="text-2xl sm:text-3xl font-extrabold text-white">
              Kumusta, {profile?.firstName || user?.firstName}!
            </h1>
            <span className={`text-xs px-2.5 py-1 rounded font-semibold border ${
              isDelinquent
                ? 'bg-rose-500/10 text-rose-400 border-rose-500/30'
                : profile?.creditLineStatus === 'ACTIVE'
                  ? 'bg-emerald-500/10 text-emerald-400 border-emerald-500/30'
                  : 'bg-amber-500/10 text-amber-400 border-amber-500/30'
            }`}>
              {isDelinquent ? 'DELINQUENT' : (profile?.creditLineStatus || 'PENDING')}
            </span>
            <span className="text-xs px-2.5 py-1 rounded font-semibold bg-slate-950 border border-slate-700 text-slate-300">
              KYC: {kycStatus}
            </span>
          </div>
          <p className="text-slate-400 text-sm">
            Utang na Loob Revolving Credit Portal &amp; Transparent Amortization Tracker
          </p>
        </div>

        <div className="flex flex-wrap items-center gap-3">
          <button
            type="button"
            onClick={() => setShowNotifications(!showNotifications)}
            className="px-3.5 py-2.5 bg-slate-800 hover:bg-slate-700 text-slate-200 rounded-xl text-xs font-semibold border border-slate-700 transition"
          >
            Inbox ({notifications.length})
          </button>

          {!isKycVerified ? (
            <button
              onClick={() => { setKycStep(1); setShowKycModal(true); }}
              className="px-4 py-2.5 bg-gradient-to-r from-emerald-500 to-teal-500 hover:from-emerald-400 hover:to-teal-400 text-slate-950 font-bold rounded-xl shadow-lg shadow-emerald-500/20 text-sm transition"
            >
              {kycStatus === 'PENDING_REVIEW' || kycStatus === 'PENDING'
                ? 'Update KYC Submission'
                : kycStatus === 'REJECTED'
                  ? 'Resubmit KYC Documents'
                  : 'Start Digital KYC Wizard'}
            </button>
          ) : (
            <button
              onClick={() => {
                setLoanForm((prev) => ({
                  ...prev,
                  amount: Math.min(5000, availableBalance >= minLoan ? availableBalance : minLoan)
                }));
                setShowLoanModal(true);
              }}
              disabled={availableBalance < minLoan || isDelinquent}
              className="px-5 py-2.5 bg-gradient-to-r from-emerald-500 to-teal-500 hover:from-emerald-400 hover:to-teal-400 text-slate-950 font-bold rounded-xl shadow-lg shadow-emerald-500/20 text-sm transition disabled:opacity-50 disabled:cursor-not-allowed"
            >
              + Request Cash Loan Advance
            </button>
          )}
        </div>
      </div>

      {/* Delinquency Suspension Banner (FR-026) */}
      {isDelinquent && (
        <div className="p-4 rounded-2xl bg-rose-950/40 border border-rose-500/40 text-rose-200 text-sm flex flex-col sm:flex-row justify-between items-start sm:items-center gap-3">
          <div>
            <div className="font-bold text-rose-300">Account Flagged as DELINQUENT — New Drawdowns Suspended</div>
            <p className="text-xs text-rose-200/80 mt-0.5">
              One or more installments have passed their grace period. Settle all overdue balances and late penalties below to automatically reactivate your revolving credit line.
            </p>
          </div>
        </div>
      )}

      {/* KYC Rejected Feedback Banner (FR-009) */}
      {kycStatus === 'REJECTED' && (
        <div className="p-4 rounded-2xl bg-amber-950/40 border border-amber-500/40 text-amber-200 text-sm flex flex-col sm:flex-row justify-between items-start sm:items-center gap-3">
          <div>
            <div className="font-bold text-amber-300">KYC Application Requires Resubmission</div>
            <p className="text-xs text-amber-200/90 mt-0.5">
              Underwriter Feedback: {profile?.notesOrRejectionReason || 'Please upload clearer documents.'}
            </p>
          </div>
          <button
            onClick={() => { setKycStep(1); setShowKycModal(true); }}
            className="px-3.5 py-2 bg-amber-500 hover:bg-amber-400 text-slate-950 font-bold rounded-lg text-xs shrink-0"
          >
            Fix &amp; Resubmit
          </button>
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

      {/* Transactional Notifications Inbox */}
      {showNotifications && (
        <div className="bg-slate-900 border border-slate-800 rounded-2xl p-5 shadow-xl space-y-3">
          <div className="flex justify-between items-center">
            <h2 className="text-sm font-bold text-white uppercase tracking-wider">Transactional Email &amp; SMS Inbox</h2>
            <button onClick={() => setShowNotifications(false)} className="text-xs text-slate-400 hover:text-white">Close</button>
          </div>
          {notifications.length === 0 ? (
            <p className="text-xs text-slate-400">No transactional notifications recorded yet.</p>
          ) : (
            <div className="space-y-2 max-h-64 overflow-y-auto">
              {notifications.map((n) => (
                <div key={n.id} className="p-3 bg-slate-950 border border-slate-800 rounded-xl flex justify-between items-start gap-3 text-xs">
                  <div>
                    <div className="flex items-center gap-2">
                      <span className="px-2 py-0.5 rounded bg-slate-800 text-emerald-300 font-mono text-[10px]">{n.channel}</span>
                      <span className="font-bold text-white">{n.subject || n.notificationType}</span>
                    </div>
                    <div className="text-slate-400 mt-1">{n.recipientAddress} • {new Date(n.createdAt).toLocaleString()}</div>
                  </div>
                  <span className={`px-2 py-0.5 rounded text-[10px] font-semibold shrink-0 ${
                    n.dispatchStatus === 'SENT' ? 'bg-emerald-500/10 text-emerald-400'
                      : n.dispatchStatus?.startsWith('QUEUED') ? 'bg-amber-500/10 text-amber-400'
                        : 'bg-slate-800 text-slate-300'
                  }`}>
                    {n.dispatchStatus}
                  </span>
                </div>
              ))}
            </div>
          )}
        </div>
      )}

      {/* Automated Due-Date Reminders & Billing Alerts (FR-028 / FR-029) */}
      {alerts.length > 0 && (
        <div className="bg-slate-900 border border-amber-500/30 rounded-2xl p-5 shadow-xl space-y-3">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <h2 className="text-sm font-bold text-amber-300 uppercase tracking-wider">
              Billing Alerts &amp; Due-Date Reminders ({alerts.length})
            </h2>
            <span className="text-xs text-slate-400">
              Grace period: {loanConfig.gracePeriodDays} days • Daily penalty: {(Number(loanConfig.dailyLatePenaltyRate || 0.005) * 100).toFixed(2)}%/day
            </span>
          </div>
          <div className="grid grid-cols-1 md:grid-cols-2 gap-3">
            {alerts.map((a) => {
              const loanObj = loans.find((l) => l.id === a.loanId);
              const instObj = loanObj?.installments?.find((i) => i.id === a.installmentId);
              return (
                <div
                  key={a.installmentId}
                  className={`p-3.5 rounded-xl border flex justify-between items-center gap-3 ${
                    a.severity === 'CRITICAL'
                      ? 'bg-rose-950/30 border-rose-500/40'
                      : a.severity === 'WARNING'
                        ? 'bg-amber-950/30 border-amber-500/40'
                        : 'bg-slate-950 border-slate-800'
                  }`}
                >
                  <div>
                    <div className={`text-xs font-bold ${
                      a.severity === 'CRITICAL' ? 'text-rose-300'
                        : a.severity === 'WARNING' ? 'text-amber-300'
                          : 'text-emerald-300'
                    }`}>
                      {a.title}
                    </div>
                    <div className="text-xs text-slate-300 mt-0.5">
                      Loan #{a.loanId} • Installment #{a.installmentNumber} • Due: {a.dueDate}
                    </div>
                    <div className="text-xs font-bold text-white mt-0.5">
                      Total Due: ₱{Number(a.totalDueWithPenalty || a.baseDue).toLocaleString()}
                      {Number(a.penaltyFee) > 0 && (
                        <span className="text-rose-400 ml-1">(incl. ₱{Number(a.penaltyFee).toFixed(2)} penalty)</span>
                      )}
                    </div>
                  </div>
                  {loanObj && instObj && (
                    <button
                      onClick={() => { setSelectedLoan(loanObj); setSelectedInstallment(instObj); }}
                      className="px-3 py-1.5 bg-emerald-500 hover:bg-emerald-400 text-slate-950 font-bold rounded-lg text-xs shrink-0"
                    >
                      Pay Now
                    </button>
                  )}
                </div>
              );
            })}
          </div>
        </div>
      )}

      {/* Credit Balance Cards (FR-011) */}
      <div className="grid grid-cols-1 md:grid-cols-3 gap-6">
        <div className="bg-slate-900 border border-slate-800 rounded-2xl p-6 shadow-lg">
          <div className="text-xs font-semibold text-slate-400 uppercase tracking-wider mb-2">
            Approved Revolving Credit Limit
          </div>
          <div className="text-3xl font-black text-white">
            ₱ {approvedLimit.toLocaleString('en-PH', { minimumFractionDigits: 2 })}
          </div>
          <div className="mt-4 flex items-center justify-between text-xs text-slate-400 pt-3 border-t border-slate-800">
            <span>Revolving Ceiling</span>
            <span className="text-emerald-400 font-medium">Auto-upgrades on 2 on-time loans</span>
          </div>
        </div>

        <div className="bg-slate-900 border border-emerald-500/30 rounded-2xl p-6 shadow-lg relative overflow-hidden">
          <div className="text-xs font-semibold text-emerald-400 uppercase tracking-wider mb-2">
            Available Spending Balance
          </div>
          <div className="text-3xl font-black text-emerald-400">
            ₱ {availableBalance.toLocaleString('en-PH', { minimumFractionDigits: 2 })}
          </div>
          <div className="mt-4 flex items-center justify-between text-xs text-slate-400 pt-3 border-t border-slate-800">
            <span>Assigned − Utilized</span>
            <span className="text-emerald-400 font-semibold">{isDelinquent ? 'Suspended' : 'Ready'}</span>
          </div>
        </div>

        <div className="bg-slate-900 border border-slate-800 rounded-2xl p-6 shadow-lg">
          <div className="text-xs font-semibold text-slate-400 uppercase tracking-wider mb-2">
            Utilized Principal Balance
          </div>
          <div className="text-3xl font-black text-amber-400">
            ₱ {drawnBalance.toLocaleString('en-PH', { minimumFractionDigits: 2 })}
          </div>
          <div className="mt-4 flex items-center justify-between text-xs text-slate-400 pt-3 border-t border-slate-800">
            <span>Principal restored on payment</span>
            <span className="text-amber-400 font-medium">Active Dues</span>
          </div>
        </div>
      </div>

      {/* Active Loans & Amortization Schedules */}
      <div className="bg-slate-900 border border-slate-800 rounded-2xl p-6 shadow-xl">
        <div className="flex flex-col sm:flex-row justify-between items-start sm:items-center gap-2 mb-6">
          <div>
            <h2 className="text-lg font-bold text-white">My Loan Disbursements &amp; Amortization Schedules</h2>
            <p className="text-xs text-slate-400">Transparent principal, interest, fee, and penalty breakdown with hosted digital checkout</p>
          </div>
          {isKycVerified && (
            <button
              onClick={() => {
                setLoanForm((prev) => ({
                  ...prev,
                  amount: Math.min(5000, availableBalance >= minLoan ? availableBalance : minLoan)
                }));
                setShowLoanModal(true);
              }}
              disabled={availableBalance < minLoan || isDelinquent}
              className="px-3.5 py-1.5 bg-emerald-600 hover:bg-emerald-500 text-white rounded-lg text-xs font-bold transition disabled:opacity-50"
            >
              + Simulate &amp; Draw Loan
            </button>
          )}
        </div>

        {loans.length === 0 ? (
          <div className="py-10 text-center border border-dashed border-slate-800 rounded-xl">
            <p className="text-slate-400 text-sm">No cash loans drawn yet.</p>
            {isKycVerified && !isDelinquent ? (
              <button
                onClick={() => setShowLoanModal(true)}
                className="mt-3 px-4 py-2 bg-emerald-500 text-slate-950 font-bold rounded-lg text-xs"
              >
                Open Loan Simulator
              </button>
            ) : (
              <p className="text-xs text-amber-400 mt-2">
                {isDelinquent ? 'Settle overdue dues to re-enable disbursements.' : 'Complete Digital KYC verification above to unlock cash disbursements.'}
              </p>
            )}
          </div>
        ) : (
          <div className="space-y-6">
            {loans.map((loan) => (
              <div key={loan.id} className="bg-slate-950 border border-slate-800 rounded-xl p-5">
                <div className="flex flex-col sm:flex-row justify-between items-start sm:items-center pb-4 border-b border-slate-800 gap-2 mb-4">
                  <div>
                    <span className="text-xs font-bold text-emerald-400 uppercase tracking-wider block">
                      {loan.loanReferenceNo || `Loan #${loan.id}`} • {loan.loanPurpose}
                    </span>
                    <span className="text-sm font-semibold text-white">
                      Principal: ₱{loan.principalAmount?.toLocaleString()} • Interest: ₱{loan.totalInterestAmount?.toLocaleString()} • Fee: ₱{loan.processingFee?.toLocaleString()}
                    </span>
                    {loan.disbursementReference && (
                      <span className="text-[11px] text-slate-400 block mt-0.5">
                        Disbursed via {loan.disbursementChannel || 'GCASH'} ({loan.disbursementAccount || 'Verified Account'}) • Ref: <span className="font-mono text-slate-300">{loan.disbursementReference}</span>
                      </span>
                    )}
                  </div>
                  <div className="text-right flex flex-col items-end gap-1">
                    <div className="flex items-center gap-2">
                      <button
                        type="button"
                        onClick={() => handlePrintStatement(loan)}
                        className="px-2.5 py-1 bg-slate-800 hover:bg-slate-700 text-slate-200 rounded text-[11px] font-semibold border border-slate-700"
                      >
                        Print / PDF SOA
                      </button>
                      <span className={`text-xs px-2.5 py-1 rounded font-bold ${
                        loan.status === 'PAID'
                          ? 'bg-emerald-500/10 text-emerald-400 border border-emerald-500/30'
                          : loan.status === 'OVERDUE'
                            ? 'bg-rose-500/10 text-rose-400 border border-rose-500/30'
                            : 'bg-amber-500/10 text-amber-400 border border-amber-500/30'
                      }`}>
                        {loan.status}
                      </span>
                    </div>
                    <span className="text-xs text-slate-400">
                      Remaining Balance: ₱{loan.outstandingBalance?.toLocaleString()}
                    </span>
                  </div>
                </div>

                <div className="overflow-x-auto">
                  <table className="w-full text-left text-xs text-slate-300">
                    <thead className="bg-slate-900 text-slate-400 uppercase">
                      <tr>
                        <th className="py-2.5 px-3">#</th>
                        <th className="py-2.5 px-3">Due Date</th>
                        <th className="py-2.5 px-3">Principal</th>
                        <th className="py-2.5 px-3">Interest</th>
                        <th className="py-2.5 px-3">Fee</th>
                        <th className="py-2.5 px-3">Penalty</th>
                        <th className="py-2.5 px-3">Total Due</th>
                        <th className="py-2.5 px-3">Status</th>
                        <th className="py-2.5 px-3 text-right">Checkout</th>
                      </tr>
                    </thead>
                    <tbody className="divide-y divide-slate-800/60">
                      {loan.installments?.map((inst) => {
                        const penalty = Number(inst.penaltyFee || 0);
                        const fullDue = Number(inst.totalDue || 0) + penalty;
                        return (
                          <tr key={inst.id} className="hover:bg-slate-900/40">
                            <td className="py-2.5 px-3 font-semibold">{inst.installmentNumber}</td>
                            <td className="py-2.5 px-3">{inst.dueDate}</td>
                            <td className="py-2.5 px-3">₱{inst.principalDue?.toLocaleString()}</td>
                            <td className="py-2.5 px-3">₱{inst.interestDue?.toLocaleString()}</td>
                            <td className="py-2.5 px-3">₱{Number(inst.feeDue || 0).toLocaleString()}</td>
                            <td className="py-2.5 px-3">
                              {penalty > 0 ? <span className="text-rose-400 font-semibold">₱{penalty.toFixed(2)}</span> : '—'}
                            </td>
                            <td className="py-2.5 px-3 font-bold text-white">₱{fullDue.toLocaleString()}</td>
                            <td className="py-2.5 px-3">
                              <span className={`px-2 py-0.5 rounded text-[11px] font-semibold ${
                                inst.status === 'PAID'
                                  ? 'bg-emerald-500/10 text-emerald-400'
                                  : inst.status === 'OVERDUE'
                                    ? 'bg-rose-500/10 text-rose-400'
                                    : 'bg-amber-500/10 text-amber-400'
                              }`}>
                                {inst.status}
                              </span>
                            </td>
                            <td className="py-2.5 px-3 text-right">
                              {inst.status !== 'PAID' ? (
                                <button
                                  onClick={() => {
                                    setSelectedLoan(loan);
                                    setSelectedInstallment(inst);
                                  }}
                                  className="px-3 py-1 bg-gradient-to-r from-emerald-500 to-teal-500 hover:from-emerald-400 hover:to-teal-400 text-slate-950 font-bold rounded-lg text-xs transition"
                                >
                                  Pay Online
                                </button>
                              ) : (
                                <span className="text-slate-500 text-[11px]">Paid</span>
                              )}
                            </td>
                          </tr>
                        );
                      })}
                    </tbody>
                  </table>
                </div>
              </div>
            ))}
          </div>
        )}
      </div>

      {/* Payment History / Double-Entry Settlement Ledger */}
      {payments.length > 0 && (
        <div className="bg-slate-900 border border-slate-800 rounded-2xl p-6 shadow-xl">
          <h2 className="text-lg font-bold text-white mb-4">Repayment History &amp; Credit Replenishment Ledger</h2>
          <div className="overflow-x-auto">
            <table className="w-full text-left text-xs text-slate-300">
              <thead className="bg-slate-950 text-slate-400 uppercase">
                <tr>
                  <th className="py-2.5 px-3">Date</th>
                  <th className="py-2.5 px-3">External / Gateway Ref</th>
                  <th className="py-2.5 px-3">Channel</th>
                  <th className="py-2.5 px-3">Gross Paid</th>
                  <th className="py-2.5 px-3">Principal Credited to Limit</th>
                  <th className="py-2.5 px-3 text-right">Receipt</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-slate-800">
                {payments.map((p) => {
                  const credited = p.principalCredited !== undefined && p.principalCredited !== null && Number(p.principalCredited) > 0
                    ? p.principalCredited
                    : p.amount;
                  return (
                    <tr key={p.id} className="hover:bg-slate-800/40">
                      <td className="py-2.5 px-3">{new Date(p.paidAt).toLocaleDateString()}</td>
                      <td className="py-2.5 px-3 font-mono text-emerald-400">{p.transactionReference}</td>
                      <td className="py-2.5 px-3 font-semibold">{p.paymentMethod}</td>
                      <td className="py-2.5 px-3 font-bold text-white">₱{Number(p.amount).toLocaleString()}</td>
                      <td className="py-2.5 px-3 text-emerald-400 font-medium">+₱{Number(credited).toLocaleString()} Restored</td>
                      <td className="py-2.5 px-3 text-right">
                        <button type="button" onClick={() => setReceiptFor(p)} className="px-2 py-0.5 bg-slate-800 hover:bg-slate-700 text-slate-200 rounded text-[11px] font-semibold border border-slate-700">View</button>
                      </td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
        </div>
      )}

      <PaymentReceiptModal payment={receiptFor} onClose={() => setReceiptFor(null)}
        borrowerName={`${profile?.firstName || user?.firstName || ''} ${profile?.lastName || user?.lastName || ''}`.trim()} />

      {/* Interactive Loan Simulator & Disbursement Request Modal (FR-014 / FR-015 / FR-017) */}
      {showLoanModal && (
        <div className="fixed inset-0 z-50 bg-black/80 backdrop-blur-sm flex items-center justify-center p-4 overflow-y-auto">
          <div className="bg-slate-900 border border-slate-800 rounded-3xl max-w-3xl w-full p-6 sm:p-8 shadow-2xl my-8">
            <div className="flex justify-between items-center mb-5">
              <div>
                <h3 className="text-xl font-bold text-white">Interactive Loan Simulator &amp; Disbursement</h3>
                <p className="text-xs text-slate-400">Preview your deterministic amortization schedule before confirming drawdown</p>
              </div>
              <button onClick={() => setShowLoanModal(false)} className="text-slate-400 hover:text-white font-bold text-lg">✕</button>
            </div>

            <form onSubmit={handleLoanSubmit} className="space-y-4">
              <div className="grid grid-cols-1 sm:grid-cols-3 gap-4">
                <div>
                  <label className="block text-xs font-semibold text-slate-300 uppercase mb-1">
                    Draw Amount (PHP) *
                  </label>
                  <input
                    type="number"
                    required
                    min={minLoan}
                    max={availableBalance}
                    step="500"
                    value={loanForm.amount}
                    onChange={(e) => setLoanForm({ ...loanForm, amount: parseFloat(e.target.value) || 0 })}
                    className="w-full px-3.5 py-2.5 bg-slate-950 border border-slate-700 rounded-xl text-white text-sm"
                  />
                  <span className="text-[11px] text-slate-400 mt-1 block">
                    Max available: ₱{availableBalance.toLocaleString()}
                  </span>
                </div>

                <div>
                  <label className="block text-xs font-semibold text-slate-300 uppercase mb-1">
                    Duration (Months)
                  </label>
                  <select
                    value={loanForm.installmentTermMonths}
                    onChange={(e) => setLoanForm({ ...loanForm, installmentTermMonths: Number(e.target.value) })}
                    className="w-full px-3 py-2.5 bg-slate-950 border border-slate-700 rounded-xl text-white text-sm"
                  >
                    {/* FR-014: 2 to 6 installments in total */}
                    {(loanForm.repaymentFrequency === 'BI_WEEKLY' ? [1, 2, 3] : [2, 3, 4, 5, 6]).map((m) => (
                      <option key={m} value={m}>
                        {m} Month{m > 1 ? 's' : ''} ({loanForm.repaymentFrequency === 'BI_WEEKLY' ? m * 2 : m} installments)
                      </option>
                    ))}
                  </select>
                </div>

                <div>
                  <label className="block text-xs font-semibold text-slate-300 uppercase mb-1">
                    Payment Frequency
                  </label>
                  <select
                    value={loanForm.repaymentFrequency}
                    onChange={(e) => {
                      const repaymentFrequency = e.target.value;
                      const term = Number(loanForm.installmentTermMonths);
                      const installmentTermMonths = repaymentFrequency === 'BI_WEEKLY' ? Math.min(term, 3) : Math.max(term, 2);
                      setLoanForm({ ...loanForm, repaymentFrequency, installmentTermMonths });
                    }}
                    className="w-full px-3 py-2.5 bg-slate-950 border border-slate-700 rounded-xl text-white text-sm"
                  >
                    <option value="BI_WEEKLY">Bi-Weekly (Every 15 Days)</option>
                    <option value="MONTHLY">Monthly</option>
                  </select>
                </div>
              </div>

              <div className="grid grid-cols-1 sm:grid-cols-3 gap-4">
                <div>
                  <label className="block text-xs font-semibold text-slate-300 uppercase mb-1">
                    Disbursement Channel
                  </label>
                  <select
                    value={loanForm.disbursementChannel}
                    onChange={(e) => setLoanForm({ ...loanForm, disbursementChannel: e.target.value })}
                    className="w-full px-3 py-2.5 bg-slate-950 border border-slate-700 rounded-xl text-white text-sm"
                  >
                    <option value="GCASH">GCash E-Wallet</option>
                    <option value="MAYA">Maya E-Wallet</option>
                    <option value="BANK_TRANSFER">Simulated Bank Transfer</option>
                  </select>
                </div>

                <div>
                  <label className="block text-xs font-semibold text-slate-300 uppercase mb-1">
                    Account / Mobile No.
                  </label>
                  <input
                    type="text"
                    value={loanForm.disbursementAccount}
                    onChange={(e) => setLoanForm({ ...loanForm, disbursementAccount: e.target.value })}
                    placeholder="0917XXXXXXX"
                    className="w-full px-3.5 py-2.5 bg-slate-950 border border-slate-700 rounded-xl text-white text-sm"
                  />
                </div>

                <div>
                  <label className="block text-xs font-semibold text-slate-300 uppercase mb-1">
                    Loan Purpose
                  </label>
                  <input
                    type="text"
                    value={loanForm.loanPurpose}
                    onChange={(e) => setLoanForm({ ...loanForm, loanPurpose: e.target.value })}
                    className="w-full px-3.5 py-2.5 bg-slate-950 border border-slate-700 rounded-xl text-white text-sm"
                  />
                </div>
              </div>

              {/* Transparent Summary & Itemized Pre-Submission Amortization Table (FR-015 / NFR-U2) */}
              {simulation ? (
                <div className="bg-slate-950 border border-slate-800 rounded-2xl p-4 space-y-3">
                  <div className="grid grid-cols-2 sm:grid-cols-4 gap-3 text-xs border-b border-slate-800 pb-3">
                    <div>
                      <span className="text-slate-400 block">Principal</span>
                      <span className="font-bold text-white">₱{Number(simulation.principalAmount).toLocaleString()}</span>
                    </div>
                    <div>
                      <span className="text-slate-400 block">Interest ({(Number(simulation.monthlyInterestRate) * 100).toFixed(2)}%/mo)</span>
                      <span className="font-bold text-slate-200">₱{Number(simulation.totalInterestAmount).toLocaleString()}</span>
                    </div>
                    <div>
                      <span className="text-slate-400 block">Processing Fee</span>
                      <span className="font-bold text-slate-200">₱{Number(simulation.processingFee).toLocaleString()}</span>
                    </div>
                    <div>
                      <span className="text-slate-400 block">Total Repayment</span>
                      <span className="font-bold text-emerald-400">₱{Number(simulation.totalRepaymentAmount).toLocaleString()}</span>
                    </div>
                  </div>

                  <div className="max-h-52 overflow-y-auto">
                    <table className="w-full text-left text-[11px] text-slate-300">
                      <thead className="bg-slate-900 text-slate-400 uppercase sticky top-0">
                        <tr>
                          <th className="p-2">#</th>
                          <th className="p-2">Due Date</th>
                          <th className="p-2">Principal</th>
                          <th className="p-2">Interest</th>
                          <th className="p-2">Fee</th>
                          <th className="p-2">Total Due</th>
                          <th className="p-2">Declining Principal</th>
                        </tr>
                      </thead>
                      <tbody className="divide-y divide-slate-800/60">
                        {simulation.schedule?.map((row) => (
                          <tr key={row.installmentNumber}>
                            <td className="p-2 font-bold">{row.installmentNumber}</td>
                            <td className="p-2">{row.dueDate}</td>
                            <td className="p-2">₱{Number(row.principalDue).toFixed(2)}</td>
                            <td className="p-2">₱{Number(row.interestDue).toFixed(2)}</td>
                            <td className="p-2">₱{Number(row.feeDue).toFixed(2)}</td>
                            <td className="p-2 font-bold text-emerald-400">₱{Number(row.totalDue).toFixed(2)}</td>
                            <td className="p-2 text-slate-400">₱{Number(row.remainingPrincipalBalance).toFixed(2)}</td>
                          </tr>
                        ))}
                      </tbody>
                    </table>
                  </div>
                </div>
              ) : (
                <div className="p-4 bg-slate-950 border border-slate-800 rounded-xl text-xs text-slate-400 text-center">
                  {simulating ? 'Computing itemized amortization schedule...' : `Enter at least ₱${minLoan.toLocaleString()} to preview amortization schedule.`}
                </div>
              )}

              <div className="flex justify-end space-x-3 pt-2">
                <button
                  type="button"
                  onClick={() => setShowLoanModal(false)}
                  className="px-4 py-2 bg-slate-800 hover:bg-slate-700 text-slate-300 rounded-xl text-xs font-semibold"
                >
                  Cancel
                </button>
                <button
                  type="submit"
                  disabled={isSubmittingLoan || Number(loanForm.amount) > availableBalance || Number(loanForm.amount) < minLoan}
                  className="px-5 py-2.5 bg-emerald-500 hover:bg-emerald-400 text-slate-950 rounded-xl text-xs font-bold shadow-md shadow-emerald-500/20 disabled:opacity-50"
                >
                  {isSubmittingLoan ? 'Disbursing...' : 'Confirm & Disburse Cash Advance'}
                </button>
              </div>
            </form>
          </div>
        </div>
      )}

      {/* Hosted Digital Repayment Checkout Launcher Modal (FR-018) */}
      {selectedInstallment && selectedLoan && (
        <div className="fixed inset-0 z-50 bg-black/80 backdrop-blur-sm flex items-center justify-center p-4">
          <div className="bg-slate-900 border border-slate-800 rounded-3xl max-w-md w-full p-6 shadow-2xl">
            <div className="flex justify-between items-center mb-4">
              <h3 className="text-lg font-bold text-white">Create Digital Checkout Session</h3>
              <button
                onClick={() => { setSelectedInstallment(null); setSelectedLoan(null); }}
                className="text-slate-400 hover:text-white font-bold"
              >
                ✕
              </button>
            </div>

            <p className="text-xs text-slate-400 mb-4">
              Installment #{selectedInstallment.installmentNumber} for {selectedLoan.loanReferenceNo || `Loan #${selectedLoan.id}`}. You will be redirected to the hosted payment checkout to authorize settlement.
            </p>

            <form onSubmit={handleStartHostedCheckout} className="space-y-4">
              <div className="p-4 bg-slate-950 border border-slate-800 rounded-xl text-center">
                <span className="text-xs text-slate-400 block mb-1">
                  Total Installment Amount Due {Number(selectedInstallment.penaltyFee || 0) > 0 ? '(Incl. Late Penalty)' : ''}
                </span>
                <span className="text-2xl font-black text-emerald-400">
                  ₱{(Number(selectedInstallment.totalDue || 0) + Number(selectedInstallment.penaltyFee || 0) - Number(selectedInstallment.amountPaid || 0)).toFixed(2)}
                </span>
              </div>

              <div>
                <label className="block text-xs font-semibold text-slate-300 uppercase mb-2">
                  Preferred Payment Method
                </label>
                <div className="grid grid-cols-3 gap-2">
                  {['GCASH', 'MAYA', 'BANK_CARD'].map((method) => (
                    <button
                      key={method}
                      type="button"
                      onClick={() => setPayMethod(method)}
                      className={`p-2.5 rounded-xl border text-xs font-bold text-center transition ${
                        payMethod === method
                          ? 'bg-emerald-500/10 border-emerald-500 text-emerald-400'
                          : 'bg-slate-950 border-slate-800 text-slate-400 hover:text-white'
                      }`}
                    >
                      {method === 'GCASH' ? 'GCash' : method === 'MAYA' ? 'Maya' : 'Visa / MC'}
                    </button>
                  ))}
                </div>
              </div>

              <button
                type="submit"
                disabled={isSubmittingPayment}
                className="w-full py-3 bg-gradient-to-r from-emerald-500 to-teal-500 hover:from-emerald-400 text-slate-950 font-bold rounded-xl shadow-lg shadow-emerald-500/20 text-sm transition"
              >
                {isSubmittingPayment ? 'Creating Checkout Session...' : 'Proceed to Hosted Checkout →'}
              </button>
            </form>
          </div>
        </div>
      )}

      {/* Multi-Step Digital KYC Intake Wizard (FR-005 / FR-006 / FR-007) */}
      {showKycModal && (
        <div className="fixed inset-0 z-50 bg-black/80 backdrop-blur-sm flex items-center justify-center p-4 overflow-y-auto">
          <div className="bg-slate-900 border border-slate-800 rounded-3xl max-w-xl w-full p-6 sm:p-8 shadow-2xl my-8">
            <div className="flex justify-between items-center mb-4">
              <div>
                <h3 className="text-xl font-bold text-white">Digital KYC Verification Wizard</h3>
                <p className="text-xs text-slate-400">Step {kycStep} of 3 — Identity, Employment &amp; Document Upload</p>
              </div>
              <button onClick={() => setShowKycModal(false)} className="text-slate-400 hover:text-white text-lg font-bold">✕</button>
            </div>

            <div className="grid grid-cols-3 gap-2 mb-6">
              {['1. Demographics', '2. Employment', '3. Documents'].map((label, idx) => (
                <div
                  key={label}
                  className={`py-1.5 px-2 rounded-lg text-center text-[11px] font-bold border ${
                    kycStep === idx + 1
                      ? 'bg-emerald-500/15 border-emerald-500 text-emerald-300'
                      : kycStep > idx + 1
                        ? 'bg-emerald-950/30 border-emerald-700/40 text-emerald-400'
                        : 'bg-slate-950 border-slate-800 text-slate-500'
                  }`}
                >
                  {label}
                </div>
              ))}
            </div>

            <form onSubmit={handleKycSubmit} className="space-y-4">
              {kycStep === 1 && (
                <>
                  <div className="grid grid-cols-1 sm:grid-cols-2 gap-4">
                    <div>
                      <label className="block text-xs font-semibold text-slate-300 uppercase mb-1">Mobile Number *</label>
                      <input
                        type="text"
                        required
                        value={kycForm.phoneNumber}
                        onChange={(e) => setKycForm({ ...kycForm, phoneNumber: e.target.value })}
                        placeholder="09171234567"
                        className="w-full px-3.5 py-2.5 bg-slate-950 border border-slate-700 rounded-xl text-white text-sm"
                      />
                    </div>
                    <div>
                      <label className="block text-xs font-semibold text-slate-300 uppercase mb-1">Date of Birth *</label>
                      <input
                        type="date"
                        required
                        value={kycForm.dateOfBirth}
                        onChange={(e) => setKycForm({ ...kycForm, dateOfBirth: e.target.value })}
                        className="w-full px-3.5 py-2.5 bg-slate-950 border border-slate-700 rounded-xl text-white text-sm"
                      />
                    </div>
                  </div>
                  <div>
                    <label className="block text-xs font-semibold text-slate-300 uppercase mb-1">Present Residential Address *</label>
                    <textarea
                      rows="2"
                      required
                      value={kycForm.address}
                      onChange={(e) => setKycForm({ ...kycForm, address: e.target.value })}
                      placeholder="House/Unit #, Street, Barangay, City, Province"
                      className="w-full px-3.5 py-2.5 bg-slate-950 border border-slate-700 rounded-xl text-white text-sm"
                    />
                  </div>
                  <div className="flex justify-end gap-2 pt-2">
                    <button type="button" onClick={() => setShowKycModal(false)} className="px-4 py-2 bg-slate-800 text-slate-300 rounded-xl text-xs font-semibold">Cancel</button>
                    <button
                      type="button"
                      onClick={() => setKycStep(2)}
                      disabled={!kycForm.phoneNumber || !kycForm.address}
                      className="px-5 py-2 bg-emerald-500 text-slate-950 font-bold rounded-xl text-xs disabled:opacity-50"
                    >
                      Next: Employment →
                    </button>
                  </div>
                </>
              )}

              {kycStep === 2 && (
                <>
                  <div>
                    <label className="block text-xs font-semibold text-slate-300 uppercase mb-1">Employment Tier *</label>
                    <select
                      value={kycForm.employmentStatus}
                      onChange={(e) => setKycForm({ ...kycForm, employmentStatus: e.target.value })}
                      className="w-full px-3.5 py-2.5 bg-slate-950 border border-slate-700 rounded-xl text-white text-sm"
                    >
                      <option value="EMPLOYED">Standard Employed (1.0x tier)</option>
                      <option value="GOVERNMENT_MULTINATIONAL">Government / Multinational (1.2x tier)</option>
                      <option value="SELF_EMPLOYED">Self-Employed / Business (0.8x tier)</option>
                      <option value="FREELANCER">Freelancer / Gig Worker (0.8x tier)</option>
                    </select>
                  </div>
                  <div>
                    <label className="block text-xs font-semibold text-slate-300 uppercase mb-1">Declared Monthly Net Income (PHP) *</label>
                    <input
                      type="number"
                      required
                      min="1000"
                      step="500"
                      value={kycForm.monthlyIncome}
                      onChange={(e) => setKycForm({ ...kycForm, monthlyIncome: parseFloat(e.target.value) || 0 })}
                      className="w-full px-3.5 py-2.5 bg-slate-950 border border-slate-700 rounded-xl text-white text-sm"
                    />
                  </div>
                  <div className="flex justify-between pt-2">
                    <button type="button" onClick={() => setKycStep(1)} className="px-4 py-2 bg-slate-800 text-slate-300 rounded-xl text-xs font-semibold">← Back</button>
                    <button type="button" onClick={() => setKycStep(3)} className="px-5 py-2 bg-emerald-500 text-slate-950 font-bold rounded-xl text-xs">Next: Upload Documents →</button>
                  </div>
                </>
              )}

              {kycStep === 3 && (
                <>
                  <div className="grid grid-cols-1 sm:grid-cols-2 gap-4">
                    <div>
                      <label className="block text-xs font-semibold text-slate-300 uppercase mb-1">Government ID Type *</label>
                      <select
                        value={kycForm.idType}
                        onChange={(e) => setKycForm({ ...kycForm, idType: e.target.value })}
                        className="w-full px-3 py-2 bg-slate-950 border border-slate-700 rounded-xl text-white text-sm"
                      >
                        <option value="UMID">UMID</option>
                        <option value="SSS">SSS ID</option>
                        <option value="DRIVERS_LICENSE">Driver's License</option>
                        <option value="PASSPORT">Philippine Passport</option>
                        <option value="PRC_ID">PRC ID</option>
                        <option value="VOTERS_ID">Voter's ID</option>
                      </select>
                    </div>
                    <div>
                      <label className="block text-xs font-semibold text-slate-300 uppercase mb-1">Government ID Number *</label>
                      <input
                        type="text"
                        required
                        placeholder="e.g. CRN-0111-2345678-9"
                        value={kycForm.idNumber}
                        onChange={(e) => setKycForm({ ...kycForm, idNumber: e.target.value })}
                        className="w-full px-3 py-2 bg-slate-950 border border-slate-700 rounded-xl text-white text-sm"
                      />
                    </div>
                  </div>

                  <div className="p-3 bg-slate-950 border border-slate-800 rounded-xl space-y-2">
                    <label className="block text-xs font-semibold text-emerald-400 uppercase">Upload Government ID (JPEG, PNG, PDF • Max 5MB) *</label>
                    <input
                      type="file"
                      accept=".jpg,.jpeg,.png,.pdf,image/jpeg,image/png,application/pdf"
                      onChange={(e) => handleFileUpload(e.target.files?.[0], 'ID_DOCUMENT')}
                      className="block w-full text-xs text-slate-300 file:mr-3 file:py-1.5 file:px-3 file:rounded-lg file:border-0 file:bg-emerald-500/20 file:text-emerald-300 file:font-semibold"
                    />
                    {uploadingIdDoc && <span className="text-xs text-amber-300 block">Uploading ID document...</span>}
                    {kycForm.idDocumentUrl && (
                      <SecureDocumentViewer url={kycForm.idDocumentUrl} label="Uploaded ID" className="w-full h-28" />
                    )}
                  </div>

                  <div className="p-3 bg-slate-950 border border-slate-800 rounded-xl space-y-2">
                    <div className="flex justify-between items-center gap-2">
                      <label className="block text-xs font-semibold text-blue-400 uppercase">Proof of Income (JPEG, PNG, PDF • Max 5MB) *</label>
                      <select
                        value={kycForm.proofOfIncomeType}
                        onChange={(e) => setKycForm({ ...kycForm, proofOfIncomeType: e.target.value })}
                        className="px-2 py-1 bg-slate-900 border border-slate-700 rounded text-xs text-white"
                      >
                        <option value="PAYSLIP">Payslip</option>
                        <option value="CERTIFICATE_OF_EMPLOYMENT">COE</option>
                        <option value="ITR">BIR Form 2316 / ITR</option>
                        <option value="BANK_STATEMENT">Bank Statement</option>
                      </select>
                    </div>
                    <input
                      type="file"
                      accept=".jpg,.jpeg,.png,.pdf,image/jpeg,image/png,application/pdf"
                      onChange={(e) => handleFileUpload(e.target.files?.[0], 'INCOME_PROOF')}
                      className="block w-full text-xs text-slate-300 file:mr-3 file:py-1.5 file:px-3 file:rounded-lg file:border-0 file:bg-blue-500/20 file:text-blue-300 file:font-semibold"
                    />
                    {uploadingIncomeDoc && <span className="text-xs text-amber-300 block">Uploading proof of income...</span>}
                    {kycForm.proofOfIncomeUrl && (
                      <SecureDocumentViewer url={kycForm.proofOfIncomeUrl} label="Uploaded Proof of Income" className="w-full h-28" />
                    )}
                  </div>

                  <div className="flex justify-between pt-2">
                    <button type="button" onClick={() => setKycStep(2)} className="px-4 py-2 bg-slate-800 text-slate-300 rounded-xl text-xs font-semibold">← Back</button>
                    <button
                      type="submit"
                      disabled={isSubmittingKyc || uploadingIdDoc || uploadingIncomeDoc || !kycForm.idDocumentUrl || !kycForm.proofOfIncomeUrl}
                      className="px-5 py-2.5 bg-emerald-500 hover:bg-emerald-400 text-slate-950 rounded-xl text-xs font-bold shadow-md disabled:opacity-50"
                    >
                      {isSubmittingKyc ? 'Submitting...' : 'Submit KYC to Underwriter'}
                    </button>
                  </div>
                </>
              )}
            </form>
          </div>
        </div>
      )}
    </div>
  );
}
