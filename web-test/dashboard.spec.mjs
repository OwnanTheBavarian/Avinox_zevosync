import { test as base, expect } from "@playwright/test";
import { readFile } from "node:fs/promises";
import { extname, join, normalize } from "node:path";
import { fileURLToPath } from "node:url";
import { detail, insights, merged, plain, rides, sparse, today, trends } from "./rides.mjs";

const web = fileURLToPath(new URL("../web/", import.meta.url));
const types = { ".html": "text/html", ".js": "text/javascript", ".css": "text/css", ".svg": "image/svg+xml", ".json": "application/json", ".png": "image/png" };

// The page gets its files from web/ and its data from rides.mjs; nothing else is reachable.
// Any script error or unexpected request to /api fails the test.
const test = base.extend({
  list: [rides, { option: true }],
  points: [null, { option: true }],
  page: async ({ page, list, points }, use) => {
    const problems = [];
    await page.clock.setFixedTime(today);
    page.on("pageerror", (e) => problems.push(String(e)));
    await page.route("**/*", async (route) => {
      const url = new URL(route.request().url());
      if (url.hostname !== "dashboard.test") return route.abort();
      const p = url.pathname;
      const json = (body, status = 200) => route.fulfill({ status, json: body });
      if (p === "/api/rides") return json({ total: list.length, rides: list });
      const card = p.match(/^\/api\/rides\/(\d+)\/insights$/);
      if (card) return json(points ?? insights(list.find((x) => x.id === Number(card[1]))));
      if (p === "/api/trends") return json(list.length ? trends(url.searchParams.get("range")) : { range: "90", rides: 0, need: 10, from: null, to: null, summary: [], series: [], weeks: null });
      if (p.startsWith("/api/rides/")) {
        const r = list.find((x) => x.id === Number(p.split("/").pop()));
        return r ? json(detail(r, { gps: r !== sparse })) : json({ error: "not found" }, 404);
      }
      if (p === "/api/latest") {
        const r = list[0];
        return r ? json({ last_sync: null, as_of: r.end, serial: r.serial, battery_pct: r.battery_end, battery_source: "last_ride", battery_at: r.end, odometer_km: r.odometer_end_km, last_ride: r }) : json({ error: "no rides" }, 404);
      }
      if (p === "/api/hr-zones") return json({ hr_max: 180, source: "set", observed_max: 160, bounds: [108, 126, 144, 162], rides: { 1: [100, 900, 1800, 500, 100] } });
      if (p === "/api/server") return json({ version: "0.0.0" });
      if (p === "/api/settings/display") return json({});
      if (p.startsWith("/api/")) { problems.push(`unexpected request ${p}`); return json({}, 404); }
      const file = join(web, normalize(p === "/" ? "/index.html" : p));
      try { return await route.fulfill({ body: await readFile(file), contentType: types[extname(file)] ?? "application/octet-stream" }); }
      catch { problems.push(`missing file ${p}`); return route.fulfill({ status: 404 }); }
    });
    await use(page);
    expect(problems).toEqual([]);
  },
});

const open = (page, hash) => page.goto(`http://dashboard.test/${hash}`);
const strip = (page, label) => page.locator(".wstrip > *").filter({ hasText: label }).first();

test("overview shows the rides", async ({ page }) => {
  await open(page, "#/");
  await expect(page.locator("#view")).toContainText("mi");
  await expect(page.locator("#foot2")).toContainText("0.0.0");
});

test("the ride list has one row per ride, month totals, and opens a ride", async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem("avinox-group", "1"));
  await open(page, "#/rides");
  const rows = page.locator(".ridetbl tr[role=link]");
  await expect(rows).toHaveCount(rides.length);
  // 30 % for the plain ride and 65 % for the merged one, which was charged in between.
  await expect(page.locator(".ridetbl tr.msub")).toContainText("95% used");
  await rows.first().click();
  await expect(page).toHaveURL(/#\/ride\/1$/);
});

test("a ride shows its battery use and charts", async ({ page }) => {
  await open(page, `#/ride/${plain.id}`);
  await expect(strip(page, "Battery")).toContainText("90→60");
  await expect(strip(page, "Battery")).toContainText("30% used");
  await expect(page.locator(".uplot").first()).toBeVisible();
});

test("a merged ride counts the battery used in every part", async ({ page }) => {
  await open(page, `#/ride/${merged.id}`);
  await expect(strip(page, "Battery")).toContainText("65% used");
  await expect(page.locator(".wstrip")).toContainText("24.9");
});

test("missing values are shown as a dash, not 0", async ({ page }) => {
  await open(page, `#/ride/${sparse.id}`);
  await expect(strip(page, "Battery")).toContainText("—");
  await expect(page.locator(".wsub")).toContainText("Rider energy —");
  await expect(page.locator(".wsub")).toContainText("Heart rate —");
  await expect(page.locator("#view")).not.toContainText("NaN");
});

test("ride insights show the points, and a click marks one on the charts and map", async ({ page }) => {
  await open(page, `#/ride/${plain.id}`);
  const points = page.locator(".insight");
  await expect(points).toHaveCount(3);
  await expect(points.nth(0)).toContainText("33% battery used, usually 22–30%");
  await expect(points.nth(1)).toContainText("Motor 64%");
  await expect(points.nth(2)).toContainText("41Wh/mi");
  await points.nth(1).click();
  await expect(points.nth(1)).toHaveAttribute("aria-pressed", "true");
  await expect(page.locator(".stack .tr.on")).toContainText("Rider");
  await points.nth(0).click();
  await expect(points.nth(1)).toHaveAttribute("aria-pressed", "false");
  await expect(page.locator('.routebar [data-mode="drain"]')).toHaveAttribute("aria-pressed", "true");
  await points.nth(0).click();
  await expect(page.locator(".insight[aria-pressed=true]")).toHaveCount(0);
});

test("the battery cell makes no comparison of its own", async ({ page }) => {
  await open(page, `#/ride/${plain.id}`);
  await expect(strip(page, "Battery per mi")).toContainText("whole ride");
  await expect(page.locator(".wstrip")).not.toContainText("average");
});

test.describe("with nothing to compare", () => {
  test.use({ points: { points: [] } });
  test("the ride has no insights card", async ({ page }) => {
    await open(page, `#/ride/${plain.id}`);
    await expect(page.locator(".uplot").first()).toBeVisible();
    await expect(page.locator(".insights")).toHaveCount(0);
  });
});

test("trends show the summary and a chart per figure, and a dot opens its ride", async ({ page }) => {
  await open(page, "#/trends");
  await expect(page.locator(".nav a[aria-current=page]")).toHaveText("Trends");
  await expect(page.locator("#sub")).toContainText("12 rides");
  await expect(page.locator(".trendsum")).toContainText("Up from 2.3% to 3.1%");
  const card = (title) => page.locator(".trend").filter({ has: page.getByRole("heading", { name: title, exact: true }) });
  const best = card("Pedaling power");
  await expect(best.locator(".tdot")).toHaveCount(12);
  await expect(best.locator(".tv")).toContainText("79");
  await best.getByRole("button", { name: "Best 5 minutes" }).click();
  await expect(best.locator(".tv")).toContainText("121");
  await expect(card("Pedaling and motor power").locator(".tdot")).toHaveCount(24);
  await expect(card("Pedaling and motor power")).toContainText("25% pedaling, 75% motor");
  await card("Heart rate").getByRole("button", { name: "Same pedaling power" }).click();
  await expect(card("Heart rate")).toContainText("No data in these dates.");
  await expect(card("Riding per week").locator(".bar")).toHaveCount(3);
  await card("Riding per week").getByRole("button", { name: "Miles" }).click();
  await expect(card("Riding per week").locator(".tv")).toContainText("31.0mi");
  await page.getByRole("button", { name: "All time" }).click();
  await expect(page.locator(".trendsum h3")).toHaveText("All time");
  await best.locator(".tdot").last().click({ force: true });
  await expect(page).toHaveURL(/#\/ride\/1$/);
});

test.describe("with no rides", () => {
  test.use({ list: [] });
  test("trends say so", async ({ page }) => {
    await open(page, "#/trends");
    await expect(page.locator("#view")).toContainText("No rides of 2 miles or more in these dates.");
  });
  test("the overview still opens", async ({ page }) => {
    await open(page, "#/");
    await expect(page.locator("#view")).not.toBeEmpty();
    await expect(page.locator("#view")).not.toContainText("NaN");
  });
});
