# AegisGuard v3.1.18 Release Notes

## Overview
AegisGuard v3.1.18 adds transparent DoH-to-UDP fallback status visibility, accessibility labels across all main interactive controls, expands `AegisAuditUnitTest` to **38 automated regression tests**, and upgrades GitHub Actions CI to compile the core engine and run both unit and 100k stress tests on every push and pull request.

---

## Key Changes in v3.1.18
- **DoH Fallback Visibility (`DnsForwarder.java`, `MainActivity.java`)**: Displays `(UDP Fallback)` when an encrypted DoH endpoint is unreachable and falls back to hardened UDP 53 racing.
- **Accessibility (`activity_main.xml`, `activity_settings.xml`)**: Added 15 `android:contentDescription` labels for interactive buttons, rows, and cards.
- **Expanded Tests (`AegisAuditUnitTest.java`)**: Increased from 26 to **38 tests**, covering `DynamicFeedParser` extraction, URL-path rejection, zero-breakage domain safety, section categorization, `@@||` unbreak precedence, and `createNodataDnsPayload()`.
- **Upgraded CI (`.github/workflows/ci.yml`)**: Installs JDK 17 + Android SDK Platform 34, runs `verify_ids.py`, compiles core Java classes, and runs `AegisAuditUnitTest` + `AegisGuardStressTest`.

---

## Verification Summary
| Check | Result |
|---|---|
| `tools/verify_ids.py` | Main (22/21) & Settings (30/30) — **0 missing** |
| `AegisAuditUnitTest` | **38 / 38 passed (0 failed)** |
| `AegisGuardStressTest` | **100,000 / 100,000 (100.00%)** in **`596 ms`** (`167,785/sec`; **`0.0090 ms/domain`**) |
| APK Signing | v1 / v2 / v3 verified |
