import { defineConfig } from "@playwright/test";

export default defineConfig({
  testDir: "./e2e",
  testMatch: "**/*.spec.mts",
  workers: 1,
  retries: 0,
  timeout: 45_000,
  reporter: process.env.GITHUB_ACTIONS === "true" ? [["list"], ["github"]] : "list",
  use: {
    baseURL: "http://localhost:3000",
    browserName: "chromium",
    launchOptions: { executablePath: process.env.PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH },
    trace: "retain-on-failure",
  },
  webServer: [
    {
      name: "GitHub and OSV fixtures",
      command: "node e2e/provider-server.mjs",
      url: "http://127.0.0.1:18091/health",
      reuseExistingServer: false,
    },
    {
      name: "Spring Boot backend",
      stdout: "pipe",
      command: 'cd ../backend && ./mvnw --batch-mode --no-transfer-progress test-compile '
        + 'org.apache.maven.plugins:maven-dependency-plugin:3.8.1:build-classpath -Dmdep.outputFile=target/e2e-classpath '
        + '&& exec "${JAVA_HOME:+$JAVA_HOME/bin/}java" -cp "target/test-classes:target/classes:$(cat target/e2e-classpath)" dev.devguard.scan.E2eBackend',
      url: "http://localhost:8090/api/v1/ready",
      timeout: 180_000,
      reuseExistingServer: false,
    },
    {
      name: "Static frontend",
      command: "python3 -m http.server 3000 --bind 127.0.0.1 --directory out",
      url: "http://localhost:3000",
      reuseExistingServer: false,
    },
  ],
});
