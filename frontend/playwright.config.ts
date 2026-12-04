import { defineConfig, devices } from '@playwright/test'

// Smoke test against a running tracker (docker compose, seeded with --seed-demo). Not part of `npm test`.
//   BASE_URL                 tracker URL (default http://localhost:8080)
//   TRACKER_ADMIN_PASSWORD   the admin password
//   PROJECT_NAME             the seeded project to open (default "demo")
//   SCREENSHOT_DIR           optional: save a screenshot of each screen there
export default defineConfig({
  testDir: 'e2e',
  timeout: 180_000, // one long walk through every screen; slow CI or laptops need the room
  expect: { timeout: 20_000 },
  retries: process.env.CI ? 1 : 0,
  reporter: [['list']],
  use: {
    baseURL: process.env.BASE_URL ?? 'http://localhost:8080',
    viewport: { width: 1440, height: 1000 },
    trace: 'retain-on-failure',
  },
  projects: [{ name: 'chromium', use: { ...devices['Desktop Chrome'], viewport: { width: 1440, height: 1000 } } }],
})
