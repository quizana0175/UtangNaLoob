import React, { useEffect, useState } from 'react';
import { fetchAuthorizedDocumentUrl } from '../services/api';

export default function SecureDocumentViewer({ url, label, className = 'w-full h-48' }) {
  const [resolved, setResolved] = useState(null);
  const [error, setError] = useState(false);

  useEffect(() => {
    let active = true;
    let blobUrlToRevoke = null;
    setResolved(null);
    setError(false);

    if (!url) return;

    fetchAuthorizedDocumentUrl(url)
      .then((res) => {
        if (!active) {
          if (res?.isBlob && res?.url) URL.revokeObjectURL(res.url);
          return;
        }
        if (res?.isBlob) blobUrlToRevoke = res.url;
        setResolved(res);
      })
      .catch(() => {
        if (active) setError(true);
      });

    return () => {
      active = false;
      if (blobUrlToRevoke) URL.revokeObjectURL(blobUrlToRevoke);
    };
  }, [url]);

  if (!url) {
    return (
      <div className={`${className} rounded-xl bg-slate-900 border border-slate-800 flex items-center justify-center text-xs text-slate-500`}>
        No document uploaded
      </div>
    );
  }

  if (error) {
    return (
      <div className={`${className} rounded-xl bg-slate-900 border border-rose-800/40 flex flex-col items-center justify-center text-xs text-rose-300 p-3 text-center`}>
        <span>Unable to preview document</span>
        <span className="text-[10px] text-slate-500 mt-1 break-all">{url}</span>
      </div>
    );
  }

  if (!resolved) {
    return (
      <div className={`${className} rounded-xl bg-slate-900 border border-slate-800 flex items-center justify-center text-xs text-slate-400`}>
        Loading encrypted document...
      </div>
    );
  }

  if (resolved.isPdf) {
    return (
      <div className={`${className} rounded-xl overflow-hidden bg-slate-900 border border-slate-800 flex flex-col`}>
        <iframe src={resolved.url} title={label || 'PDF Document'} className="w-full flex-1 bg-white" />
        <a
          href={resolved.url}
          target="_blank"
          rel="noopener noreferrer"
          className="text-[11px] text-emerald-400 hover:underline text-center py-1 bg-slate-950 border-t border-slate-800"
        >
          Open PDF in New Tab
        </a>
      </div>
    );
  }

  return (
    <div className={`${className} rounded-xl overflow-hidden bg-slate-900 border border-slate-800 relative group`}>
      <img src={resolved.url} alt={label || 'KYC Document'} className="w-full h-full object-contain" />
      <a
        href={resolved.url}
        target="_blank"
        rel="noopener noreferrer"
        className="absolute bottom-2 right-2 px-2 py-1 bg-slate-950/85 text-emerald-300 text-[10px] font-semibold rounded border border-slate-700 opacity-0 group-hover:opacity-100 transition"
      >
        Zoom
      </a>
    </div>
  );
}
