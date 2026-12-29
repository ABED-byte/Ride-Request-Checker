/**
 * @license
 * SPDX-License-Identifier: Apache-2.0
 */

import { useMemo, useState } from 'react';
import JSZip from 'jszip';
import { Check, Copy, Download, FileCode2 } from 'lucide-react';

const rawFiles = import.meta.glob('/android-app/**/*', {
  query: '?raw',
  import: 'default',
  eager: true,
}) as Record<string, string>;

export default function App() {
  const files = useMemo(
    () =>
      Object.entries(rawFiles)
        .map(([path, content]) => ({
          path: path.replace('/android-app/', ''),
          content,
        }))
        .sort((a, b) => a.path.localeCompare(b.path)),
    []
  );

  const [selectedPath, setSelectedPath] = useState<string>(
    files.find((f) => f.path === 'README_SETUP.md')?.path ?? files[0]?.path ?? ''
  );
  const [copied, setCopied] = useState(false);
  const [downloading, setDownloading] = useState(false);

  const activeFile = files.find((f) => f.path === selectedPath) ?? files[0];

  const handleCopy = async () => {
    if (!activeFile) return;
    try {
      await navigator.clipboard.writeText(activeFile.content);
      setCopied(true);
      setTimeout(() => setCopied(false), 1500);
    } catch {
      setCopied(false);
    }
  };

  const handleDownloadZip = async () => {
    if (files.length === 0 || downloading) return;
    setDownloading(true);
    try {
      const zip = new JSZip();
      const root = zip.folder('android-app');
      if (root) {
        for (const file of files) {
          root.file(file.path, file.content);
        }
      }
      const blob = await zip.generateAsync({ type: 'blob' });
      const url = URL.createObjectURL(blob);
      const a = document.createElement('a');
      a.href = url;
      a.download = 'android-app.zip';
      document.body.appendChild(a);
      a.click();
      a.remove();
      URL.revokeObjectURL(url);
    } finally {
      setDownloading(false);
    }
  };

  return (
    <div className="min-h-screen bg-slate-50 text-slate-900">
      <header className="border-b border-slate-200 bg-white px-6 py-4">
        <div className="mx-auto flex max-w-6xl flex-wrap items-center justify-between gap-4">
          <div className="flex items-center gap-4 min-w-0">
            <h1 className="text-lg font-semibold tracking-tight whitespace-nowrap shrink-0">
              Auto Ride Accepter
            </h1>
            <span className="hidden text-xs text-slate-500 whitespace-nowrap shrink-0 sm:inline">
              com.rapido.rider · Motorola Edge 50 Fusion · Android 16 (API 36)
            </span>
          </div>
          <button
            onClick={handleDownloadZip}
            disabled={downloading || files.length === 0}
            className="flex items-center gap-2 rounded-lg bg-emerald-700 px-4 py-2 text-xs font-semibold text-white transition-colors hover:bg-emerald-800 disabled:opacity-50 whitespace-nowrap shrink-0"
          >
            <Download className="h-4 w-4" />
            {downloading ? 'Preparing ZIP…' : `Download android-app.zip (${files.length} files)`}
          </button>
        </div>
      </header>

      <main className="mx-auto grid max-w-6xl grid-cols-1 gap-6 p-6 md:grid-cols-[280px_1fr]">
        <aside className="rounded-xl border border-slate-200 bg-white p-3">
          <div className="px-2 pb-2 text-xs font-semibold text-slate-500">
            Android Project Files ({files.length})
          </div>
          <nav className="flex flex-col gap-1">
            {files.map((file) => {
              const active = file.path === activeFile?.path;
              return (
                <button
                  key={file.path}
                  onClick={() => {
                    setSelectedPath(file.path);
                    setCopied(false);
                  }}
                  className={`flex items-center gap-2 rounded-lg px-2.5 py-2 text-left text-xs transition-colors ${
                    active
                      ? 'bg-slate-900 font-semibold text-white'
                      : 'text-slate-700 hover:bg-slate-100'
                  }`}
                >
                  <FileCode2 className="h-3.5 w-3.5 shrink-0" />
                  <span className="truncate">{file.path}</span>
                </button>
              );
            })}
          </nav>
        </aside>

        <section className="flex min-w-0 flex-col overflow-hidden rounded-xl border border-slate-200 bg-white">
          <div className="flex items-center justify-between gap-4 border-b border-slate-200 px-4 py-3">
            <span className="truncate font-mono text-xs font-semibold text-slate-800">
              {activeFile?.path}
            </span>
            <button
              onClick={handleCopy}
              className="flex items-center gap-1.5 rounded-lg bg-slate-900 px-3 py-1.5 text-xs font-medium text-white transition-colors hover:bg-slate-800 whitespace-nowrap shrink-0"
            >
              {copied ? <Check className="h-3.5 w-3.5" /> : <Copy className="h-3.5 w-3.5" />}
              {copied ? 'Copied' : 'Copy file'}
            </button>
          </div>
          <pre className="overflow-x-auto bg-slate-950 p-4 font-mono text-xs leading-relaxed text-slate-100">
            <code>{activeFile?.content}</code>
          </pre>
        </section>
      </main>
    </div>
  );
}
