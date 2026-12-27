# AegisGuard v3.1.15 Release Notes

## Overview
AegisGuard v3.1.15 completes the remaining security, correctness, performance, and quality hardening items identified in the post-`v3.1.14` audit—adding upstream DNS TxID randomization, response `QNAME`/`QTYPE` verification, real DNS answer TTL honoring, halved UDP amplification, callback-based cache invalidation, and a new targeted unit test suite.

---

## Key Improvements in v3.1.15
- **DNS Response Integrity (`DnsPacketParser.java`, `DnsForwarder.java`)**
  - Randomizes outgoing upstream DNS TxIDs with `SecureRandom` and restores client TxID on return.
  - Verifies response Question (`QNAME`/`QTYPE`) matches the outgoing query via `matchesQuestion()`.
  - Parses real upstream DNS TTLs via `extractMinAnswerTtlSeconds()` (clamped `30s`–`3600s`, fallback `300s`); reduces stale-while-revalidate grace from 7 days to 24 hours.
  - Races top 2 resolvers in Wave 1 (escalating to 4 on 120ms retry) to cut UDP amplification in half while maintaining fast load times.
  - Deduplicates `prewarmHotDomains()` with `AtomicBoolean isPrewarming`.
- **FilterEngine Hardening (`FilterEngine.java`)**
  - Fixed the final `.toLowerCase()` call inside `isEssentialService()` to `Locale.US`.
  - Added `MALWARE_DOMAINS` to the fast-path check inside `isEssentialService()`.
  - Removed `conviva.com` from `isEssentialService()`.
  - Replaced `Class.forName` reflection with `setCacheInvalidationCallback()`.
- **UI, Service, CI & Cleanup**
  - Removed unused `TeslaShieldView.java` and dead `DnsForwarder.createServfailResponse()`.
  - Flushed DNS cache when toggling category switches in `SettingsActivity` and unified dialogs to the dark theme.
  - Changed persistent silent notification channel/priority to `IMPORTANCE_LOW`/`PRIORITY_LOW` and replaced hardcoded `"100% Protected"`/`"< 0.01 ms"` claims with accurate labels.
  - Upgraded `tools/verify_ids.py` to validate both `activity_main.xml` and `activity_settings.xml` with non-zero exit on error.
  - Added `AegisAuditUnitTest.java` (26 targeted regression tests).

---

## Verification Summary
| Suite / Check | Result |
|---|---|
| `tools/verify_ids.py` | Main (22/21) & Settings (30/30) — **0 missing** |
| `AegisAuditUnitTest` | **26 / 26 passed (0 failed)** |
| `AegisGuardStressTest` | **100,000 / 100,000 (100.00%)** in `889 ms` (`0.0178 ms/domain`) |
| `TestTurtleCute` | **126 / 126 (100.0%)** |
| `TestD3Host` | **131 / 131 (100.0%)** |
| `TestCanYouBlockIt` | **26 / 26 (100.0%)** |
| `TestAdBlockTesterDomains` | **13 / 13 (100.0%)** |
| APK Signing | v1 / v2 / v3 verified |
