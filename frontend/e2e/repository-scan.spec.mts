import { expect, test, type APIRequestContext, type Page } from "@playwright/test";
import { mkdir, readFile } from "node:fs/promises";
import { dirname } from "node:path";
import type { ScanResults, ScanStatus } from "../lib/types";
import { ADVISORY, EXECUTION_MARKER, FIXTURE_ORIGIN, SCAN_ORIGIN, SENTINEL, commitSha,
  repositoryFiles, rootSha } from "./fixture-data.mjs";

const api = SCAN_ORIGIN + "/api/v1";
const mainRepo = "example/public";
const report = (page: Page) => page.getByRole("article", { name: "Repository report" });
type ProviderAudit = {
  requests: { method: string; path: string }[];
  queries: { package: { ecosystem: string; name: string }; version: string }[][];
};

async function audit(request: APIRequestContext): Promise<ProviderAudit> {
  const response = await request.get(FIXTURE_ORIGIN + "/audit");
  expect(response.ok()).toBe(true);
  return response.json();
}

async function scan(page: Page, slug: string, keyboard = false): Promise<{ body: string; result: ScanResults }> {
  const input = page.getByRole("textbox", { name: "GitHub repository" });
  await input.fill(`https://github.com/${slug}`);
  const submitted = page.waitForResponse(response =>
    response.url() === api + "/scans" && response.request().method() === "POST");
  if (keyboard) await input.press("Enter");
  else await page.getByRole("button", { name: "Analyze Repository" }).click();

  const response = await submitted;
  expect(response.status()).toBe(202);
  const accepted: ScanStatus = await response.json();
  const resultsUrl = api + `/scans/${accepted.id}/results`;
  const loaded = await page.waitForResponse(result => result.url() === resultsUrl && result.status() === 200);
  const body = await loaded.text();
  const result: ScanResults = JSON.parse(body);
  await expect(report(page).getByRole("heading", { name: slug, exact: true })).toBeVisible();
  expect(result.scan.id).toBe(accepted.id);
  expect(Date.parse(result.scan.deadlineAt) - Date.parse(result.scan.acceptedAt)).toBe(60_000);
  expect(Date.parse(result.scan.finishedAt!)).toBeLessThanOrEqual(Date.parse(result.scan.deadlineAt));
  return { body, result };
}

function check(result: ScanResults, id: string) {
  return result.checks.find(item => item.id === id);
}

test.beforeEach(async ({ request, page }) => {
  expect((await request.post(SCAN_ORIGIN + "/__e2e/advance-admission")).status()).toBe(204);
  await mkdir(dirname(EXECUTION_MARKER), { recursive: true });
  await page.goto("/", { waitUntil: "networkidle" });
});

test("keyboard scan completes with pinned evidence, safe export and reproducible history", async ({ page, request }) => {
  const before = await audit(request);
  await page.keyboard.press("Tab");
  const skip = page.getByRole("link", { name: "Skip to analysis" });
  await expect(skip).toBeFocused();
  await page.keyboard.press("Enter");
  await page.keyboard.press("Tab");
  await expect(page.getByRole("textbox", { name: "GitHub repository" })).toBeFocused();

  const first = await scan(page, mainRepo, true);
  expect(first.result.scan).toMatchObject({ state: "completed", commitSha: commitSha(mainRepo), score: 67 });
  expect(first.result.scoreBreakdown).toMatchObject({ provisional: false, evaluatedWeight: 100 });
  expect(check(first.result, "readme")?.paths).toContain("README.md");
  expect(check(first.result, "test-presence")?.paths).toContain("tests/smoke.test.ts");
  expect(first.result.findings).toEqual(expect.arrayContaining([
    expect.objectContaining({ ruleId: "GITHUB_TOKEN", evidence: expect.objectContaining({ path: "config/settings.ts", line: 1 }) }),
    expect.objectContaining({ ruleId: "ACTION_NOT_PINNED", evidence: expect.objectContaining({ path: ".github/workflows/ci.yml" }) }),
    expect.objectContaining({ ruleId: "DEPENDENCY_ADVISORY", evidence: expect.objectContaining({
      ecosystem: "npm", packageName: "public-fixture", version: "1.2.3", advisoryId: ADVISORY, path: "package-lock.json",
    }) }),
  ]));
  await expect(report(page).getByRole("link", { name: "config/settings.ts:1" })).toHaveAttribute(
    "href", `https://github.com/${mainRepo}/blob/${commitSha(mainRepo)}/config/settings.ts#L1`,
  );
  await expect(report(page)).not.toContainText(SENTINEL);
  await expect(report(page)).not.toContainText(/test coverage/i);
  expect(first.body).not.toContain(SENTINEL);

  const pendingDownload = page.waitForEvent("download");
  await page.getByRole("button", { name: "Download JSON" }).click();
  const download = await pendingDownload;
  expect(download.suggestedFilename()).toBe(`devguard-${first.result.scan.id}.json`);
  const body = await readFile(await download.path(), "utf8");
  expect(body).toBe(first.body);
  expect(body).not.toContain(SENTINEL);
  expect(body).not.toContain(EXECUTION_MARKER);
  await expect(readFile(EXECUTION_MARKER)).rejects.toMatchObject({ code: "ENOENT" });

  const after = await audit(request);
  expect(after.requests.slice(before.requests.length).map(entry => entry.path).sort()).toEqual([
    `/repos/${mainRepo}`, `/repos/${mainRepo}/commits/heads%2Fmain`,
    `/repos/${mainRepo}/git/trees/${rootSha(mainRepo)}?recursive=1`, "/v1/querybatch",
    ...repositoryFiles(mainRepo).map(file => `/repos/${mainRepo}/git/blobs/${file.sha}`),
  ].sort());
  expect(after.queries.slice(before.queries.length)).toEqual([
    [{ package: { ecosystem: "npm", name: "public-fixture" }, version: "1.2.3" }],
  ]);

  const second = await scan(page, mainRepo);
  expect(second.result.scan.id).not.toBe(first.result.scan.id);
  expect(second.result.policyVersion).toBe(first.result.policyVersion);
  expect(second.result.scoreBreakdown).toEqual(first.result.scoreBreakdown);
  const recent = page.getByRole("complementary", { name: "Recent scans" });
  const entries = recent.getByRole("button");
  const history = await (await request.get(api + "/scans", { params: { repository: mainRepo, limit: 2 } })).json();
  expect(history.items).toMatchObject([second.result.scan, first.result.scan]);
  const previousResult = page.waitForResponse(
    response => response.url() === api + `/scans/${first.result.scan.id}/results` && response.ok(),
  );
  await entries.nth(1).click();
  expect((await (await previousResult).json()).scan.id).toBe(first.result.scan.id);
  await expect(entries.nth(1)).toHaveAttribute("aria-current", "true");
});

test("invalid input and unavailable repositories cannot begin content analysis", async ({ page, request }) => {
  const before = await audit(request);
  const input = page.getByRole("textbox", { name: "GitHub repository" });
  await input.fill("https://example.test/owner/repo");
  await input.press("Enter");
  await expect(page.locator("main").getByRole("alert")).toContainText("Enter a public GitHub URL");
  expect((await request.post(api + "/scans", { data: { repository: "https://example.test/owner/repo" } })).status()).toBe(400);
  expect((await audit(request)).requests).toEqual(before.requests);

  for (const slug of ["example/private", "example/missing"]) {
    const rejected = await scan(page, slug);
    expect(rejected.result.scan).toMatchObject({ state: "rejected", reasonCode: "REPOSITORY_UNAVAILABLE",
      commitSha: null, score: null });
    expect(rejected.result.findings).toEqual([]);
    const reason = "The repository is private, missing, or unavailable.";
    await expect(report(page).getByRole("status")).toContainText(reason);
    const outcomes = report(page).getByRole("region", { name: "Check outcomes" });
    await expect(outcomes.getByText("Skipped", { exact: true })).toHaveCount(5);
    await expect(outcomes).not.toContainText(reason);
  }
  const after = await audit(request);
  expect(after.requests.slice(before.requests.length)).toEqual([
    { method: "GET", path: "/repos/example/private" }, { method: "GET", path: "/repos/example/missing" },
  ]);
});

for (const [slug, reason] of [
  ["example/osv-down", "OSV_UNAVAILABLE"], ["example/osv-timeout", "OSV_TIMEOUT"],
]) {
  test(`mobile ${reason} preserves partial coverage and a provisional score`, async ({ page }) => {
    await page.setViewportSize({ width: 390, height: 844 });
    const { result } = await scan(page, slug);
    expect(result.scan.state).toBe("partial");
    expect(result.scoreBreakdown).toMatchObject({ provisional: true, evaluatedWeight: 70 });
    expect(check(result, "dependency-osv")).toMatchObject({ outcome: "failed", reasonCodes: [reason] });
    expect(result.findings.some(item => item.checkId === "secrets")).toBe(true);
    await expect(report(page).getByText("Provisional score", { exact: true })).toBeVisible();
    await expect(report(page).getByText("Failed · excluded", { exact: true })).toBeVisible();
    await expect(page.getByRole("button", { name: "Download JSON" })).toBeVisible();
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(390);
  });
}

test("absence requires a complete inventory and no completed check means no score", async ({ page }) => {
  const empty = await scan(page, "example/empty");
  expect(empty.result.scan).toMatchObject({ state: "completed", score: 80 });
  expect(empty.result.findings.map(finding => finding.ruleId)).toEqual(["README_ABSENT", "TEST_FILES_ABSENT"]);
  const truncated = await scan(page, "example/truncated");
  expect(truncated.result.scope.treeComplete).toBe(false);
  expect(truncated.result.scan.score).toBeNull();
  expect(truncated.result.scoreBreakdown).toBeNull();
  expect(truncated.result.findings).toEqual([]);
  expect(check(truncated.result, "readme")?.reasonCodes).toContain("GITHUB_TREE_TRUNCATED");
  expect(check(truncated.result, "test-presence")?.reasonCodes).toContain("GITHUB_TREE_TRUNCATED");
  await expect(report(page).getByText("A deduction breakdown was unavailable for this scan.")).toBeVisible();
});
