import type { CSSProperties } from "react";
import { ArrowUpRight, Check, CircleAlert, Download, GitCommitHorizontal, ShieldAlert } from "lucide-react";
import { evidenceLink } from "../lib/api";
import { bytes, formatDate, label } from "../lib/presentation";
import type { Finding, ScanResults, ScanStatus } from "../lib/types";

const severityOrder = ["high", "medium", "low"] as const;

export function StatusPill({ state }: { state: string }) {
  return <span className={`status-pill status-${state}`}><span aria-hidden="true" />{label(state)}</span>;
}

function Evidence({ finding, scan }: { finding: Finding; scan: ScanStatus }) {
  const { path, line, packageName, version, advisoryId, ecosystem, occurrence } = finding.evidence;
  const href = path ? evidenceLink(scan.repository, scan.commitSha, path) : null;
  const location = path ? `${path}${line ? `:${line}` : ""}` : null;
  return (
    <div className="finding-evidence">
      {advisoryId && <code>{advisoryId}</code>}
      {packageName && <code>{ecosystem ? `${ecosystem} · ` : ""}{packageName}{version ? `@${version}` : ""}</code>}
      {location && (href
        ? <a className="file-link" href={line && Number.isSafeInteger(line) && line > 0 ? `${href}#L${line}` : href}
            target="_blank" rel="noopener noreferrer"><code>{location}</code><ArrowUpRight size={13} aria-hidden="true" /></a>
        : <code>{location}</code>)}
      {!path && (line != null || occurrence != null) && <span>Path withheld{line != null ? ` · line ${line}` : ""}</span>}
      {occurrence != null && <span>Reference {occurrence}</span>}
      {finding.evidence.context === "test_or_fixture" && <span>Test or fixture path. This match may be synthetic. Verify the source.</span>}
    </div>
  );
}

export function Report({
  result, downloading, downloadError, onDownload,
}: { result: ScanResults; downloading: boolean; downloadError: string | null; onDownload: () => void }) {
  const { scan, checks, scope, findings, scoreBreakdown } = result;
  const score = scoreBreakdown?.value ?? scan.score;
  const provisional = score != null && (scan.state === "partial" || scoreBreakdown?.provisional);
  const failed = scan.state === "failed" || scan.state === "rejected";
  const inspected = Object.entries(scope.omissions);
  return (
    <article aria-label="Repository report" className="report">
      <section className="report-intro panel">
        <div className="report-meta">
          <StatusPill state={scan.state} />
          <h3>{scan.repository}</h3>
          <p className="commit"><GitCommitHorizontal size={17} aria-hidden="true" />{scan.commitSha
            ? <code>{scan.commitSha}</code> : "Pinned commit unavailable"}</p>
          {scan.finishedAt && <p className="report-time">Finished <time dateTime={scan.finishedAt}>{formatDate(scan.finishedAt)}</time></p>}
        </div>
        <div className="report-score">
          {provisional ? <div>
            <p className="caution">Provisional score</p>
            <p><strong>{score}</strong> / 100 on completed checks</p>
            <p>{scoreBreakdown ? `${scoreBreakdown.evaluatedWeight} of 100 possible points evaluated`
              : "Evaluated weight unavailable"}. Security coverage is incomplete.</p>
          </div> : <>
            <div className={`score-ring${score == null ? " score-unavailable" : ""}`}
              style={{ "--score": `${score ?? 0}%` } as CSSProperties}>
              <div>{score == null ? <span>—</span> : <><strong>{score}</strong><small>/ 100</small></>}</div>
            </div>
            <div><strong>Health score</strong><p>{score == null ? "Unavailable" : "Completed checks"}</p></div>
          </>}
        </div>
        <div className="report-actions">
          <button className="button secondary" type="button" onClick={onDownload} disabled={downloading}>
            <Download size={16} aria-hidden="true" />{downloading ? "Preparing JSON…" : "Download JSON"}
          </button>
          {downloadError && <p className="error-text" role="alert">{downloadError}</p>}
        </div>
      </section>

      {scan.reasonCode && <div className={`notice ${failed ? "danger" : ""}`} role="status">
        <CircleAlert size={17} aria-hidden="true" />
        <p><strong>{failed ? "Scan could not complete" : "Coverage is incomplete"}</strong>
          <span>{label(scan.reasonCode)}</span></p>
      </div>}

      <section className="panel report-section" aria-labelledby="findings-heading">
        <div className="section-top">
          <h3 id="findings-heading">Findings</h3>
          {findings.length > 0 && <span className="count">{findings.length} reported</span>}
        </div>
        {findings.length === 0 && <p className="muted inline-message">{failed ? "No findings were available for this scan."
          : "No findings were reported in the inspected scope."}</p>}
        {severityOrder.map(severity => {
          const group = findings.filter(finding => finding.severity === severity);
          if (!group.length) return null;
          return (
            <section key={severity} className="severity-group" aria-label={`${label(severity)} severity findings`}>
              <h4><span className={`severity severity-${severity}`}><ShieldAlert size={14} aria-hidden="true" />
                {label(severity)} severity</span><span className="count">{group.length}</span></h4>
              <ul>{group.map(finding => <li key={finding.id} className="finding">
                <p>{finding.message}</p>
                <code className="rule-id">{finding.ruleId}</code>
                <Evidence finding={finding} scan={scan} />
              </li>)}</ul>
            </section>
          );
        })}
      </section>

      <section className="panel report-section" aria-labelledby="outcomes-heading">
        <div className="section-top"><h3 id="outcomes-heading">Check outcomes</h3></div>
        {checks.length === 0 && <p className="muted inline-message">No check outcomes were returned.</p>}
        <ul className="outcomes">
          {checks.map(check => <li key={check.id}>
            <div className="check-title"><strong>{label(check.id)}</strong><StatusPill state={check.outcome} /></div>
            {check.reasonCodes.filter(reason => !failed || reason !== scan.reasonCode)
              .map(reason => <p key={reason} className="muted">{label(reason)}</p>)}
            <p className="metrics">{Object.entries(check.counts).filter(([, count]) => count > 0)
              .map(([key, count]) => <span key={key}>{label(key)} <strong>{count.toLocaleString()}</strong></span>)}</p>
            {check.paths.length > 0 && <ul className="check-paths">{check.paths.map(path => <li key={path}><code>{path}</code></li>)}</ul>}
          </li>)}
        </ul>
      </section>

      <section className="panel report-section" aria-labelledby="deductions-heading">
        <div className="section-top"><h3 id="deductions-heading">Score deductions</h3><span className="count">Policy v{result.policyVersion}</span></div>
        {scoreBreakdown ? <>
          <p className="muted inline-message">{scoreBreakdown.earnedPoints} earned points from {scoreBreakdown.evaluatedWeight} evaluated
            points out of 100. {provisional && "Incomplete checks are excluded from the score."}</p>
          <div className="deductions-scroll"><table>
            <thead><tr><th scope="col">Check</th><th scope="col">Weight</th><th scope="col">Deducted</th></tr></thead>
            <tbody>{scoreBreakdown.checks.map(check => <tr key={check.checkId}>
              <th scope="row">{label(check.checkId)}</th><td>{check.weight}</td>
              <td>{check.deductedPoints == null ? `${label(check.outcome)} · excluded` : check.deductedPoints === 0 ? "0" : `−${check.deductedPoints}`}</td>
            </tr>)}</tbody>
          </table></div>
        </> : <p className="muted inline-message">A deduction breakdown was unavailable for this scan.</p>}
      </section>

      <section className="panel report-section" aria-labelledby="scope-heading">
        <div className="section-top"><h3 id="scope-heading">Inspection scope</h3><span className="count">Ruleset v{result.rulesetVersion}</span></div>
        <dl className="scope-grid">
          <div><dt>Tree inventory</dt><dd>{scope.treeComplete ? "Complete" : "Incomplete"}</dd></div>
          <div><dt>Tree entries</dt><dd>{scope.treeEntries.toLocaleString()}</dd></div>
          <div><dt>File reads</dt><dd>{scope.blobAttempts.toLocaleString()}</dd></div>
          <div><dt>File content</dt><dd>{bytes(scope.blobBytes)}</dd></div>
          <div><dt>GitHub requests</dt><dd>{scope.githubRequests.toLocaleString()}</dd></div>
          <div><dt>Tree data</dt><dd>{bytes(scope.treeBytes)}</dd></div>
        </dl>
        {inspected.length ? <ul className="omissions">
          {inspected.map(([code, count]) => <li key={code}><span>{label(code)}</span><strong>{count.toLocaleString()}</strong></li>)}
        </ul> : <p className="scope-clear"><Check size={14} aria-hidden="true" />No scope omissions were reported.</p>}
        {Object.keys(scope.caps).length > 0 && <details className="caps"><summary>Scan limits</summary><dl>
          {Object.entries(scope.caps).map(([name, value]) => <div key={name}><dt>{label(name)}</dt>
            <dd>{name.endsWith("Bytes") ? bytes(value) : value.toLocaleString()}</dd></div>)}
        </dl></details>}
      </section>
    </article>
  );
}
