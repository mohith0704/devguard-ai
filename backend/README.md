# DevGuard AI backend

Requires Java 17 and PostgreSQL. The first Maven Wrapper run downloads checksum-pinned Maven 3.9.11.

Create an empty local database named `devguard` and a database user with migration privileges. For a disposable local instance using Docker, export a development-only `DEVGUARD_DB_PASSWORD`, then run:

```sh
docker run --rm --name devguard-postgres -p 127.0.0.1:5432:5432 \
  -e POSTGRES_USER=devguard -e POSTGRES_DB=devguard \
  -e POSTGRES_PASSWORD="$DEVGUARD_DB_PASSWORD" postgres:17
```

From `backend/`, run `./mvnw spring-boot:run`. Flyway applies the schema on startup. The API defaults to port 8090. Override `PORT`, `DEVGUARD_DB_URL`, `DEVGUARD_DB_USER` or `DEVGUARD_FRONTEND_ORIGIN` as needed. `DEVGUARD_GITHUB_TOKEN` is optional and must be restricted to public reads. The GitHub client uses the JVM's HTTPS proxy settings when supplied.

Submit `{"repository":"owner/repo"}` to `POST /api/v1/scans` with JSON content type. Poll the relative `Location` header with GET. A successful public commit lookup returns `partial` with `CHECKS_NOT_IMPLEMENTED` and a null score.

Run `./mvnw verify` for unit and mocked HTTP tests. Set `DEVGUARD_POSTGRES_TEST=true` and point the same DB settings at a disposable PostgreSQL database to include the migration and lifecycle integration test. Apply the shared rate bucket in development and until trusted proxy identity is configured.
