"use client";

import { useEffect, useRef, useState } from "react";
import type { FormEvent } from "react";
import { Activity, ArrowDown, ArrowRight, ChevronRight, CircleAlert, FileText, GitFork,
  History, KeyRound, LoaderCircle, Moon, Package, ScanLine, ShieldCheck, Sun, Workflow } from "lucide-react";
import { createApi, describeError, normalizeRepository } from "../lib/api";
import { isActive, pollScan } from "../lib/polling";
import { formatDate, label } from "../lib/presentation";
import type { ScanResults, ScanStatus } from "../lib/types";
import { Report, StatusPill } from "./report";

const api = createApi();
const checks = [
  { icon: KeyRound, name: "Exposed secrets", text: "Known credential signatures with redacted evidence." },
  { icon: Package, name: "Dependency advisories", text: "OSV matches for supported npm and Maven versions." },
  { icon: Workflow, name: "GitHub Actions", text: "Third-party actions that aren’t pinned to a commit." },
  { icon: FileText, name: "Documentation & tests", text: "README and test-file presence at the scanned revision." },
];

type HistoryState = { key: string; items?: ScanStatus[]; error?: string };

export function Workspace() {
  const [light, setLight] = useState(false);
  const [input, setInput] = useState("");
  const [repository, setRepository] = useState("");
  const [scan, setScan] = useState<ScanStatus | null>(null);
  const [report, setReport] = useState<ScanResults | null>(null);
  const [busy, setBusy] = useState<"submit" | "report" | null>(null);
  const [inputError, setInputError] = useState<string | null>(null);
  const [operationError, setOperationError] = useState<string | null>(null);
  const [progressMessage, setProgressMessage] = useState<string | null>(null);
  const [historyState, setHistoryState] = useState<HistoryState | null>(null);
  const [historyRevision, setHistoryRevision] = useState(0);
  const [downloading, setDownloading] = useState(false);
  const [downloadError, setDownloadError] = useState<string | null>(null);
  const operation = useRef<AbortController | null>(null);
  const download = useRef<AbortController | null>(null);
  const reportHeading = useRef<HTMLHeadingElement>(null);
  const historyKey = `${repository}:${historyRevision}`;

  useEffect(() => () => {
    operation.current?.abort();
    download.current?.abort();
  }, []);

  useEffect(() => {
    if (!repository) return;
    const controller = new AbortController();
    api.history(repository, controller.signal).then(({ items }) => {
      if (!controller.signal.aborted) setHistoryState({ key: historyKey, items });
    }).catch(error => {
      if (!controller.signal.aborted) setHistoryState({ key: historyKey, error: describeError(error) });
    });
    return () => controller.abort();
  }, [repository, historyKey]);

  useEffect(() => {
    if (report) reportHeading.current?.focus();
  }, [report]);

  function validateInput(): string | null {
    try {
      const slug = normalizeRepository(input);
      setInputError(null);
      return slug;
    } catch (error) {
      setInputError(describeError(error));
      return null;
    }
  }

  function begin(action: "submit" | "report") {
    operation.current?.abort();
    download.current?.abort();
    const controller = new AbortController();
    operation.current = controller;
    setBusy(action);
    setOperationError(null);
    setProgressMessage(null);
    setDownloadError(null);
    setDownloading(false);
    setReport(null);
    return controller;
  }

  async function loadReport(initial: ScanStatus, controller: AbortController) {
    setScan(initial);
    const final = await pollScan(initial, api.status, setScan, controller.signal,
      error => setProgressMessage(error ? describeError(error) : null));
    const result = await api.results(final.id, controller.signal);
    if (controller.signal.aborted) return;
    setReport(result);
    setScan(result.scan);
    setHistoryRevision(value => value + 1);
  }

  function finish(controller: AbortController) {
    if (!controller.signal.aborted) {
      operation.current = null;
      setBusy(null);
      setProgressMessage(null);
    }
  }

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (operation.current) return;
    const slug = validateInput();
    if (!slug) return;
    const controller = begin("submit");
    setRepository(slug);
    setScan(null);
    try {
      const initial = await api.submit(slug, controller.signal);
      if (controller.signal.aborted) return;
      await loadReport(initial, controller);
    } catch (error) {
      if (!controller.signal.aborted) setOperationError(describeError(error));
    } finally {
      finish(controller);
    }
  }

  async function openScan(item: ScanStatus, refreshStatus = false) {
    if (operation.current) return;
    const controller = begin("report");
    setScan(item);
    try {
      const current = refreshStatus ? await api.status(item.id, controller.signal) : item;
      if (!controller.signal.aborted) await loadReport(current, controller);
    } catch (error) {
      if (!controller.signal.aborted) setOperationError(describeError(error));
    } finally {
      finish(controller);
    }
  }

  function viewHistory() {
    const slug = validateInput();
    if (!slug) return;
    if (slug !== repository) {
      setReport(null);
      setScan(null);
      setOperationError(null);
      setDownloadError(null);
      download.current?.abort();
      setDownloading(false);
    }
    setRepository(slug);
    setHistoryRevision(value => value + 1);
    document.getElementById("history-heading")?.focus();
  }

  async function downloadReport() {
    if (!report || download.current) return;
    const id = report.scan.id;
    const controller = new AbortController();
    download.current = controller;
    setDownloading(true);
    setDownloadError(null);
    try {
      const blob = await api.exportReport(id, controller.signal);
      if (controller.signal.aborted) return;
      const url = URL.createObjectURL(blob);
      const anchor = document.createElement("a");
      anchor.href = url;
      anchor.download = /^[\da-f-]{36}$/i.test(id) ? `devguard-${id}.json` : "devguard-report.json";
      document.body.append(anchor);
      anchor.click();
      anchor.remove();
      setTimeout(() => URL.revokeObjectURL(url), 1_000);
    } catch (error) {
      if (!controller.signal.aborted) setDownloadError(describeError(error));
    } finally {
      if (download.current === controller) {
        download.current = null;
        setDownloading(false);
      }
    }
  }

  const currentHistory = historyState?.key === historyKey ? historyState : null;
  const working = !!busy;
  const busyMessage = scan && isActive(scan) ? (scan.state === "accepted" ? "Waiting for a scan worker" : "Checking repository files")
    : scan ? "Loading your report" : "Submitting repository";
  return (
    <div className="app" data-theme={light ? "light" : "dark"}>
      <a href="#analyze" className="skip-link">Skip to analysis</a>
      <header className="site-header">
        <div className="shell header-inner">
          <a className="brand" href="#analyze"><span className="brand-icon"><ShieldCheck size={21} aria-hidden="true" /></span>
            <span>DevGuard <b>AI</b></span></a>
          <nav aria-label="Main navigation">
            <a href="#analyze">Analyze</a><a href="#checks">Checks</a><a href="#history">History</a>
          </nav>
          <button className="theme-button" type="button" aria-label={light ? "Switch to dark theme" : "Switch to light theme"}
            onClick={() => setLight(value => !value)}>
            {light ? <Moon size={17} aria-hidden="true" /> : <Sun size={17} aria-hidden="true" />}
          </button>
        </div>
      </header>

      <main className="shell main-content">
        <section className="hero" id="analyze" aria-labelledby="hero-title">
          <div className="hero-copy">
            <p className="eyebrow"><GitFork size={15} aria-hidden="true" /> Public GitHub repositories</p>
            <h1 id="hero-title">Know what’s in<br className="desktop-break" /> <em>your repository.</em></h1>
            <p className="hero-description">Find security and maintenance gaps with evidence you can trace back to a specific commit.</p>

            <form onSubmit={submit} className="analysis-form" noValidate>
              <label htmlFor="repository">GitHub repository</label>
              <div className="input-row">
                <div className="input-wrap">
                  <GitFork size={17} aria-hidden="true" />
                  <input id="repository" type="text" inputMode="url" autoComplete="off" autoCapitalize="none" spellCheck={false}
                    placeholder="https://github.com/owner/repo" maxLength={170} value={input}
                    aria-invalid={!!inputError} aria-describedby={inputError ? "repository-error" : "repository-help"}
                    onChange={event => { setInput(event.target.value); setInputError(null); }} />
                </div>
                <button type="submit" className="button primary" disabled={working}>
                  {busy === "submit" ? <LoaderCircle size={17} className="spin" aria-hidden="true" /> : <ScanLine size={17} aria-hidden="true" />}
                  Analyze Repository <ArrowRight size={16} className="button-arrow" aria-hidden="true" />
                </button>
              </div>
              {inputError ? <p className="error-text" id="repository-error" role="alert">{inputError}</p>
                : <div className="form-footer">
                  <p id="repository-help">Use an HTTPS GitHub URL or <code>owner/repo</code>.</p>
                  <button type="button" className="text-button" disabled={working} onClick={viewHistory}>
                    View history <ArrowDown size={13} aria-hidden="true" />
                  </button>
                </div>}
            </form>
          </div>

          <section className="checks-panel panel" id="checks" aria-labelledby="checks-heading">
            <div className="checks-header">
              <span className="checks-symbol"><ShieldCheck size={20} aria-hidden="true" /></span>
              <div><h2 id="checks-heading">What DevGuard checks</h2><p>Static analysis at a pinned commit</p></div>
            </div>
            <ul>
              {checks.map(({ icon: Icon, name, text }) => <li key={name}>
                <span className="check-icon"><Icon size={18} aria-hidden="true" /></span>
                <div><h3>{name}</h3><p>{text}</p></div>
              </li>)}
            </ul>
            <p className="checks-note"><ShieldCheck size={14} aria-hidden="true" /> Repository code stays unexecuted.</p>
          </section>
        </section>

        <div className="workspace-grid">
          <section aria-labelledby="results-heading" className="workspace-results">
            <div className="workspace-title">
              <div className="title-icon"><Activity size={18} aria-hidden="true" /></div>
              <h2 id="results-heading" tabIndex={-1} ref={reportHeading}>Scan results</h2>
              {scan && <StatusPill state={scan.state} />}
            </div>
            {report ? <Report result={report} onDownload={downloadReport} downloading={downloading} downloadError={downloadError} />
              : <div className="panel empty-results" aria-busy={working}>
                <div className="empty-icon">{working ? <LoaderCircle size={26} className="spin" aria-hidden="true" />
                  : operationError ? <CircleAlert size={26} aria-hidden="true" /> : <ScanLine size={26} aria-hidden="true" />}</div>
                {working ? <div role="status"><h3>{busyMessage}</h3><p>{progressMessage ?? (scan && isActive(scan)
                  ? "Checking for updates every two seconds." : "Waiting for the scan service.")}</p>{scan && <code>{scan.repository}</code>}</div>
                  : operationError ? <><div role="alert"><h3>Couldn’t load the scan</h3><p>{operationError}</p></div>
                    {scan && <button type="button" className="button secondary" onClick={() => openScan(scan, true)}>Check scan again</button>}</>
                    : <><h3>No report selected</h3><p>Analyze a repository or open a previous scan to view its findings and health score.</p></>}
              </div>}
          </section>

          <aside id="history" aria-labelledby="history-heading">
            <div className="workspace-title">
              <div className="title-icon"><History size={18} aria-hidden="true" /></div>
              <h2 id="history-heading" tabIndex={-1}>Recent scans</h2>
            </div>
            <div className="panel history-panel" aria-busy={!!repository && !currentHistory}>
              {repository && <p className="history-repo"><GitFork size={15} aria-hidden="true" /><code>{repository}</code></p>}
              {!repository ? <div className="history-empty">
                <History size={21} aria-hidden="true" /><p>Choose a repository to see its recent scans.</p>
              </div> : !currentHistory ? <p className="history-empty" role="status"><LoaderCircle size={18} className="spin" aria-hidden="true" />Loading scan history…</p>
                : currentHistory.error ? <div className="history-empty"><p role="alert">{currentHistory.error}</p>
                  <button className="text-button" type="button" onClick={() => setHistoryRevision(value => value + 1)}>Retry history</button></div>
                  : currentHistory.items?.length ? <ul className="history-list">
                    {currentHistory.items.map(item => <li key={item.id}>
                      <button type="button" disabled={working} onClick={() => openScan(item)} aria-current={item.id === scan?.id ? "true" : undefined}>
                        <div><StatusPill state={item.state} />
                          <time dateTime={item.finishedAt ?? item.acceptedAt}>{formatDate(item.finishedAt ?? item.acceptedAt)}</time></div>
                        <div className="history-score">
                          <span>{item.score == null ? "No score" : `${item.score}/100`}</span>
                          {item.state === "partial" && item.score != null && <small>Provisional</small>}
                        </div>
                        <ChevronRight size={16} aria-hidden="true" />
                      </button>
                    </li>)}
                  </ul> : <p className="history-empty">No recent public-verified scans for this repository.</p>}
            </div>
          </aside>
        </div>
      </main>

      <footer className="site-footer"><div className="shell footer-inner">
        <span><ShieldCheck size={16} aria-hidden="true" /> DevGuard AI</span>
        <span>Repository intelligence for public GitHub projects</span>
      </div></footer>
      <span className="sr-only" aria-live="polite">{report ? `Report loaded. ${label(report.scan.state)}.` : ""}</span>
    </div>
  );
}
