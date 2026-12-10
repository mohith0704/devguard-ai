import { ApiError } from "./api";
import type { ScanStatus } from "./types";

export const POLL_INTERVAL = 2_000;

export function isActive(status: ScanStatus): boolean {
  return status.state === "accepted" || status.state === "running";
}

function pause(ms: number, signal: AbortSignal): Promise<void> {
  signal.throwIfAborted();
  return new Promise((resolve, reject) => {
    const abort = () => {
      clearTimeout(timer);
      reject(signal.reason);
    };
    const timer = setTimeout(() => {
      signal.removeEventListener("abort", abort);
      resolve();
    }, ms);
    signal.addEventListener("abort", abort, { once: true });
  });
}

export async function pollScan(
  initial: ScanStatus,
  getStatus: (id: string, signal: AbortSignal) => Promise<ScanStatus>,
  onStatus: (status: ScanStatus) => void,
  signal: AbortSignal,
  onCooldown: (error: ApiError | null) => void = () => {},
): Promise<ScanStatus> {
  let status = initial;
  let wait = POLL_INTERVAL;
  const deadline = Date.parse(initial.deadlineAt);
  const stop = Number.isFinite(deadline) ? Math.min(deadline + 8_000, Date.now() + 68_000) : Date.now() + 68_000;
  while (isActive(status)) {
    if (Date.now() + wait > stop) throw new ApiError(0, "POLL_TIMEOUT");
    await pause(wait, signal);
    try {
      status = await getStatus(initial.id, signal);
      signal.throwIfAborted();
      onStatus(status);
      onCooldown(null);
      wait = POLL_INTERVAL;
    } catch (error) {
      if (!(error instanceof ApiError) || error.status !== 429) throw error;
      wait = Math.max(POLL_INTERVAL, (error.retryAfter ?? 2) * 1_000);
      if (Date.now() + wait > stop) throw error;
      onCooldown(error);
    }
  }
  return status;
}
