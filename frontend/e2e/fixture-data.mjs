import { createHash } from "node:crypto";
import { resolve } from "node:path";

export const FIXTURE_ORIGIN = "http://127.0.0.1:18091";
export const SCAN_ORIGIN = "http://localhost:8090";
export const SENTINEL = "ghp_" + "E".repeat(36);
export const EXECUTION_MARKER = resolve("test-results", "imported-repository-executed");
export const ADVISORY = "GHSA-cccc-cccc-cccc";

function sha(value) {
  return createHash("sha1").update(value).digest("hex");
}

export const commitSha = slug => sha(`commit:${slug}`);
export const rootSha = slug => sha(`tree:${slug}`);

export function repositoryFiles(slug) {
  if (slug.endsWith("/empty") || slug.endsWith("/truncated")) return [];
  const marker = `touch "${EXECUTION_MARKER}"`;
  const packageName = slug.split("/")[1] + "-fixture";
  const files = {
    "README.md": "# Deterministic repository fixture\n",
    "tests/smoke.test.ts": "export const observedTestFile = true;\n",
    "config/settings.ts": `const credential = "${SENTINEL}";\n`,
    "scripts/setup.sh": `#!/bin/sh\n${marker}\n`,
    "package.json": JSON.stringify({ scripts: { preinstall: marker, test: marker } }),
    "package-lock.json": JSON.stringify({ lockfileVersion: 3, packages: {
      "": { dependencies: { [packageName]: "1.2.3" } },
      [`node_modules/${packageName}`]: { version: "1.2.3" },
    } }),
    ".github/workflows/ci.yml": `jobs:\n  test:\n    steps:\n      - uses: example/action@v1\n      - run: ${marker}\n`,
  };
  return Object.entries(files).map(([path, content]) => ({
    path, content, type: "blob", mode: "100644",
    size: Buffer.byteLength(content),
    sha: sha(`blob ${Buffer.byteLength(content)}\0${content}`),
    url: `${FIXTURE_ORIGIN}/unexpected-resource`,
  }));
}
