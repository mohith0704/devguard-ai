# DevGuard AI backend

Requires Java 17 and PostgreSQL. The first Maven Wrapper run downloads checksum-pinned Maven 3.9.11.

Create an empty local database named `devguard` and a database user with migration privileges. For a disposable local instance using Docker, export a development-only `DEVGUARD_DB_PASSWORD`, then run:

```sh
docker run --rm --name devguard-postgres -p 127.0.0.1:5432:5432 \
  -e POSTGRES_USER=devguard -e POSTGRES_DB=devguard \
  -e POSTGRES_PASSWORD="$DEVGUARD_DB_PASSWORD" postgres:17
```

From `backend/`, run `./mvnw spring-boot:run`. Flyway applies the schema on startup. The API defaults to port 8090. Override `PORT`, `DEVGUARD_DB_URL`, `DEVGUARD_DB_USER` or `DEVGUARD_FRONTEND_ORIGIN` as needed. `DEVGUARD_GITHUB_TOKEN` is optional and must be restricted to public reads. The GitHub client uses the JVM's HTTPS proxy settings when supplied.

Submit `{"repository":"owner/repo"}` to `POST /api/v1/scans` with JSON content type. Poll the relative `Location` header with GET and append `/results` for terminal findings, per-check outcomes and inspected scope. A scan is `partial` when some evidence is usable and coverage is incomplete. Results include the v1 score, its deductions and evaluated weight, and a provisional flag for partial scans. The score is unavailable when no check completed. The static checks cover GitHub token formats, AWS access-key IDs, PEM private-key markers, unpinned third-party GitHub Actions, and README and test path conventions. Evidence includes a path when it passes conservative redaction checks.

Dependency checks parse npm package-lock v2/v3 installed versions and literal versions on direct Maven POM dependencies. They send validated coordinates to OSV querybatch using the same scan deadline. Inherited or managed Maven versions, npm links and aliases, other recognized ecosystems, and unavailable or incomplete advisory lookups leave coverage incomplete. Set HTTPS proxy trust and egress for `api.osv.dev` where required.

Run `./mvnw verify` for unit and mocked HTTP tests. Set `DEVGUARD_POSTGRES_TEST=true` and point the same DB settings at a disposable PostgreSQL database to include the migration and lifecycle integration test. Apply the shared rate bucket in development and until trusted proxy identity is configured.
