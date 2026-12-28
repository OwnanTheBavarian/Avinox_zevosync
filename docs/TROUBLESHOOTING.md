# Troubleshooting and other bikes

ZevoSync is tested on one bike: an Amflow PL Carbon Pro with a DJI Avinox
drive unit, on Android 17. This page covers the usual problems and what to
collect when a bike behaves differently.

## Sync status messages

The line under **Sync now** on Home says what the last sync found.

| Message | What it means |
|---|---|
| No paired bike | Android has no bonded Bluetooth device whose name starts with `AVINOX`. Pair the bike in the Avinox Ride app first; ZevoSync uses that bond. |
| Bluetooth is off | Bluetooth is switched off on the phone. |
| Bluetooth permission needed | The app was not allowed "Nearby devices". Allow it in Android's app settings or when the app asks. |
| Bike is off / Bike not nearby | The bike did not answer. It has to be switched on and within a few metres. |
| Skipped, Avinox Ride in use | Avinox Ride ran in the last minutes and may hold the Bluetooth link. Close it and sync again. This check needs **Usage access** for ZevoSync; without it the app does not skip. |
| Up to date | The bike has no ride the phone does not already have. |
| N new rides saved | Rides were downloaded and stored on the phone. |

Automatic syncs run about every 15 minutes while the phone is on Wi-Fi.
Android may run them less often for an app that is rarely opened; opening the
app moves it back to the normal schedule.

## Other problems

- **A ride is missing.** The bike keeps a limited number of rides. Rides the
  bike no longer has cannot be downloaded; a backup or an export from another
  phone can be imported (Settings → Rides file → Import).
- **The dashboard does not open in the browser.** The computer must be on
  the same Wi-Fi as the phone. Guest networks and some mesh systems keep
  devices from reaching each other. A VPN on the phone or the computer can
  also block it. The address changes when the phone gets a new Wi-Fi
  address; Settings → Dashboard shows the current one.
- **The dashboard stopped.** It stops after 60 minutes without use and when
  Wi-Fi drops. Start it again in Settings → Dashboard.
- **Backup says the folder can no longer be opened.** The folder was moved,
  deleted, or its app (for example Google Drive) signed out. Choose the
  folder again in Settings → Backup.
- **Ask AI says the key was rejected.** The key was revoked or has no credit
  left; check it at platform.claude.com.
- **Check for updates finds nothing.** Updates come from this repository's
  GitHub releases.

## Reporting a problem

Settings → Diagnostics → **Share log** shows a copy of the app's log with the
bike serial, Bluetooth details, addresses, locations and dates removed. Save it
as a file, copy it as text or share it, and open an issue on this repository
with:

- the bike make and model, and the drive unit if known;
- the Avinox Ride app version and the bike's firmware version (both in
  Avinox Ride);
- the phone model and Android version;
- the log, taken after a sync with the bike on: it lists the connection, the
  Bluetooth service and the rides stored on the bike;
- for a bike other than the tested one, the debug report: turn on **Show debug
  data** in Settings → Diagnostics, then Bike → **Debug data** → **Share report**.

## A different bike or drive unit

What the app relies on, and where it may differ on another bike:

| What | Where in the code | On the tested bike |
|---|---|---|
| Bike found by its bonded name starting with `AVINOX` | `BikeBle.bondedBike` | `AVINOX` plus six characters |
| Bluetooth service `FFF0`, write `FFF5`, notify `FFF4` | `BikeBle` | as listed |
| DJI DUML messages: `57/13` ride range, `57/14` ride summary, `00/2a` file transfer, `57/09` live status, `57/06` charge limit | `BikeBle`, `docs/FINDINGS.md` §1–3, §5 | as listed |
| Ride file format: a header (251 bytes, 163 in version 6), then frames | `ride/RideParser.kt`, `docs/FINDINGS.md` §4 | as listed |
| Suspension page | `SuspensionScreen.kt` | FOX 36 GRIP X2 fork, FOX Float X shock |

When a bike differs, the most useful thing is a Bluetooth capture of Avinox
Ride talking to it. `research/ble/README.md` describes how: Android's
Bluetooth HCI snoop log while doing a few timed actions in Avinox Ride, then
`research/ble/pull.sh` and the decoders in `research/ble/`.

**A capture contains private data.** Avinox Ride sends the account e-mail to
the bike on every connection, and a capture during a ride holds GPS
positions. Do not attach a capture to a public issue; share it privately, or
share only the decoded lines that matter.

A ride file from the bike (the Rides file export holds them under `raw/`)
helps with parser differences, but it holds the ride's GPS track and the
bike serial. The same applies: share it privately.
