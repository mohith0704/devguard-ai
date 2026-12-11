# DevGuard AI

DevGuard AI helps maintainers review the security and maintenance signals of a public GitHub repository. Evidence is often spread across dependency manifests, workflows, documentation and test directories. DevGuard brings those signals into one report and ties each scan to a commit so reviewers can verify what was inspected.

Built for the GeeksforGeeks × OpenAI Build with Codex One-Month Challenge.

![DevGuard AI landing page with the repository input and implemented checks](docs/images/landing.png)

## Implemented MVP

- Scan a public GitHub repository at its resolved default-branch commit.
- Find known credential signatures, unpinned third-party GitHub Actions, and OSV advisories for supported npm and Maven dependencies.
- Report README and test-file presence with scope and per-check outcomes.
- Explain a deterministic health score with deductions and a provisional label for incomplete coverage.
- Reopen recent public-verified scans and download the same sanitized JSON shown in the results API.

The browser runs a static Next.js application built with TypeScript and Tailwind CSS. Its Spring Boot API runs on Java 17, reads GitHub REST and OSV, and stores sanitized reports in PostgreSQL through a Flyway-managed schema. A bounded worker pool handles scans. The scoring and detection rules are deterministic and require no paid AI service. [Architecture](docs/architecture.md) · [Scoring policy](docs/scoring-policy.md)

## Run locally

Use Java 17, Node.js 24.22.3, npm, Git, and PostgreSQL 17 or Docker. The Maven Wrapper downloads the pinned Maven distribution. The examples use a POSIX shell and OpenSSL for a disposable database password. Use curl for API checks and Python 3 plus Chromium for Playwright.

Clone the public repository.

```sh
git clone https://github.com/mohith0704/devguard-ai.git
cd devguard-ai
```

In the terminal you will use for the backend, create a disposable PostgreSQL instance and start Spring Boot. Start with ports 5432 and 8090 free. If you already have PostgreSQL, create an empty database and use its connection settings instead.

```sh
export DEVGUARD_DB_PASSWORD="$(openssl rand -hex 24)"
docker run -d --rm --name devguard-postgres -p 127.0.0.1:5432:5432 \
  -e POSTGRES_DB=devguard -e POSTGRES_USER=devguard \
  -e POSTGRES_PASSWORD="$DEVGUARD_DB_PASSWORD" postgres:17
docker exec devguard-postgres pg_isready -U devguard -d devguard
```

Once PostgreSQL reports that it is accepting connections, start the backend in the same terminal.

```sh
cd backend
./mvnw spring-boot:run
```

Flyway applies the migrations at backend startup. Confirm readiness at `http://localhost:8090/api/v1/ready`. In a second terminal, from the repository root, start the frontend.

```sh
cd frontend
npm ci
cp .env.example .env.local
npm run dev
```

Open `http://localhost:3000` and follow the [user guide](docs/user-guide.md).

| Variable | Component | Default or requirement |
| --- | --- | --- |
| `DEVGUARD_DB_URL` | Backend | Defaults to `jdbc:postgresql://localhost:5432/devguard`. |
| `DEVGUARD_DB_USER` | Backend | Defaults to `devguard`. The user must be able to apply migrations to the chosen schema. |
| `DEVGUARD_DB_PASSWORD` | Backend | Set to the database password when password authentication is enabled. |
| `PORT` | Backend | Defaults to `8090`. |
| `DEVGUARD_FRONTEND_ORIGIN` | Backend | Defaults to `http://localhost:3000`. Set the exact origin used by the browser. |
| `DEVGUARD_GITHUB_TOKEN` | Backend | Optional. Supply only a credential whose effective access is limited to public reads. |
| `NEXT_PUBLIC_API_BASE_URL` | Frontend | Defaults to `http://localhost:8090/api/v1`. Set before the build when using a different API. This value is public. |

## API overview

All routes below use the base path `/api/v1`. Submissions use a body such as `{"repository":"mohith0704/devguard-ai"}`.

| Method and route | Purpose |
| --- | --- |
| `GET /ready` | Report PostgreSQL connectivity. |
| `POST /scans` | Accept a public repository scan and return its ID, deadline and status location. |
| `GET /scans/{id}` | Read scan status. |
| `GET /scans/{id}/results` | Read the terminal report. |
| `GET /scans?repository=owner%2Frepo&limit=10` | List recent public-verified terminal scans for a repository. |
| `GET /scans/{id}/export` | Download the terminal report as sanitized JSON. |

See the [API contract](docs/api-contract.md) for response fields and status codes and the [backend README](backend/README.md#local-api-smoke-test) for curl examples.

## Test and build

Use a disposable PostgreSQL database and keep its connection variables in the shell. Run backend verification from `backend/`.

```sh
DEVGUARD_POSTGRES_TEST=true ./mvnw clean verify
```

Run frontend verification from `frontend/`.

```sh
npm ci
npm run lint -- --max-warnings 0
npm run typecheck
npm test
npm run build
```

Next.js writes the static export to `frontend/out/`. The [Playwright instructions](frontend/README.md#end-to-end-tests) describe the browser suite, which uses the real application and controlled provider fixtures. See the [test report](docs/test-report.md) and [latest verification evidence](codex-evidence/06-document.md).

## Security and scan scope

The scanner verifies public visibility before ingestion, reads a bounded set of pinned files as data, and never runs repository code, workflows, builds, or tests. Credential findings report a rule and, where safe, a location. The contents of matched credentials are excluded from reports. The scan budget includes a 60-second deadline, up to 5,000 tree entries, 50 blob attempts, 256 KiB per file and 2 MiB of file content.

The scanner looks for known signatures in eligible text. Dependency matching supports npm package-lock v2/v3 and exact direct Maven versions, including supported properties and management entries declared in the same POM. Unsupported formats, truncated inventories and provider failures can leave gaps. Test-file presence says nothing about execution or coverage. A score summarizes completed checks within the reported scope.

## Screenshots and release status

[Mobile landing page](docs/images/landing-mobile.png) · [Results dashboard with controlled test data](docs/images/report-fixture.png). These are screenshots from local Chromium verification.

DevGuard is available on [Vercel](https://devguard-ai-frontend.vercel.app) with a [Render API](https://devguard-ai-ala7.onrender.com/api/v1/ready). The [deployment guide](docs/deployment-guide.md) explains the smoke checks, the [release checklist](docs/release-checklist.md) tracks open verification steps, and the [demo script](docs/demo-script.md) covers a small repository and a partial scan.
