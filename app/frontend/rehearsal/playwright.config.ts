import { defineConfig, devices } from '@playwright/test';

// Started by run.sh, once CKA and its stand-ins are up.
export default defineConfig({
  forbidOnly: !!process.env.CI,
  workers: 1,
  timeout: 90_000,
  expect: { timeout: 60_000 }, // A meeting crosses four stages, and a first page is compiled when it is opened.
  reporter: 'list',
  outputDir: '../test-results',
  use: { ...devices['Desktop Chrome'], baseURL: 'http://localhost:3000', viewport: { width: 1280, height: 900 } },
});
