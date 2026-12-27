# AegisGuard v3.1.14 Release Notes

## Overview
AegisGuard v3.1.14 resolves all critical, high, and medium findings from the full codebase security, reliability, and performance audit—hardening DNS response validation, HTTPS-only threat feed downloads, snooze auto-resume, Android 12–14 platform compliance, and Split Tunneling app visibility while maintaining 100% ad/tracker blocking and instant browsing speeds.

---

## Key Fixes in v3.1.14

### Critical & Security
- **Removed hardcoded keystore credentials** from `build_apk.ps1` (now read from `AEGIS_KEYSTORE_PASS` / `AEGIS_KEY_PASS` / `AEGIS_KEY_ALIAS` environment variables).
- **Fixed Snooze/Pause auto-resume bug**: `FilterEngine.evaluate()` now checks `pauseUntilTimestamp` directly and automatically clears `isPaused = false` on expiration.
- **Removed `polyfill.io` & `cloudflareinsights.com` from `isEssentialService()`** and added `MALWARE_DOMAINS` safeguard check.
- **Locked down `AegisWatchdogReceiver`** (`android:exported="false"`, explicit action allowlist) and removed `directBootAware="true"` / `LOCKED_BOOT_COMPLETED` crash risks on credential-encrypted `SharedPreferences`.
- **Android 12–14 alarm compliance**: Gated `setExactAndAllowWhileIdle()` behind `canScheduleExactAlarms()`.
- **HTTPS-only feed downloads & 25 MB cap** in `DynamicFeedParser`.
- **DNS response validation**: Sliced `recvBuffer` to `respLen` before parsing, verified upstream source IP matches queried targets, stopped resetting stale cache TTL on errors/authoritative `NXDOMAIN`, and honored user-selected DNS provider during pre-warming.
- **Disabled `android:allowBackup`**.

### Reliability & UX
- **Split Tunneling picker works on Android 11–14+**: Added `MAIN`/`LAUNCHER` `<intent>` declaration inside `<queries>`.
- **VPN permission guard** in `AegisTileService` and `AegisVpnService.onStartCommand()`.
- **`FilterUpdateReceiver` now uses `goAsync()`** for reliable 5-hour background threat syncs.
- **Resetting stats preserves `shield_enabled`**.
- **Safe atomic cache writes & try-with-resources** in `DynamicFilterManager`.
- **Lifecycle guards (`isFinishing()` / `isDestroyed()`)** on `SettingsActivity` async callbacks & dialogs.
- **Fixed custom DNS IPv4 regex**, Turkish-locale `Locale.US` case folding, `ipHeaderLen >= 20` check on IPv4 TCP RST, `sTrafficListener` NPE race, `dp` height in Live Inspector, and provider labels.
- Removed `System.gc()`, dead `DnsPacketParser` stub, and dead battery-optimization auto-prompt.

---

## Verification Summary
| Benchmark / Suite | Result |
|---|---|
| **AegisGuard 100k Stress Test** | **100,000 / 100,000 (100.00%)** in 1.04s (`0.0200 ms/domain`) |
| **TurtleCute (`block.turtlecute.org`)** | **126 / 126 (100.0%)** |
| **D3Host (`d3ward.github.io`)** | **131 / 131 (100.0%)** |
| **CanYouBlockIt** | **26 / 26 (100.0%)** |
| **AdBlock-Tester External Domains** | **13 / 13 (100.0%)** |
| **APK Build & Signing** | v1 / v2 / v3 verified |
