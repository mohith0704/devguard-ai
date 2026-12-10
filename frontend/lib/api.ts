import type { ScanResults, ScanStatus } from "./types";

const REPOSITORY = /^(?:https:\/\/github\.com\/)?([a-z0-9](?:[a-z0-9-]{0,37}[a-z0-9])?)\/([a-z0-9_.-]{1,100})\/?$/i;
const DEFAULT_BASE = "http://localhost:8090/api/v1";

export class ApiError extends Error {
  constructor(
    readonly status: number,
    readonly code: string,
    readonly retryAfter: number | null = null,
  ) {
    super(code);
    this.name = "ApiError";
  }
}

export function normalizeRepository(input: string): string {
  const match = REPOSITORY.exec(input.trim());
  if (!match || match[2] === "." || match[2] === "..") {
    throw new ApiError(400, "INVALID_REPOSITORY");
  }
  return `${match[1]}/${match[2]}`.toLowerCase();
}

function retrySeconds(header: string | null): number | null {
  if (!header) return null;
  if (/^\d+$/.test(header)) {
    const seconds = Number(header);
    return Number.isSafeInteger(seconds) ? seconds : null;
  }
  const date = Date.parse(header);
  return Number.isFinite(date) ? Math.max(0, Math.ceil((date - Date.now()) / 1000)) : null;
}

export function createApi(base = process.env.NEXT_PUBLIC_API_BASE_URL || DEFAULT_BASE, transport = fetch) {
  async function request<T>(path: string, init: RequestInit, parse: (response: Response) => Promise<T>): Promise<T> {
    const timeout = AbortSignal.timeout(10_000);
    const signal = init.signal ? AbortSignal.any([init.signal, timeout]) : timeout;
    try {
      const response = await transport(`${base.replace(/\/+$/, "")}${path}`, {
        ...init,
        signal,
        cache: "no-store",
        credentials: "omit",
        redirect: "error",
      });
      if (!response.ok) {
        const payload = await response.json().catch(() => null);
        const code = typeof payload?.error?.code === "string" ? payload.error.code : "HTTP_ERROR";
        throw new ApiError(response.status, code, retrySeconds(response.headers.get("Retry-After")));
      }
      try {
        return await parse(response);
      } catch (error) {
        if (signal.aborted || error instanceof ApiError) throw error;
        throw new ApiError(response.status, "INVALID_RESPONSE");
      }
    } catch (error) {
      if (init.signal?.aborted) throw init.signal.reason;
      if (timeout.aborted) throw new ApiError(0, "REQUEST_TIMEOUT");
      if (error instanceof ApiError) throw error;
      throw new ApiError(0, "NETWORK_ERROR");
    }
  }

  const json = <T,>(path: string, init: RequestInit) => request<T>(path, init, response => response.json());
  const scanPath = (id: string) => `/scans/${encodeURIComponent(id)}`;

  return {
    submit: (repository: string, signal?: AbortSignal) => json<ScanStatus>("/scans", {
      method: "POST", headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ repository: normalizeRepository(repository) }), signal,
    }),
    status: (id: string, signal?: AbortSignal) => json<ScanStatus>(scanPath(id), { signal }),
    results: (id: string, signal?: AbortSignal) => json<ScanResults>(scanPath(id) + "/results", { signal }),
    history: (repository: string, signal?: AbortSignal) => {
      const query = new URLSearchParams({ repository: normalizeRepository(repository), limit: "10" });
      return json<{ items: ScanStatus[] }>(`/scans?${query}`, { signal });
    },
    exportReport: (id: string, signal?: AbortSignal) => request(scanPath(id) + "/export", { signal }, response => {
      if (!/^application\/json(?:;|$)/i.test(response.headers.get("Content-Type") ?? "")) {
        throw new ApiError(response.status, "INVALID_RESPONSE");
      }
      return response.blob();
    }),
  };
}

export function describeError(error: unknown): string {
  if (!(error instanceof ApiError)) return "Something interrupted the request. Try again.";
  if (error.code === "INVALID_REPOSITORY") return "Enter a public GitHub URL or an owner/repository name.";
  if (error.status === 429) {
    const reason = error.code === "PROVIDER_COOLDOWN" ? "GitHub is temporarily limiting requests."
      : error.code === "SCAN_CAPACITY" ? "The scan workers are busy." : "The request limit was reached.";
    return `${reason} ${error.retryAfter && error.retryAfter > 0 ? `Try again in ${error.retryAfter} seconds.` : "Try again shortly."}`;
  }
  if (error.status === 409) return "This scan is still running. Check its status again shortly.";
  if (error.status === 404) return "This scan could not be found. It may have expired.";
  if (error.status === 503) return "The scan service is temporarily unavailable.";
  switch (error.code) {
    case "POLL_TIMEOUT": return "The scan did not report a final status in time. Check its status again.";
    case "REQUEST_TIMEOUT": return "The request timed out. Check your connection and try again.";
    case "NETWORK_ERROR": return "Could not connect to the scan service. Check your connection and try again.";
    case "INVALID_RESPONSE": return "The scan service sent an unexpected response. Try again.";
    default: return "The scan service could not complete this request.";
  }
}

export function evidenceLink(repository: string, sha: string | null, path: string): string | null {
  if (!sha || !/^[a-f0-9]{40}$/i.test(sha)) return null;
  const segments = path.split("/");
  if (segments.some(part => part === "." || part === ".." || !/^[A-Za-z0-9_.-]+$/.test(part))) return null;
  try {
    return `https://github.com/${normalizeRepository(repository)}/blob/${sha}/${segments.map(encodeURIComponent).join("/")}`;
  } catch {
    return null;
  }
}
