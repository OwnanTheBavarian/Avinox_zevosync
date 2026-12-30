import { defineConfig } from "@playwright/test";

export default defineConfig({
  testDir: ".",
  forbidOnly: !!process.env.CI,
  reporter: process.env.CI ? [["github"], ["list"]] : "list",
  use: { browserName: "chromium", locale: "en-US", timezoneId: "America/Chicago", viewport: { width: 1280, height: 900 } },
});
