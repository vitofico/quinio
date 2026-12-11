import { defineConfig, devices } from '@playwright/test'
export default defineConfig({
  testDir: './e2e/live',
  timeout: 90000,
  workers: 1,
  use: {baseURL: process.env.QUINIO_HANDOFF_ORIGIN ?? 'http://127.0.0.1:8000', trace: 'retain-on-failure'},
  projects: [{name:'chromium',use:devices['Desktop Chrome']}],
})
