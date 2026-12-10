import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it, vi } from "vitest";
import { Report } from "../components/report";
import { report } from "./fixtures";

describe("report rendering", () => {
  it("renders backend scores, provisional coverage, severity and pinned evidence", () => {
    const markup = renderToStaticMarkup(<Report result={report} downloading={false} downloadError={null} onDownload={vi.fn()} />);
    expect(markup).toContain(report.scan.repository);
    expect(markup).toContain(report.scan.commitSha);
    expect(markup).toContain("<strong>71</strong>");
    expect(markup).toContain("High severity");
    expect(markup).toContain("config/settings.ts:14");
    expect(markup).toContain("/config/settings.ts#L14");
    expect(markup).toContain("Provisional score");
    expect(markup).toContain("50 earned points from 70 evaluated");
    expect(markup).toContain("−20");
    expect(markup).toContain("Failed · excluded");
    expect(markup).toContain("The OSV advisory service was unavailable.");
    expect(markup).toContain("Download JSON");
  });

  it("shows unavailable score and coverage-qualified empty findings", () => {
    const result = { ...report, findings: [], scoreBreakdown: null, scan: { ...report.scan, score: null } };
    const markup = renderToStaticMarkup(<Report result={result} downloading={false} downloadError={null} onDownload={vi.fn()} />);
    expect(markup).toContain("Unavailable");
    expect(markup).not.toContain("Provisional score");
    expect(markup).toContain("No findings were reported in the inspected scope.");
    expect(markup).not.toContain("<strong>0</strong>");
  });

  it("escapes evidence text, withholds unsafe links and renders download errors", () => {
    const finding = { ...report.findings[0], evidence: {
      path: "<script>alert(1)</script>", line: null, occurrence: null,
    } };
    const result = { ...report, findings: [finding] };
    const markup = renderToStaticMarkup(<Report result={result} downloading={false} downloadError="Download timed out" onDownload={vi.fn()} />);
    expect(markup).toContain("&lt;script&gt;");
    expect(markup).not.toContain("<script>");
    expect(markup).not.toContain("github.com/");
    expect(markup).toContain('role="alert">Download timed out');
  });
});
