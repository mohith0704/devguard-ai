import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { ApiError } from "../lib/api";
import { pollScan } from "../lib/polling";
import type { ScanStatus } from "../lib/types";
import { scan } from "./fixtures";

const active: ScanStatus = { ...scan, state: "accepted", score: null, finishedAt: null };

beforeEach(() => {
  vi.useFakeTimers();
  vi.setSystemTime(new Date(active.acceptedAt));
});
afterEach(() => vi.useRealTimers());

describe("scan polling", () => {
  it("polls every two seconds and stops on a terminal result", async () => {
    const getStatus = vi.fn().mockResolvedValueOnce({ ...active, state: "running" }).mockResolvedValueOnce(scan);
    const onStatus = vi.fn();
    const result = pollScan(active, getStatus, onStatus, new AbortController().signal);
    await vi.advanceTimersByTimeAsync(1999);
    expect(getStatus).not.toHaveBeenCalled();
    await vi.advanceTimersByTimeAsync(1);
    expect(getStatus).toHaveBeenCalledTimes(1);
    await vi.advanceTimersByTimeAsync(2000);
    expect(await result).toEqual(scan);
    expect(onStatus).toHaveBeenLastCalledWith(scan);
    await vi.advanceTimersByTimeAsync(4000);
    expect(getStatus).toHaveBeenCalledTimes(2);
  });

  it.each(["completed", "partial", "failed", "rejected"] as const)("does not poll terminal %s scans", async state => {
    const getStatus = vi.fn();
    expect(await pollScan({ ...scan, state }, getStatus, vi.fn(), new AbortController().signal))
      .toMatchObject({ state });
    expect(getStatus).not.toHaveBeenCalled();
  });

  it("honors Retry-After without sending extra polls", async () => {
    const rateLimit = new ApiError(429, "PROVIDER_COOLDOWN", 6);
    const getStatus = vi.fn().mockRejectedValueOnce(rateLimit).mockResolvedValueOnce(scan);
    const onCooldown = vi.fn();
    const result = pollScan(active, getStatus, vi.fn(), new AbortController().signal, onCooldown);
    await vi.advanceTimersByTimeAsync(2_000);
    expect(onCooldown).toHaveBeenCalledWith(rateLimit);
    await vi.advanceTimersByTimeAsync(5_999);
    expect(getStatus).toHaveBeenCalledTimes(1);
    await vi.advanceTimersByTimeAsync(1);
    expect(await result).toEqual(scan);
    expect(onCooldown).toHaveBeenLastCalledWith(null);
  });

  it("stops at the deadline and does not restart the scan", async () => {
    const getStatus = vi.fn().mockResolvedValue(active);
    const result = pollScan(active, getStatus, vi.fn(), new AbortController().signal);
    const expectation = expect(result).rejects.toMatchObject({ code: "POLL_TIMEOUT" });
    await vi.advanceTimersByTimeAsync(70_000);
    await expectation;
    expect(getStatus).toHaveBeenCalledTimes(34);
  });

  it("cancels a pending poll when the observer aborts", async () => {
    const controller = new AbortController();
    const getStatus = vi.fn();
    const result = pollScan(active, getStatus, vi.fn(), controller.signal);
    const expectation = expect(result).rejects.toMatchObject({ name: "AbortError" });
    controller.abort();
    await expectation;
    expect(getStatus).not.toHaveBeenCalled();
  });
});
