import { afterEach, describe, expect, it, vi } from "vitest";
import { ApiError, createApi, describeError, evidenceLink, normalizeRepository } from "../lib/api";
import { report, scan } from "./fixtures";

afterEach(() => vi.restoreAllMocks());

describe("repository input and safe evidence links", () => {
  it.each(["Owner/Repo", "https://github.com/Owner/Repo/", " OWNER/repo "])("normalizes %s", input => {
    expect(normalizeRepository(input)).toBe("owner/repo");
  });

  it.each(["", "https://github.com.evil.test/x/y", "http://github.com/x/y",
    "https://github.com/x/y/issues", "x/..", "https://github.com:443/x/y", "https://a@github.com/x/y"])("rejects %s", input => {
    expect(() => normalizeRepository(input)).toThrow("INVALID_REPOSITORY");
  });

  it("links only a safe path at a validated commit", () => {
    expect(evidenceLink(scan.repository, scan.commitSha, "config/settings.ts"))
      .toBe(`https://github.com/demo/fixture/blob/${scan.commitSha}/config/settings.ts`);
    expect(evidenceLink(scan.repository, scan.commitSha, "../private")).toBeNull();
    expect(evidenceLink(scan.repository, scan.commitSha, "javascript:alert(1)")).toBeNull();
    expect(evidenceLink(scan.repository, null, "README.md")).toBeNull();
  });
});

describe("API contract", () => {
  it("submits normalized JSON once without credentials", async () => {
    const fetcher = vi.fn().mockResolvedValue(Response.json(scan, { status: 202 }));
    const api = createApi("https://api.example/api/v1/", fetcher);
    expect(await api.submit("https://github.com/Demo/Fixture")).toEqual(scan);
    expect(fetcher).toHaveBeenCalledExactlyOnceWith("https://api.example/api/v1/scans", expect.objectContaining({
      method: "POST", body: JSON.stringify({ repository: "demo/fixture" }), credentials: "omit", redirect: "error",
    }));
  });

  it("requests scoped history and retrieves the JSON attachment", async () => {
    const fetcher = vi.fn().mockResolvedValueOnce(Response.json({ items: [scan] }))
      .mockResolvedValueOnce(Response.json(report));
    const api = createApi("https://api.example/api/v1", fetcher);
    expect(await api.history(scan.repository)).toEqual({ items: [scan] });
    expect(fetcher.mock.calls[0][0]).toBe("https://api.example/api/v1/scans?repository=demo%2Ffixture&limit=10");
    expect(JSON.parse(await (await api.exportReport(scan.id)).text())).toEqual(report);
    expect(fetcher.mock.calls[1][0]).toBe(`https://api.example/api/v1/scans/${scan.id}/export`);
  });

  it("preserves cooldown code and retry time and never retries POST", async () => {
    const fetcher = vi.fn().mockResolvedValue(Response.json({ error: { code: "PROVIDER_COOLDOWN" } },
      { status: 429, headers: { "Retry-After": "45" } }));
    await expect(createApi("https://api.example/api/v1", fetcher).submit(scan.repository))
      .rejects.toMatchObject({ status: 429, code: "PROVIDER_COOLDOWN", retryAfter: 45 });
    expect(fetcher).toHaveBeenCalledTimes(1);
    expect(describeError(new ApiError(429, "PROVIDER_COOLDOWN", 45))).toMatch(/GitHub.*45 seconds/);
    expect(describeError(new ApiError(429, "SCAN_CAPACITY", 2))).toMatch(/workers.*2 seconds/);
  });

  it.each([[409, "SCAN_IN_PROGRESS", /still running/], [404, "SCAN_NOT_FOUND", /expired/],
    [503, "SERVICE_UNAVAILABLE", /unavailable/]] as const)("handles HTTP %s", async (status, code, message) => {
    const fetcher = vi.fn().mockResolvedValue(Response.json({ error: { code } }, { status }));
    await expect(createApi("https://api.example", fetcher).results(scan.id)).rejects.toMatchObject({ status, code });
    expect(describeError(new ApiError(status, code))).toMatch(message);
  });

  it("distinguishes timeout, connection failure and malformed JSON", async () => {
    const timeout = new AbortController();
    timeout.abort();
    vi.spyOn(AbortSignal, "timeout").mockReturnValueOnce(timeout.signal);
    const offline = vi.fn().mockRejectedValue(new TypeError("offline"));
    const api = createApi("https://api.example", offline);
    await expect(api.status(scan.id)).rejects.toMatchObject({ code: "REQUEST_TIMEOUT" });
    await expect(api.status(scan.id)).rejects.toMatchObject({ code: "NETWORK_ERROR" });
    offline.mockResolvedValueOnce(new Response("<html>not JSON</html>"));
    await expect(api.status(scan.id)).rejects.toMatchObject({ code: "INVALID_RESPONSE" });
    offline.mockResolvedValueOnce(new Response("<html>not an attachment</html>"));
    await expect(api.exportReport(scan.id)).rejects.toMatchObject({ code: "INVALID_RESPONSE" });
  });
});
