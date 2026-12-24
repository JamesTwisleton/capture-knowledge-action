import { defineConfig, devices } from '@playwright/test';

// Started by ScreensTest in app/backend, which is the back end on port 8280.
const FRONT_END = 'http://localhost:3200';

export default defineConfig({
  forbidOnly: !!process.env.CI,
  workers: 1, // The made-up identity provider remembers one sign-in at a time.
  globalTimeout: 5 * 60_000, // ScreensTest waits for as long as this runs.
  reporter: 'list',
  outputDir: '../test-results',
  use: { baseURL: FRONT_END },
  // This browser accepts the comment on `ticket`, and has the failed one on `failed` tried again.
  projects: [
    { name: 'desktop', use: devices['Desktop Chrome'], metadata: { ticket: '149', failed: '152' } },
    { name: 'iphone', use: devices['iPhone 15'], metadata: { ticket: '150', failed: '153' } },
  ],
  webServer: {
    command: 'npm run build && npm start -- -p 3200',
    cwd: '..',
    url: FRONT_END,
    env: { NEXT_PUBLIC_API_URL: 'http://localhost:8280' },
    timeout: 180_000,
  },
});
