# DevGuard AI frontend

Use Node.js 24 LTS for local development. Start the Spring Boot API and PostgreSQL using the [backend instructions](../backend/README.md). Configure the backend CORS allowlist with the exact frontend origin through `DEVGUARD_FRONTEND_ORIGIN`. The local default is `http://localhost:3000`.

Run these commands from `frontend/`.

```sh
npm ci
cp .env.example .env.local
npm run dev
```

`NEXT_PUBLIC_API_BASE_URL` is the public backend API base and includes `/api/v1`. It is embedded in the static assets at build time. Use HTTPS for a non-local origin and rebuild the frontend when that URL changes. Keep GitHub credentials with the backend.

```sh
npm run lint
npm run typecheck
npm run test
npm run build
```

The build emits the static site in `out/`. Serve that directory with an HTTP server for local verification. The same artifact format is compatible with Vercel static hosting using `frontend` as the project root. Test fixtures are under `tests/` and are absent from the application bundle.

## End-to-end tests

Use Node from `.node-version`, Java 17, Python 3 and a disposable PostgreSQL database. Configure `DEVGUARD_DB_URL`, `DEVGUARD_DB_USER` and `DEVGUARD_DB_PASSWORD` for that database. Playwright starts the static build, a real Spring Boot process and local GitHub/OSV fixture servers. Keep local ports 3000, 8090 and 18091 available.

```sh
npm ci
npx playwright install chromium
NEXT_PUBLIC_API_BASE_URL=http://localhost:8090/api/v1 npm run build
npm run test:e2e
```

Set `PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH` to use an installed Chromium. The test launcher substitutes only upstream addresses and advances the admission clock between tests. The scan clock, provider clients, HTTP API, reports and PostgreSQL persistence follow the application code paths.
