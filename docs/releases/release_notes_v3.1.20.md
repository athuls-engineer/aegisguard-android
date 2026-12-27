# AegisGuard v3.1.20 Release Notes

## Overview
AegisGuard v3.1.20 eliminates the 2.5–3 second DNS stalling latency caused by strict dual-stack `InetAddress` matching, unguarded DoH cold-timeout retries, unreachable IPv6 upstream DNS slots, and overly slow retry/timeout intervals.

## What's Fixed
- **`DnsForwarder.java`**:
  - Added `isExpectedUpstream()` with IPv4-mapped IPv6 (`::ffff:`) and scope-ID (`%wlan0`) normalization so valid responses are never silently dropped into a 2.5s timeout.
  - Added a **60-second DoH circuit breaker** (`dohBackoffUntilMs`) and reduced DoH timeouts to `800ms` connect / `1000ms` read so slow/blocked DoH never stalls page loads.
  - Skips unreachable `Inet6Address` upstream DNS targets when `!hasPhysicalIpv6`.
  - Races top 3 reachable resolvers in Wave 1 with faster retries (`80ms` / `220ms`) and `1200ms` max socket timeout.
