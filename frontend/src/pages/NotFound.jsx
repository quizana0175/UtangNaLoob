import React from 'react';
import { useAuth } from '../context/AuthContext';

/** Shown for any address the app does not know (e.g. a mistyped link). */
export default function NotFound({ path, onNavigate }) {
  const { isAuthenticated, getDashboardRoute } = useAuth();

  return (
    <div className="min-h-[75vh] flex items-center justify-center px-4">
      <div className="max-w-md w-full bg-slate-900 border border-slate-800 rounded-3xl p-8 text-center shadow-2xl">
        <div className="w-16 h-16 mx-auto rounded-2xl bg-slate-800 text-slate-300 flex items-center justify-center text-2xl font-black mb-4 border border-slate-700">
          404
        </div>
        <h2 className="text-2xl font-black text-white mb-2">Page not found</h2>
        <p className="text-slate-400 text-sm mb-6">
          There is no page at <span className="font-mono text-slate-300 break-all">{path}</span>. Check the link, or go back to
          {isAuthenticated ? ' your dashboard.' : ' the sign-in page.'}
        </p>
        <button
          onClick={() => onNavigate(isAuthenticated ? getDashboardRoute() : '/login')}
          className="w-full py-3 px-4 bg-emerald-600 hover:bg-emerald-500 text-white rounded-xl font-bold transition shadow-lg shadow-emerald-600/20"
        >
          {isAuthenticated ? 'Go to my dashboard' : 'Go to sign in'}
        </button>
      </div>
    </div>
  );
}
