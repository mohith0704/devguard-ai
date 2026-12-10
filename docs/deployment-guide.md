# Deployment guide

This guide describes a future release. Vercel and Render are candidate hosts. Hosted configuration, runtime health and provider access are release gates. [Stage 5 review](code-review.md)

## Backend and PostgreSQL

Use a single Java 17 Spring Boot instance for the MVP. Two workers and admission counters live inside the process. Select a host or container runtime with access to the persistent database and the provider HTTPS endpoints. Verify memory, cold starts and quotas on the selected plan. Build the executable JAR with the Maven Wrapper from `backend/`.

```sh
./mvnw -B package
java -jar target/devguard-backend-0.1.0-SNAPSHOT.jar
```

The runtime must expose the port selected by `PORT` and terminate public HTTPS through its ingress. Set `DEVGUARD_DB_URL` to the PostgreSQL **JDBC** URL, `DEVGUARD_DB_USER` to the database user and `DEVGUARD_DB_PASSWORD` through the host’s secret manager. Give the application database role the access needed for Flyway V1–V3 and scan reads and writes. Keep database storage persistent across application restarts, and confirm backups and restoration before release.

Require database TLS and verify the database host and CA. For a managed database, adapt this JDBC URL template to the selected provider and mount the trusted CA at the configured path.

```text
jdbc:postgresql://<database-host>:5432/<database-name>?sslmode=verify-full&sslrootcert=/path/to/database-ca.pem
```

Preserve the existing JDBC transport and SQL timeouts. Confirm the provider’s CA and DNS name before starting Flyway against the target database.

## Frontend and CORS

Set the frontend project root to `frontend` and use the Node version in [.node-version](../frontend/.node-version). Configure `NEXT_PUBLIC_API_BASE_URL` to the public HTTPS backend base including `/api/v1`. The variable is embedded at build time. Rebuild if the API URL changes. Build with `npm ci` and `npm run build` and serve `out/` as static content.

Set backend `DEVGUARD_FRONTEND_ORIGIN` to the exact frontend origin, including scheme and any port, without a path or trailing slash. Confirm scan submission and status reads from the hosted browser and confirm an unrelated origin lacks the corresponding CORS response header. CORS governs browser access. Enforce ingress limits for direct API traffic as well.

## GitHub credentials and provider egress

Start with anonymous public GitHub reads if the quota meets the demo requirements. If using a token, store `DEVGUARD_GITHUB_TOKEN` only in backend secret settings. Verify its effective access is limited to public reads. Rotate it if exposed and keep it out of frontend variables, shell history and logs.

From the target backend environment, exercise the permitted HTTPS routes with TLS verification enabled. These examples contain public inputs and use anonymous access.

```sh
curl -fsS --max-time 10 https://api.github.com/rate_limit
curl -fsS --max-time 10 https://api.github.com/repos/mohith0704/devguard-ai
curl -fsS --max-time 10 -H 'Content-Type: application/json' \
  --data '{"queries":[{"package":{"ecosystem":"npm","name":"lodash"},"version":"4.17.21"}]}' \
  https://api.osv.dev/v1/querybatch
```

Check that GitHub returns expected repository metadata and usable quota and that OSV returns a `results` array for the query. Then run a scan through the actual application to verify pinned GitHub reads, OSV handling and the configured runtime identity. The review environment reached GitHub. Its cloud proxy blocked OSV CONNECT with HTTP 403. Hosted egress remains unverified.

## Readiness, restart and release validation

1. Check that Flyway applies the schema and `GET /api/v1/ready` returns HTTP 200 with `{"status":"ready"}`. Readiness covers database connectivity. Check provider egress separately.
2. Scan a small public repository from the hosted frontend and confirm the pinned SHA, outcomes, history and JSON download. Compare the export to the results response.
3. Restart the backend while leaving PostgreSQL running. Confirm readiness returns and the completed report remains available by ID and in history. In a controlled restart drill with abandoned work, confirm expired active scans become `failed` with `DEADLINE_EXCEEDED` after the backend and database recover.
4. Record observed quotas, timestamps, and smoke results in the [release checklist](release-checklist.md). Review the [API contract](api-contract.md) for response details.
