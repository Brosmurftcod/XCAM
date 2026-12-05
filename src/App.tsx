/**
 * @license
 * SPDX-License-Identifier: Apache-2.0
 */

import { useMemo, useState } from 'react';
import {
  AlertTriangle,
  Check,
  Copy,
  Download,
  FileCode2,
  FileText,
  FolderOpen,
  Search,
} from 'lucide-react';
import androidData from './data/androidFiles.json';

interface AndroidFile {
  path: string;
  lines: number;
  bytes: number;
  content: string;
}

const files: AndroidFile[] = androidData.files;

function shortName(path: string): string {
  const parts = path.split('/');
  return parts[parts.length - 1] ?? path;
}

function folderLabel(path: string): string {
  if (!path.includes('/')) return 'root';
  if (path.startsWith('gradle/')) return 'gradle';
  if (path.includes('/test/')) return 'unit-tests';
  if (path.includes('/res/')) return 'res';
  const match = path.match(/com\/xcam\/camera\/([^/]+)\//);
  if (match) return `com.xcam.camera.${match[1]}`;
  if (path.includes('com/xcam/camera/')) return 'com.xcam.camera';
  return 'app';
}

export default function App() {
  const [selectedPath, setSelectedPath] = useState<string>(
    files.find((f) => f.path === 'BUILD_INSTRUCTIONS.md')?.path ?? files[0]?.path ?? ''
  );
  const [query, setQuery] = useState('');
  const [copied, setCopied] = useState(false);

  const filteredFiles = useMemo(() => {
    const q = query.trim().toLowerCase();
    if (!q) return files;
    return files.filter((f) => f.path.toLowerCase().includes(q));
  }, [query]);

  const grouped = useMemo(() => {
    const map = new Map<string, AndroidFile[]>();
    for (const file of filteredFiles) {
      const group = folderLabel(file.path);
      const list = map.get(group) ?? [];
      list.push(file);
      map.set(group, list);
    }
    return Array.from(map.entries());
  }, [filteredFiles]);

  const activeFile = useMemo(
    () => files.find((f) => f.path === selectedPath) ?? files[0],
    [selectedPath]
  );

  const handleCopy = async () => {
    if (!activeFile) return;
    await navigator.clipboard.writeText(activeFile.content);
    setCopied(true);
    setTimeout(() => setCopied(false), 1800);
  };

  return (
    <div className="flex h-screen w-screen flex-col overflow-hidden bg-[#09090b] text-zinc-100">
      {/* Header */}
      <header className="flex shrink-0 flex-wrap items-center justify-between gap-4 border-b border-zinc-800 bg-[#0d0d11] px-5 py-3.5">
        <div className="min-w-0">
          <div className="flex items-center gap-2.5">
            <h1 className="text-base font-semibold tracking-tight text-white">
              XCAM — Native Android Project
            </h1>
            <span className="border border-zinc-700 bg-zinc-900 px-2 py-0.5 font-mono text-[11px] text-zinc-300">
              {androidData.totalFiles} files · {androidData.totalLines.toLocaleString()} lines
            </span>
          </div>
          <p className="mt-0.5 text-xs text-zinc-400">
            Kotlin · Camera2 API · OpenGL ES 3.0 · AGSL Liquid Glass · Target: Xiaomi 14 (Snapdragon 8 Gen 3, Android 16 / HyperOS)
          </p>
        </div>

        <a
          href="/xcam-android-project.zip"
          download="XCAM-Xiaomi14-Android.zip"
          className="inline-flex items-center gap-2 bg-amber-500 px-4 py-2 text-xs font-semibold text-zinc-950 transition-colors hover:bg-amber-400"
        >
          <Download className="h-3.5 w-3.5" />
          Download Gradle Project (.zip)
        </a>
      </header>

      {/* Honest Toolchain Blocker Notice */}
      <div className="flex shrink-0 items-start gap-2.5 border-b border-amber-500/25 bg-amber-500/8 px-5 py-2.5 text-xs text-amber-200/90">
        <AlertTriangle className="mt-0.5 h-4 w-4 shrink-0 text-amber-400" />
        <p className="leading-relaxed">
          <strong className="font-semibold text-amber-300">APK not compiled in this environment:</strong>{' '}
          No JDK, Gradle, Android SDK (API 36), or physical Xiaomi 14 device is installed here. This viewer only exposes the native Android source files written under <code className="font-mono text-amber-100">/android/</code> (not a web camera prototype). Download the archive and run <code className="font-mono text-amber-100">./gradlew :app:assembleDebug</code> in Android Studio.
        </p>
      </div>

      {/* Main Split Explorer */}
      <main className="flex min-h-0 flex-1 overflow-hidden">
        {/* File Sidebar */}
        <aside className="flex w-72 shrink-0 flex-col border-r border-zinc-800 bg-[#0b0b0f] sm:w-80">
          <div className="border-b border-zinc-800 p-2.5">
            <label htmlFor="file-search" className="sr-only">
              Filter Android project files
            </label>
            <div className="relative">
              <Search className="pointer-events-none absolute left-2.5 top-1/2 h-3.5 w-3.5 -translate-y-1/2 text-zinc-500" />
              <input
                id="file-search"
                type="text"
                value={query}
                onChange={(e) => setQuery(e.target.value)}
                placeholder="Filter files (e.g. HorizonLock)…"
                className="w-full border border-zinc-800 bg-zinc-950 py-1.5 pl-8 pr-2.5 text-xs text-zinc-200 placeholder-zinc-500 outline-none focus:border-zinc-600"
              />
            </div>
          </div>

          <nav aria-label="Android source files" className="min-h-0 flex-1 overflow-y-auto p-2">
            {grouped.map(([group, items]) => (
              <div key={group} className="mb-3">
                <div className="flex items-center gap-1.5 px-2 py-1 font-mono text-[10px] font-medium uppercase tracking-wider text-zinc-500">
                  <FolderOpen className="h-3 w-3 shrink-0" />
                  <span className="truncate">{group}</span>
                </div>
                <div className="space-y-0.5">
                  {items.map((file) => {
                    const isSelected = activeFile?.path === file.path;
                    const isDoc = file.path.endsWith('.md');
                    return (
                      <button
                        key={file.path}
                        type="button"
                        onClick={() => setSelectedPath(file.path)}
                        className={`flex w-full items-center justify-between gap-2 px-2.5 py-1.5 text-left text-xs transition-colors ${
                          isSelected
                            ? 'bg-zinc-800 text-white font-medium'
                            : 'text-zinc-400 hover:bg-zinc-900 hover:text-zinc-200'
                        }`}
                      >
                        <span className="flex min-w-0 items-center gap-2">
                          {isDoc ? (
                            <FileText className="h-3.5 w-3.5 shrink-0 text-amber-400/80" />
                          ) : (
                            <FileCode2 className="h-3.5 w-3.5 shrink-0 text-cyan-400/80" />
                          )}
                          <span className="truncate font-mono text-[11px]">{shortName(file.path)}</span>
                        </span>
                        <span className="shrink-0 font-mono text-[10px] text-zinc-500">
                          {file.lines}L
                        </span>
                      </button>
                    );
                  })}
                </div>
              </div>
            ))}
          </nav>
        </aside>

        {/* Source Viewer */}
        <section className="flex min-w-0 flex-1 flex-col bg-[#09090b]">
          {activeFile && (
            <>
              <div className="flex shrink-0 items-center justify-between gap-3 border-b border-zinc-800 bg-[#0d0d11] px-4 py-2">
                <div className="min-w-0 font-mono text-xs text-zinc-300">
                  <span className="text-zinc-500">android/</span>
                  {activeFile.path}
                </div>
                <div className="flex shrink-0 items-center gap-3">
                  <span className="font-mono text-[11px] text-zinc-500">
                    {activeFile.lines} lines · {(activeFile.bytes / 1024).toFixed(1)} KB
                  </span>
                  <button
                    type="button"
                    onClick={handleCopy}
                    className="inline-flex items-center gap-1.5 border border-zinc-700 bg-zinc-900 px-2.5 py-1 text-[11px] text-zinc-200 transition-colors hover:border-zinc-500 hover:text-white"
                  >
                    {copied ? <Check className="h-3 w-3 text-emerald-400" /> : <Copy className="h-3 w-3" />}
                    {copied ? 'Copied' : 'Copy'}
                  </button>
                </div>
              </div>
              <div className="min-h-0 flex-1 overflow-auto p-4">
                <pre className="font-mono text-[12px] leading-5 text-zinc-200 whitespace-pre">
                  {activeFile.content}
                </pre>
              </div>
            </>
          )}
        </section>
      </main>
    </div>
  );
}
