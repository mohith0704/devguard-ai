# Deployment guide

DevGuard AI is deployed on Render and Vercel. The settings below also apply when recreating these resources. [Release checklist](release-checklist.md)

| Production setting | Value |
| --- | --- |
| Frontend | [https://devguard-ai-frontend.vercel.app](https://devguard-ai-frontend.vercel.app) |
| Backend | [https://devguard-ai-ala7.onrender.com](https://devguard-ai-ala7.onrender.com) |
| Readiness | [https://devguard-ai-ala7.onrender.com/api/v1/ready](https://devguard-ai-ala7.onrender.com/api/v1/ready) |
| Vercel `NEXT_PUBLIC_API_BASE_URL` | `https://devguard-ai-ala7.onrender.com/api/v1` |
| Render `DEVGUARD_FRONTEND_ORIGIN` | `https://devguard-ai-frontend.vercel.app` |

The frontend URL comes from the GitHub repository homepage and the backend URL from the production scan report. The Stage 8 workspace proxy blocked both hosted probes with CONNECT HTTP 403. Run the production smoke workflow from GitHub Actions to verify reachability and CORS in an independent environment.

## 1. Provision managed PostgreSQL

Choose a persistent PostgreSQL 17 instance with backups and a retention policy suitable for the release. Use a dedicated database and application role with access to create and migrate its schema and to read and write scan data. Restrict network access to the backend as the providers allow. Provide the database user and password separately from the JDBC URL.

Use the provider's documented TLS DNS name and CA chain. Require authenticated TLS with PostgreSQL JDBC `sslmode=verify-full` so the driver checks both the certificate chain and the server name. Put the provider CA PEM bundle in a Render Secret File named `postgres-ca.pem`. Use a JDBC URL in this form, substituting the provider's DNS name, port and database.

```text
jdbc:postgresql://<certificate-matching-host>:5432/<database>?sslmode=verify-full&sslrootcert=/etc/secrets/postgres-ca.pem
```

Provider internal aliases might not appear in the database certificate. If the private endpoint fails hostname verification, obtain a provider-supported name that matches the certificate and is reachable from Render. When using a public database endpoint, confirm its ingress rules and your Render plan's outbound addresses before allowing access. Keep certificate verification enabled. The non-root runtime must be able to read the mounted CA. Confirm CA rotation procedures, then validate the selected endpoint from Render. The existing pool acquisition, SQL statement and JDBC transport timeouts remain configured in Spring Boot.

## 2. Create the Render backend

Connect the GitHub repository to Render. When recreating the service, create a Blueprint from [render.yaml](../render.yaml) on `main`. Review the billed Starter plan before approval. Use one service instance because worker admission and limits are process-local. Auto-deploy is disabled so release changes can be applied deliberately. The database is provisioned separately.

| Setting | Value |
| --- | --- |
| Service type and runtime | Public Web Service, Docker |
| Branch and root directory | `main`, `backend` |
| Dockerfile and context | `./Dockerfile` and `.`, both relative to `backend` |
| Start command | Image entrypoint |
| Port | Render sets `PORT`. The application uses that value and defaults to 8090 locally. |
| Health check | `/api/v1/ready` |
| `DEVGUARD_DB_URL` | JDBC URL with `sslmode=verify-full` and the CA path |
| `DEVGUARD_DB_USER` | Dedicated PostgreSQL role |
| `DEVGUARD_DB_PASSWORD` | Role password in Render environment settings |
| `DEVGUARD_FRONTEND_ORIGIN` | Exact Vercel production origin such as `https://<frontend-host>`, with no path or trailing slash |
| `DEVGUARD_GITHUB_TOKEN` | Optional public-read token in Render environment settings only |

Supply the four Blueprint values when prompted and upload the CA Secret File before accepting readiness as verified. Use the stable Vercel production domain from the project settings for CORS. If that domain is assigned later, update `DEVGUARD_FRONTEND_ORIGIN` and redeploy the backend before testing in the browser. Check Render logs for Flyway migration and connection errors. Keep credentials out of logs, build arguments and Git.

To build the production image locally from the repository root, run the command below. The build stage uses the Maven Wrapper. The runtime stage starts Java directly as UID and GID 10001 and contains the packaged application rather than the build toolchain. Run the test suite separately as CI does.

```sh
docker build -t devguard-api:local backend
```

## 3. Create the Vercel frontend

Import the same repository in the Vercel dashboard. Set the production branch to `main` and the project root to `frontend`. [vercel.json](../frontend/vercel.json) selects the generic static build, runs `npm ci` and `npm run build`, and publishes `out`. Select Node.js 24.x in project settings. Local verification and CI use the exact patch in [.node-version](../frontend/.node-version). Review the patch reported by the hosted build because Vercel selects it for the chosen major.

In the Vercel **Production** environment, set `NEXT_PUBLIC_API_BASE_URL` to the actual Render HTTPS service URL with the `/api/v1` suffix. Deploy or rebuild the frontend after setting it. The API base is embedded in the browser bundle. Store database credentials and GitHub tokens only in Render. Preview origins are separate origins and require separate backend configuration to use the API.

Verify the deployed browser can submit a scan and read its status. For a CORS check from a terminal, set `BACKEND_ORIGIN` and `FRONTEND_ORIGIN` to the assigned HTTPS origins, then inspect the response below. The allowed origin should be reflected in `Access-Control-Allow-Origin`. Repeat with an unrelated origin and verify there is no `Access-Control-Allow-Origin` header for that origin. Apply ingress limits separately for direct API traffic.

```sh
curl -si -X OPTIONS "$BACKEND_ORIGIN/api/v1/scans" \
  -H "Origin: $FRONTEND_ORIGIN" \
  -H 'Access-Control-Request-Method: POST' \
  -H 'Access-Control-Request-Headers: Content-Type'
```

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

Check that GitHub returns expected repository metadata and usable quota and that OSV returns a `results` array for the query. Then run a scan through the actual application to verify pinned GitHub reads, OSV handling and the configured runtime identity. The review environment reached GitHub. Its cloud proxy blocked OSV CONNECT with HTTP 403. The reported production scan confirms GitHub access for that run. Confirm OSV querybatch access separately. A readiness response only checks database connectivity.

## Automated release checks

`Release checks` validates checked-in Render and Vercel settings and exercises the smoke probe against controlled HTTP fixtures on pull requests and pushes to `main`. Backend and Frontend CI continue to run the builds and application tests. The optional `production-smoke` job runs only via **Actions → Release checks → Run workflow** on `main`. Run it after a deliberate deployment. It checks database readiness, the frontend HTML, and allowed and rejected CORS preflights. It issues only GET and OPTIONS requests and uses no deployment credentials.

Run the same checks locally from the repository root with Python 3.11 or newer, PyYAML 6.0.3 for configuration validation, and curl. The live check uses the public production origins above.

```sh
python3 scripts/release_smoke.py config
python3 -B -m unittest discover -s scripts -p 'test_release_smoke.py'
python3 scripts/release_smoke.py live
```

A successful smoke run does not exercise GitHub, OSV or scan writes. Run the [demo scenarios](demo-script.md#reproducible-scenarios) for scan behavior. Large repositories may hit the 50-file-read limit, other resource caps or unresolved dependency metadata. A partial score summarizes completed checks and should be read with its evaluated weight.

## Readiness, restart and release validation

1. Check that Flyway applies the schema and `GET /api/v1/ready` returns HTTP 200 with `{"status":"ready"}`. Readiness covers database connectivity. Check provider egress separately.
2. Scan a small public repository from the hosted frontend and confirm the pinned SHA, outcomes, history and JSON download. Compare the export to the results response.
3. Restart the backend while leaving PostgreSQL running. Confirm readiness returns and the completed report remains available by ID and in history. In a controlled restart drill with abandoned work, confirm expired active scans become `failed` with `DEADLINE_EXCEEDED` after the backend and database recover.
4. Record observed quotas, timestamps, and smoke results in the [release checklist](release-checklist.md). Review the [API contract](api-contract.md) for response details.
