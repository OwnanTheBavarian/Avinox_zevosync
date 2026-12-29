// Made-up rides in the shape the phone app's /api answers have (LocalApi.kt, RideStats.kt).
const iso = (t) => new Date(t * 1000).toISOString().replace(".000Z", "+00:00");

export function summary(id, start, o = {}) {
  const r = {
    id, ride_id: 500 + id, serial: "TESTSERIAL0001", start: iso(start), end: iso(start + 3600), duration_s: 3600,
    distance_km: 20, ascent_m: 300, descent_m: 290, battery_start: 90, battery_end: 60, odometer_end_km: 1000 + 20 * id,
    max_speed_kmh: 45, avg_rider_power_w: 120, avg_motor_power_w: 180, max_heart_rate: 160, avg_heart_rate: 130,
    rider_energy_kj: 400, moving_time_s: 3400, avg_speed_kmh: 21.2, avg_cadence: 70, max_rider_power_w: 400,
    max_motor_power_w: 600, assist_seconds: { 1: 2000, 3: 1400 }, sample_count: 60, battery_pct_per_km: 1.5, ...o,
  };
  return r;
}

export function detail(r, { gps = true } = {}) {
  const n = 60, t0 = Date.parse(r.start) / 1000, step = r.duration_s / n;
  const each = (f) => Array.from({ length: n }, (_, i) => f(i));
  const lat = each((i) => (gps ? 39 + i / 1e4 : null)), lon = each((i) => (gps ? -94 - i / 1e4 : null));
  return {
    ...r,
    track: gps ? lat.map((v, i) => [v, lon[i]]) : [],
    series: {
      t: each((i) => Math.round(t0 + i * step)), distance_km: each((i) => (r.distance_km * i) / (n - 1)),
      speed_kmh: each(() => 20), assist: each((i) => (i < 30 ? 1 : 3)), gear: each((i) => 3 + (i % 5)), cadence: each(() => 70),
      rider_power_w: each(() => 120), motor_power_w: each(() => 180), rider_torque_nm: each(() => 15), motor_torque_nm: each(() => 30),
      altitude_m: each((i) => 300 + i), gradient_pct: each(() => 1), heart_rate: each(() => (r.avg_heart_rate == null ? null : 130)),
      battery_pct: each((i) => (r.battery_start == null ? null : r.battery_start - Math.floor(i / 6))),
      temperature_c: each(() => 30), lat, lon, battery_drain_pct_per_km: each(() => 1.5),
    },
    drain: { stretches: [], measured_pct: 30, measured_km: r.distance_km },
  };
}

// What /api/rides/<id>/insights answers (ride/Insights.kt); times are inside detail()'s series.
export function insights(r) {
  const t0 = Date.parse(r.start) / 1000, spans = [[t0 + 600, t0 + 1200]];
  return { points: [
    { key: "battery", title: "33% battery used, usually 22–30%", sub: "For this distance and climbing", chart: "drain", spans: [],
      band: { value: 33, lo: 22, hi: 30, from: 0, to: 45, color: "drain", this: "This ride 33%", usual: "Usual 22–30%" } },
    { key: "share", title: "36% pedaling, 64% motor on climbs", sub: "Pedaling is usually 40–48%", chart: "power", spans, split: 36 },
    { key: "modes", title: "Turbo used 71% more motor energy than Trail", sub: "Per mile, on similar climbs", chart: "assist", spans,
      bars: [{ label: "Trail", value: 24, unit: "Wh/mi", color: "assist2" }, { label: "Turbo", value: 41, unit: "Wh/mi", color: "assist3" }] },
  ] };
}

// What /api/trends answers: twelve rides ten days apart, the last one is ride 1.
export function trends(range) {
  const to = now - 2 * day, points = (f) => Array.from({ length: 12 }, (_, i) => ({ id: 12 - i, t: to - (11 - i) * 10 * day, v: f(i) }));
  const one = (key, title, unit, color, axis, f, o = {}) => ({ key, title, sub: `About ${key}`, unit, color, signed: false, value: String(f(11)), status: "About the same",
    points: points(f), line: points(f).map((p) => p.v), axis, ...o });
  return { range, rides: 12, need: 10, from: to - 110 * day, to,
    summary: [{ name: "Highest 5-minute pedaling power", text: "Up from 114 to 126 W" }, { name: "Heart rate during moderate pedaling", text: "About the same" }],
    series: [
      one("best30", "Highest pedaling power", "W", "you", { lo: 200, hi: 250, step: 25 }, (i) => 210 + i), one("best300", "Highest pedaling power", "W", "you", { lo: 100, hi: 140, step: 20 }, (i) => 110 + i),
      one("heart", "Heart rate during moderate pedaling", "bpm", "hr", { lo: 130, hi: 150, step: 10 }, (i) => 138 + (i % 3)),
      one("share", "Pedaling and motor on climbs", "%", "you", { lo: 20, hi: 50, step: 10 }, (i) => 30 + (i % 4), { sub: "33% pedaling, 67% motor" }),
      one("cadence", "Slow pedaling on climbs", "%", "gear", { lo: 0, hi: 60, step: 20 }, (i) => 40 - i, { sub: "Part of climbing time below 60 rpm" }),
      one("battery", "More or less battery than usual", "%", "drain", { lo: -10, hi: 10, step: 5 }, () => 0, { points: [], line: [], value: null, status: "No data" }),
    ],
    weeks: { average: "2.5", weeks: [{ start: "2026-06-01", hours: 2 }, { start: "2026-06-08", hours: 3 }, { start: "2026-06-15", hours: 0 }] } };
}

// The page's clock is set to this, so every ride is in the same month.
export const today = new Date("2026-06-15T18:00:00Z");
const now = today.getTime() / 1000;
const day = 86400;
export const plain = summary(1, now - 2 * day);
// Two rides shown as one: 90 to 60 %, charged to 85 %, then down to 50 %.
export const merged = summary(2, now - 3 * day, {
  duration_s: 9000, end: iso(now - 3 * day + 9000), distance_km: 40, battery_start: 90, battery_end: 50,
  battery_used_pct: 65, battery_charged_pct: 25, battery_pct_per_km: 1.625,
  merged: [{ ride_id: 502, start: iso(now - 3 * day) }, { ride_id: 503, start: iso(now - 3 * day + 5400) }],
});
// A ride with nothing optional: no battery, heart rate or energy.
export const sparse = summary(3, now - 4 * day, {
  battery_start: null, battery_end: null, battery_pct_per_km: null, max_heart_rate: null, avg_heart_rate: null,
  rider_energy_kj: null, avg_cadence: null, odometer_end_km: null,
});
export const rides = [plain, merged, sparse];
