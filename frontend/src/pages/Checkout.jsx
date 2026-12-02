import React, { useEffect, useState } from 'react';
import { checkoutApi } from '../services/api';

export default function Checkout({ sessionId, onNavigate }) {
  const [session, setSession] = useState(null);
  const [selectedMethod, setSelectedMethod] = useState('GCASH');
  const [loading, setLoading] = useState(true);
  const [processing, setProcessing] = useState(false);
  const [result, setResult] = useState(null);
  const [error, setError] = useState('');

  useEffect(() => {
    if (!sessionId) return;
    setLoading(true);
    checkoutApi.getSession(sessionId)
      .then((data) => {
        setSession(data);
        if (data?.paymentMethod) setSelectedMethod(data.paymentMethod);
      })
      .catch((err) => setError(err.message || 'Checkout session not found.'))
      .finally(() => setLoading(false));
  }, [sessionId]);

  const handleCompletePayment = async () => {
    setProcessing(true);
    setError('');
    try {
      const res = await checkoutApi.completeSandbox(sessionId, selectedMethod);
      setResult(res);
      if (res?.session) setSession(res.session);
    } catch (err) {
      setError(err.message || 'Payment verification failed.');
    } finally {
      setProcessing(false);
    }
  };

  if (loading) {
    return (
      <div className="max-w-lg mx-auto px-4 py-16 text-center text-slate-400">
        Loading hosted digital checkout session...
      </div>
    );
  }

  return (
    <div className="max-w-lg mx-auto px-4 py-10">
      <div className="bg-slate-900 border border-slate-800 rounded-3xl p-6 sm:p-8 shadow-2xl space-y-6">
        <div className="flex items-center justify-between border-b border-slate-800 pb-4">
          <div>
            <span className="text-[11px] font-bold uppercase tracking-wider text-emerald-400">
              {session?.provider || 'PAYMONGO_SANDBOX'} Hosted Checkout
            </span>
            <h1 className="text-xl font-extrabold text-white mt-0.5">Utang na Loob Digital Repayment</h1>
          </div>
          <span className={`text-xs px-2.5 py-1 rounded-full font-bold ${
            session?.status === 'COMPLETED' || result
              ? 'bg-emerald-500/10 text-emerald-400 border border-emerald-500/30'
              : 'bg-amber-500/10 text-amber-400 border border-amber-500/30'
          }`}>
            {result ? 'COMPLETED' : session?.status || 'PENDING'}
          </span>
        </div>

        {error && (
          <div className="p-4 rounded-xl bg-rose-500/10 border border-rose-500/30 text-rose-300 text-sm">
            {error}
          </div>
        )}

        {session && !result && session.status !== 'COMPLETED' && (
          <>
            <div className="bg-slate-950 border border-slate-800 rounded-2xl p-5 text-center space-y-1">
              <div className="text-xs text-slate-400 uppercase font-semibold">Amount Payable</div>
              <div className="text-3xl font-black text-emerald-400">
                ₱ {Number(session.amount || 0).toLocaleString('en-PH', { minimumFractionDigits: 2 })}
              </div>
              <div className="text-xs text-slate-500">
                Loan #{session.loanId} {session.installmentId ? `• Installment #${session.installmentId}` : ''}
              </div>
              <div className="text-[11px] font-mono text-slate-600 pt-1">Session: {session.sessionId}</div>
            </div>

            <div>
              <label className="block text-xs font-semibold text-slate-300 uppercase mb-2">
                Select E-Wallet or Card Channel
              </label>
              <div className="grid grid-cols-3 gap-2">
                {[
                  { id: 'GCASH', label: 'GCash' },
                  { id: 'MAYA', label: 'Maya' },
                  { id: 'BANK_CARD', label: 'Visa / MC' }
                ].map((m) => (
                  <button
                    key={m.id}
                    type="button"
                    onClick={() => setSelectedMethod(m.id)}
                    className={`p-3 rounded-xl border text-xs font-bold transition ${
                      selectedMethod === m.id
                        ? 'bg-emerald-500/10 border-emerald-500 text-emerald-300'
                        : 'bg-slate-950 border-slate-800 text-slate-400 hover:text-white'
                    }`}
                  >
                    {m.label}
                  </button>
                ))}
              </div>
            </div>

            <div className="p-3 bg-slate-950 border border-slate-800 rounded-xl text-[11px] text-slate-400">
              Confirming payment dispatches an <strong className="text-slate-200">HMAC-SHA256 signed</strong>{' '}
              <code className="text-emerald-400">checkout.session.completed</code> webhook to{' '}
              <code className="text-slate-300">/api/v1/payments/webhook</code> for idempotent ledger settlement.
            </div>

            <div className="flex flex-col gap-2">
              <button
                type="button"
                disabled={processing}
                onClick={handleCompletePayment}
                className="w-full py-3.5 bg-gradient-to-r from-emerald-500 to-teal-500 hover:from-emerald-400 hover:to-teal-400 text-slate-950 font-bold rounded-xl shadow-lg text-sm transition disabled:opacity-50"
              >
                {processing ? 'Signing Webhook & Reconciling...' : `Authorize & Pay ₱${Number(session.amount || 0).toFixed(2)} via ${selectedMethod}`}
              </button>
              <button
                type="button"
                onClick={() => onNavigate('/dashboard/borrower')}
                className="w-full py-2.5 bg-slate-800 hover:bg-slate-700 text-slate-300 rounded-xl text-xs font-semibold"
              >
                Cancel & Return to Dashboard
              </button>
            </div>
          </>
        )}

        {(result || session?.status === 'COMPLETED') && (
          <div className="space-y-4">
            <div className="p-4 rounded-2xl bg-emerald-500/10 border border-emerald-500/30 text-emerald-200 space-y-2">
              <div className="text-sm font-bold flex items-center gap-2">
                <span>✓</span>
                <span>Payment Verified & Webhook Reconciled</span>
              </div>
              <p className="text-xs text-emerald-300/90">
                {result?.receipt?.message || 'Your revolving credit limit has been replenished in real time.'}
              </p>
            </div>

            {result?.receipt && (
              <div className="bg-slate-950 border border-slate-800 rounded-2xl p-4 space-y-2 text-xs">
                <div className="flex justify-between">
                  <span className="text-slate-400">Transaction Ref:</span>
                  <span className="font-mono text-emerald-400 font-semibold">{result.receipt.transactionReference}</span>
                </div>
                <div className="flex justify-between">
                  <span className="text-slate-400">Amount Settled:</span>
                  <span className="text-white font-bold">₱{Number(result.receipt.amountPaid || 0).toLocaleString()}</span>
                </div>
                <div className="flex justify-between">
                  <span className="text-slate-400">New Available Credit Limit:</span>
                  <span className="text-emerald-400 font-bold">₱{Number(result.receipt.newAvailableBalance || 0).toLocaleString()}</span>
                </div>
                <div className="flex justify-between">
                  <span className="text-slate-400">Remaining Loan Balance:</span>
                  <span className="text-amber-300 font-bold">₱{Number(result.receipt.remainingLoanBalance || 0).toLocaleString()}</span>
                </div>
                {result.hmacSignature && (
                  <div className="pt-2 border-t border-slate-800">
                    <span className="text-[10px] text-slate-500 block">HMAC-SHA256 Webhook Signature:</span>
                    <span className="text-[10px] font-mono text-slate-400 break-all">{result.hmacSignature}</span>
                  </div>
                )}
              </div>
            )}

            <button
              type="button"
              onClick={() => onNavigate('/dashboard/borrower')}
              className="w-full py-3 bg-emerald-500 hover:bg-emerald-400 text-slate-950 font-bold rounded-xl text-sm"
            >
              Return to Borrower Dashboard
            </button>
          </div>
        )}
      </div>
    </div>
  );
}
