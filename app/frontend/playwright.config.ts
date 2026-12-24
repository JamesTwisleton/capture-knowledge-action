import { defineConfig, devices } from '@playwright/test';

// Not 3000 and 8080, so that these run beside a real CKA.
const FRONT_END = 'http://localhost:3100';
const BACK_END = 'http://localhost:8180';

export default defineConfig({
  testDir: 'tests',
  forbidOnly: !!process.env.CI,
  reporter: 'list',
  use: { baseURL: FRONT_END, trace: 'retain-on-failure' },
  // WebKit is Safari's engine, and the only one there is on an iPad or iPhone.
  projects: [
    { name: 'desktop', use: devices['Desktop Chrome'] },
    { name: 'ipad', use: devices['iPad (gen 11)'] },
    { name: 'iphone', use: devices['iPhone 15'] },
  ],
  webServer: [
    { command: 'npm run mock', url: `${BACK_END}/actuator/health` },
    {
      // The built front end, because the back end's address is fixed when it is built.
      command: 'npm run build && npm start -- -p 3100',
      url: FRONT_END,
      env: { NEXT_PUBLIC_API_URL: BACK_END },
      timeout: 180_000,
      stdout: 'pipe',
    },
  ],
});
