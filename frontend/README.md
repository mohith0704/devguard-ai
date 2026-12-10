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
