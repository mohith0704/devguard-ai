#!/usr/bin/env python3
"""Check deployment configuration or probe deployed endpoints without submitting scans."""

import argparse
import json
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory
from urllib.parse import urlsplit


ROOT = Path(__file__).resolve().parents[1]
BACKEND = "https://devguard-ai-ala7.onrender.com"
FRONTEND = "https://devguard-ai-frontend.vercel.app"
READY = "/api/v1/ready"
DISALLOWED_ORIGIN = "https://unrelated.example.invalid"


def require(condition, message):
    if not condition:
        raise ValueError(message)


def verify_config(root=ROOT):
    import yaml

    try:
        blueprint = yaml.safe_load((root / "render.yaml").read_text())
    except yaml.YAMLError:
        raise ValueError("Render configuration must be valid YAML") from None
    expected = {
        "type": "web", "runtime": "docker", "branch": "main", "rootDir": "backend",
        "dockerfilePath": "./Dockerfile", "dockerContext": ".", "autoDeployTrigger": "off",
        "healthCheckPath": READY,
    }
    services = blueprint["services"]
    require(len(services) == 1, "Expected one Render web service")
    service = services[0]
    require(all(service.get(key) == value for key, value in expected.items()),
            "Render service paths, readiness, or deploy settings differ from the release configuration")
    require(not service.keys() - expected.keys() - {"name", "plan", "envVars"},
            "Unexpected Render service settings")
    required = {"DEVGUARD_DB_URL", "DEVGUARD_DB_USER", "DEVGUARD_DB_PASSWORD", "DEVGUARD_FRONTEND_ORIGIN"}
    entries = service["envVars"]
    require(len(entries) == len(required) and all(
        set(entry) == {"key", "sync"} and entry["sync"] is False for entry in entries
    ) and {entry["key"] for entry in entries} == required, "Render variables must be supplied in the dashboard")
    require((root / "backend" / service["dockerfilePath"]).is_file(), "Render Dockerfile is missing")

    vercel = json.loads((root / "frontend/vercel.json").read_text())
    require({key: value for key, value in vercel.items() if key != "$schema"} == {
        "framework": None, "installCommand": "npm ci", "buildCommand": "npm run build",
        "outputDirectory": "out",
    }, "Vercel must use the static build without inline environment variables")
    print("Render and Vercel configuration passed")


def origin(value):
    url = urlsplit(value)
    require(url.netloc and (url.scheme == "https" or url.scheme == "http" and url.hostname == "127.0.0.1")
            and not (url.username or url.password or url.path or url.query or url.fragment),
            "Expected an HTTPS origin or localhost fixture origin")
    return value


def request(name, url, preflight_origin=None):
    with TemporaryDirectory() as directory:
        headers = Path(directory) / "headers"
        body = Path(directory) / "body"
        command = ["curl", "-q", "--silent", "--connect-timeout", "8", "--max-time", "35",
                   "--max-filesize", "262144", "--proto", "=http,https",
                   "--dump-header", str(headers), "--output", str(body), "--write-out", "%{http_code}"]
        if preflight_origin is not None:
            command += ["--request", "OPTIONS", "--header", f"Origin: {preflight_origin}",
                        "--header", "Access-Control-Request-Method: POST",
                        "--header", "Access-Control-Request-Headers: Content-Type"]
        result = subprocess.run(command + ["--", url], capture_output=True, text=True, timeout=40)
        require(result.returncode == 0, f"{name} request failed (curl exit {result.returncode})")
        # The last header block is the origin response, following any proxy CONNECT response.
        lines = headers.read_text(encoding="iso-8859-1").strip().split("\n\n")[-1].splitlines()
        fields = {}
        for line in lines[1:]:
            key, _, value = line.partition(":")
            fields.setdefault(key.lower(), []).append(value.strip())
        return int(result.stdout), fields, body.read_bytes() if body.exists() else b""


def verify_live(backend=BACKEND, frontend=FRONTEND):
    backend, frontend = origin(backend), origin(frontend)
    status, _, body = request("API readiness", backend + READY)
    require(status == 200, f"API readiness returned HTTP {status}")
    try:
        ready = json.loads(body) == {"status": "ready"}
    except (UnicodeError, ValueError):
        ready = False
    require(ready, "API readiness did not return the expected JSON")
    print("API readiness passed")

    status, headers, body = request("Frontend", frontend + "/")
    require(status == 200 and any(value.startswith("text/html")
            for value in headers.get("content-type", [])) and b"DevGuard AI" in body,
            "Frontend did not return the DevGuard AI HTML")
    print("Frontend availability passed")

    url = backend + "/api/v1/scans"
    status, headers, _ = request("Allowed preflight", url, frontend)
    methods = ",".join(headers.get("access-control-allow-methods", [])).split(",")
    allowed_headers = ",".join(headers.get("access-control-allow-headers", [])).lower().split(",")
    require(200 <= status < 300 and headers.get("access-control-allow-origin") == [frontend]
            and "POST" in {method.strip() for method in methods}
            and "content-type" in {header.strip() for header in allowed_headers},
            "API preflight did not allow the exact frontend origin, method and content type")
    status, headers, _ = request("Unrelated preflight", url, DISALLOWED_ORIGIN)
    require(status == 403 and "access-control-allow-origin" not in headers,
            "API preflight did not reject the unrelated origin")
    print("CORS preflight checks passed")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("check", choices=("config", "live"))
    args = parser.parse_args()
    try:
        if args.check == "config":
            verify_config()
        else:
            verify_live()
    except (ValueError, KeyError, TypeError, OSError, subprocess.TimeoutExpired) as error:
        # Keep upstream bodies and configuration contents out of workflow logs.
        message = error.args[0] if type(error) is ValueError else "Invalid configuration or smoke-test execution error"
        print(message, file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
