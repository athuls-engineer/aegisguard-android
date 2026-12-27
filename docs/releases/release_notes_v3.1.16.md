# AegisGuard v3.1.16 Release Notes

## Overview
AegisGuard v3.1.16 refactors `FilterEngine.isEssentialService()` from a 317+ linear string chain (with 13 duplicates) into deduplicated `O(labels)` `HashSet<String>` suffix sets—cutting per-domain evaluation time to **`0.0089 ms`** (2.25× faster than `v3.1.15`, 2.5× faster than `v3.1.12`) and accelerating 250k-line threat feed ingestion with identical matching semantics.

---

## Key Changes in v3.1.16
- **`FilterEngine.java`**: Replaced linear `equals`/`endsWith` whitelist checks with:
  - `ESSENTIAL_EXACT_ONLY` (17 entries)
  - `ESSENTIAL_SUFFIX_ONLY` (28 entries)
  - `ESSENTIAL_EXACT_OR_SUFFIX` (287 entries)
  - Removed all 13 duplicate whitelist entries.

---

## Verification Summary
| Suite / Check | Result |
|---|---|
| `tools/verify_ids.py` | Main (22/21) & Settings (30/30) — **0 missing** |
| `AegisAuditUnitTest` | **26 / 26 passed (0 failed)** |
| `AegisGuardStressTest` | **100,000 / 100,000 (100.00%)** in **`561 ms`** (`178,253/sec`; **`0.0089 ms/domain`**) |
| `TestTurtleCute` | **126 / 126 (100.0%)** |
| `TestD3Host` | **131 / 131 (100.0%)** |
| `TestCanYouBlockIt` | **26 / 26 (100.0%)** |
| `TestAdBlockTesterDomains` | **13 / 13 (100.0%)** |
| APK Signing | v1 / v2 / v3 verified |
