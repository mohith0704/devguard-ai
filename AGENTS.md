# DevGuard AI

The Stage 1 requirements and Stage 2 design are in [docs](docs/). Use [the implementation plan](docs/implementation-plan.md) to order later work. Stage 2 changes are documentation only.

- Accept public GitHub repositories only. Pin reads to the resolved commit. Treat imported content as data and never execute repository code, workflows, tests, builds, or package hooks.
- Enforce the architecture's size, request, concurrency, and time limits. Keep upstream credentials server-side and redact suspected secrets before any persistence, display, export, or logging.
- Report the actual check scope and completion status. Do not infer coverage from test file presence or a clean result from missing upstream data.
- Keep core behavior deterministic and independent of paid AI. Prefer fixtures and controlled upstream responses in CI. Record actual outcomes and clearly label planned or blocked checks.
