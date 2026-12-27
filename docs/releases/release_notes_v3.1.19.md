# AegisGuard v3.1.19 Release Notes

## Overview
AegisGuard v3.1.19 fixes real-time telemetry counter lag on the dashboard by eliminating overlapping `ValueAnimator` instances, adding instant zero-lag updates for small increments, and adding a foreground-only 1-second live refresh ticker.

## What's Fixed
- **`MainActivity.java`**:
  - Cancels any in-flight `ValueAnimator` on a counter before starting a new one.
  - Updates `Ads Neutralized` and `Trackers Blocked` immediately (no 400ms lag) when `delta <= 5`, and uses exact `long`/`double` math for larger jumps.
  - Uses a lightweight `refreshCountersOnly()` on `onTrafficEvent()` instead of redrawing the entire screen on every DNS packet.
  - Adds a 1-second foreground telemetry ticker (started in `onResume()`, stopped in `onPause()`).
