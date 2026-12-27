# AegisGuard v3.1.13 Release Notes

## Overview
AegisGuard v3.1.13 fixes the bug where AegisGuard automatically overrode/hijacked other VPN apps when you tried to connect to them.

---

## What's Fixed in v3.1.13

### 1. Clean Handover When Another VPN Connects (`AegisVpnService.java`)
- **Root Cause**: On Android, connecting a new VPN revokes the previous `VpnService` via `onRevoke()`. Previously, `onRevoke()` called `stopVpn(false)`, leaving `shield_enabled = true` and `sUserExplicitStop = false`. That immediately triggered `AegisWatchdogReceiver`'s 300ms `AlarmManager` resurrection (from `onRevoke()`, `onDestroy()`, and the worker loop exit), reclaiming the VPN slot and kicking off the other VPN.
- **Fix**: `onRevoke()` now calls `stopVpn(true)` and `stopSelf()`, immediately cancelling all watchdog alarms, marking the shield disabled, and updating the UI and Quick Settings tile to Off.

### 2. Active VPN Guard on Watchdog & Boot (`AegisWatchdogReceiver.java`, `BootReceiver.java`)
- Added `isAnotherVpnActive(Context)` using `ConnectivityManager` / `NetworkCapabilities.TRANSPORT_VPN`.
- Background resurrection alarms (`onReceive`, `triggerImmediateResurrection`), `onDestroy()`, and `BootReceiver` now stand down whenever another VPN is active so AegisGuard never overrides a VPN you chose to connect.
- Tapping **Start** in AegisGuard or its Quick Settings tile continues to work normally whenever you want to switch back.
