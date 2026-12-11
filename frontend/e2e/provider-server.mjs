import { createServer } from "node:http";
import { setTimeout } from "node:timers/promises";
import { ADVISORY, FIXTURE_ORIGIN, commitSha, repositoryFiles, rootSha } from "./fixture-data.mjs";

const names = new Set(["public", "private", "missing", "osv-down", "osv-timeout", "empty", "truncated"]);
const requests = [];
const queries = [];

function json(response, status, body) {
  response.writeHead(status, { "Content-Type": "application/json" });
  response.end(JSON.stringify(body));
}

const server = createServer(async (request, response) => {
  const url = new URL(request.url, FIXTURE_ORIGIN);
  if (url.pathname === "/health") return json(response, 200, {});
  if (url.pathname === "/audit") return json(response, 200, { requests, queries });
  requests.push({ method: request.method, path: url.pathname + url.search });
  if (request.method === "POST" && url.pathname === "/v1/querybatch") {
    const body = [];
    for await (const chunk of request) body.push(chunk);
    const batch = JSON.parse(Buffer.concat(body).toString()).queries;
    queries.push(batch);
    const packages = batch.map(query => query.package.name);
    if (packages.includes("osv-down-fixture")) return json(response, 503, {});
    if (packages.includes("osv-timeout-fixture")) await setTimeout(6_000);
    return json(response, 200, { results: batch.map(query => query.package.name === "public-fixture"
      ? { vulns: [{ id: ADVISORY, modified: "2026-10-01T00:00:00Z" }] } : {}) });
  }

  const match = /^\/repos\/(example)\/([a-z-]+)(.*)$/.exec(url.pathname);
  if (request.method !== "GET" || !match || !names.has(match[2])) return json(response, 404, {});
  const [, owner, name, path] = match;
  const slug = `${owner}/${name}`;
  if (name === "missing") return json(response, 404, {});
  if (!path) return json(response, 200, {
    private: name === "private", visibility: name === "private" ? "private" : "public", default_branch: "main",
  });
  if (name === "private") return json(response, 404, {});
  if (path === "/branches/main") {
    return json(response, 200, { commit: { sha: commitSha(slug), commit: { tree: { sha: rootSha(slug) } } } });
  }
  const files = repositoryFiles(slug);
  if (path === `/git/trees/${rootSha(slug)}` && url.search === "?recursive=1") {
    const tree = files.map(({ path, type, mode, size, sha, url }) => ({ path, type, mode, size, sha, url }));
    return json(response, 200, { sha: rootSha(slug), tree, truncated: name === "truncated" });
  }
  const file = files.find(entry => path === `/git/blobs/${entry.sha}`);
  if (file) {
    response.writeHead(200, { "Content-Type": "application/octet-stream" });
    response.end(file.content);
    return;
  }
  return json(response, 404, {});
});

server.listen(Number(new URL(FIXTURE_ORIGIN).port), "127.0.0.1");
