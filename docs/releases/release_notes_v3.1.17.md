# AegisGuard v3.1.17 Release Notes

## Overview
AegisGuard v3.1.17 adds **RFC 8484 Encrypted DNS-over-HTTPS (DoH)** support with zero external dependencies and automatic UDP fallback—closing the final open security gap from the audit while keeping default `"racing"` mode ultra-fast for instant page loading.

---

## What's New in v3.1.17
- **RFC 8484 Encrypted DoH (`DnsForwarder.java`)**:
  - Wire-format `POST` (`application/dns-message`), redirects disabled, `2000ms` connect / `2500ms` read timeout, 4096-byte response cap.
  - Full `matchesQuestion()` + `hasValidIpAnswer()` validation on every DoH response.
  - DoH-aware pre-warming so DoH users never send pre-warm lookups over plaintext UDP 53.
  - Seamless fallback to hardened UDP 53 racing if a DoH server is blocked by a captive portal/firewall.
- **New DNS Provider Options (`SettingsActivity.java`, `MainActivity.java`)**:
  - `Cloudflare Encrypted DoH (HTTPS)`
  - `Google Encrypted DoH (HTTPS)`
  - `Quad9 Encrypted DoH (HTTPS)`
  - `AdGuard Encrypted DoH (HTTPS)`
  - Fixed `getProviderIndex()` to use `dnsProviderKeys.length - 1` dynamically.
  - Default `"racing"` remains on instant 2-way Wave 1 UDP racing.

---

## Verification Summary
| Check | Result |
|---|---|
| `tools/verify_ids.py` | Main (22/21) & Settings (30/30) — **0 missing** |
| `AegisAuditUnitTest` | **26 / 26 passed (0 failed)** |
| `AegisGuardStressTest` | **100,000 / 100,000 (100.00%)** in `797 ms` (`125,471/sec`) |
| APK Signing | v1 / v2 / v3 verified |
