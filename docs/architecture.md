# DevGuard AI architecture

Stage 2 · Plan · December 10, 2026

## Components and trust boundaries

| Component | Responsibilities |
| --- | --- |
| Next.js frontend | Repository input, polling, dashboard, history, JSON download and accessible status labels. Render repository metadata and evidence as text. Use TypeScript DTOs and Tailwind. No provider tokens, scoring or DB access. |
| Java 17 Spring Boot service | Validate requests, enforce scope and budgets, run static checks, query providers, score outcomes and expose a single sanitized results model to the API and export. |
| PostgreSQL | Flyway-managed scan lifecycle, redacted findings, check outcomes and score breakdown. |
| GitHub REST and OSV | GitHub provides public metadata and immutable content. OSV receives only validated package coordinates and versions. Neither receives credentials intended for the other. |

Deploy one backend replica with a worker pool of two and no waiting queue. Reserve capacity before acceptance and release it on completion or failure. Persist the scan before returning 202. The worker claims the row conditionally, does no provider I/O inside a DB transaction, and publishes terminal results atomically. A scheduled sweep expires overdue rows, including rows stranded by restart. The API applies the same expiry rule before reporting status. Keep the replica count at one for this MVP.

Serve the frontend as a static Next.js export through Vercel. The browser calls the Render API directly using its configured HTTPS origin. Allow the deployed frontend origin in CORS and a distinct local origin in development. CORS controls browser access, so the backend enforces budgets for every caller.

## GitHub ingestion

1. Parse only owner/repository or an HTTPS github.com repository URL with exactly two path segments and optional trailing slash. Reject userinfo, ports, encoded separators, queries, fragments and additional path segments. Validate identifier length and characters. Generate all upstream URLs from validated parameters and fixed endpoints.
2. Read repository metadata and require explicit public visibility before reading content. Handle missing and private repositories with the same externally visible error. Resolve the returned default branch via the commits endpoint and store the commit and root tree SHA. Use the tree SHA from that response and blob SHAs from that tree. Never read a moving ref after resolution. Treat redirects as unavailable and do not forward authorization.
3. Read the recursive tree with streaming caps. Preserve observed safe paths if enumeration stops; GitHub's truncation indicator or a local limit marks the inventory incomplete. Only inspect regular blobs. Skip symlinks, gitlinks, binaries and Git LFS pointers. Select candidates by check priority, size, and path. Read supported manifests and workflows first, then likely configuration and credential files, then source and test files, then other files and likely binary assets. Within a group, process smaller files first and break ties by path. Name-based priority never excludes a file from inspection. Record the chosen paths or count where safe and record omissions by reason.
4. Read blobs from GitHub REST using streamed limits on the response and decoded bytes. Minimize retained data by inspecting and discarding one file at a time. No clones, archive extraction, repository execution, package resolution or external references. Never use download URLs from repository contents.

| Limit | Enforcement |
| --- | --- |
| 60 seconds from acceptance | Persist deadline with acceptance. One monotonic budget during execution, including DB finalization. Stop analysis by 55 seconds and reserve five seconds for terminal publication. Limit connect/read attempts to remaining time and at most five seconds each. |
| 5,000 tree entries and 4 MiB decoded tree response | Stop inventory on either limit or upstream truncation. Return incomplete scope. Bound parser depth and string lengths. |
| 50 blob attempts, 256 KiB/file, 2 MiB across files | Precheck tree size and enforce decoded limits while reading. Include partial reads in byte counters and bound encoded response size separately. |
| 60 GitHub requests | Count metadata, ref, tree, blobs and any retries. Honor provider quota signals. No auto-retry for this MVP. |
| 500 exact package tuples, five OSV calls | Sort and dedupe before batching, at most 100 per batch. Apply a 1 MiB decoded response ceiling per batch. |
| 500 unique findings | Retain up to the cap in deterministic rule/path order and mark affected checks partial on overflow. |

## Deterministic checks

| Check ID | Version 1 scope |
| --- | --- |
| `secrets` | Fixed signatures for known credential formats and PEM private-key markers in eligible UTF-8 text. Report the rule and sanitized location. Label a match in a recognized test or fixture path as possibly synthetic. The label leaves severity and scoring unchanged. Document inspected scope and false negatives. Do not validate credentials against external services. |
| `workflow-pinning` | Parse bounded GitHub Actions YAML as data, reading job and step `uses` fields. Flag external repository references without a full 40-character hexadecimal commit SHA. Exclude local actions and Docker references from this rule. A parse error or omitted workflow affects completion. |
| `dependency-osv` | Support npm package-lock versions 2 and 3 via their `packages` maps, including exact installed versions of transitive entries present in the lock. Support exact versions on project-level Maven dependencies in discovered POMs, including supported local properties and management entries. |
| `readme` | Recognize a root README, README.md, README.rst or README.txt, case-insensitively. |
| `test-presence` | Recognize test/tests/__tests__ directory conventions and common JS/TS and Java test filename patterns. Count observed paths as evidence without inferring execution or coverage. |

For npm derive names from lock entries and their npm installation paths, with scoped name validation. Ignore the root metadata entry. Report unsupported lock schemas, alternative lockfiles, npm manifests without supported lock data, and link, git, alias or unresolved entries as scope gaps. Use only validated exact SemVer versions. For Maven use a bounded XML parser with DTD, external entities, XInclude and external schema resolution disabled. Parse only project-level declared dependencies with validated group and artifact coordinates. Accept an exact version, a whole-value reference to a unique literal property in the same POM, or a matching unambiguous local management entry for a default JAR dependency. Report unresolved references, inherited models, BOM imports, profiles, ranges, and snapshots as gaps. No Maven effective model, npm install or registry requests.

## OSV and completion

Send the canonical package tuple only to `https://api.osv.dev/v1/querybatch` via HTTPS POST. Use ecosystem `npm` or `Maven` and Maven name `groupId:artifactId`. Join ordered batch results by position after validating the expected cardinality. Validate returned IDs and publish advisory matches with package, exact version and source path. Batch results provide IDs and modification timestamps. Version 1 avoids advisory hydration to stay inside the request budget. Unfollowed pagination, mismatched cardinality, timeout, quota, invalid payload, unsupported coordinates or budget exhaustion leave affected coverage incomplete. Retain independently confirmed matches. An empty, valid result for a resolved tuple means that tuple had zero returned matches.

Checks use `completed`, `partial`, `skipped` or `failed`. Partial means usable evidence exists with known gaps. Skipped means the check could not start. Failed means it started but produced no reliable outcome. Distinguish unsupported inputs and upstream outages by reason code. Full inventory with no applicable workflow or dependency files can complete with zero findings. Inventory gaps prevent absence claims. Scan states and scoring are defined in the [API contract](api-contract.md) and [scoring policy](scoring-policy.md).

## Redaction and admission control

- Use structured fields with allowlisted enums and length limits. Redact matched values from every emitted text field including paths and metadata. If redaction makes a path unsafe, omit its URL and use a redacted location. Never store source bytes, matched strings, upstream response bodies, or raw exception content in rows, logs or traces.
- Use the same sanitized DTO for browser results and JSON export. Build GitHub evidence links only from verified coordinates and commit plus an encoded safe path. Render text without interpreting markup.
- Anonymous repository history is shared. Keep public scan metadata and redacted results for seven days, with at most 20 terminal scans per repository. No sessions or user identities. Persist no client IPs.
- Start with two scan submissions per trusted client IP per minute and a global limit of 20 accepted starts per hour, plus the two-worker cap. Trust forwarding data only from a verified platform proxy. Where the client IP cannot be established, apply one shared client bucket. Limit reads to 120/minute per client bucket. Bound in-memory bucket count and TTL. Local rate counters reset on process restart; provider budgets and the DB deadline still apply. Reassess limits against live quotas before public traffic.
- Send GitHub credentials only to its API, via an optional server-side credential scoped for public reads. Validate scope and quota before the demo. Pause new scans during upstream rate-limit cooldown and communicate typed errors with safe retry timing.
