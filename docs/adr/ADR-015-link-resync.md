# ADR-015: Resync links that stay in range

Status: Accepted (2026-12-23)

## Context

`Mobility` started a sync only when a link opened. A pair that stayed in
range finished its sync and then went quiet for as long as it stayed in
range. Anything either phone learned afterwards (a local write, or records
from a third phone) did not reach the other until they moved apart and met
again. Convergence measured in step 2.7 would have measured this gap, not
the protocol.

## Options

1. **Resync on a timer**: restart every finished link every N seconds. Simple,
   but each hop can wait up to N seconds, which adds up over many hops, and
   quiet pairs keep exchanging Hellos.
2. **Resync when the summaries differ**: after a complete sync both phones
   adopted each other's summary, so they are equal. If they differ later, one
   of them learned something. Fast, and no traffic when there is no news. It
   misses records that arrived in a sync that broke before Done: those are
   held but in no summary (ADR-007).
3. **Push**: a phone that learns something tells its open links straight away.
   Fastest, but it needs a new message and a change to the protocol.

## Decision

Option 2, with option 1 as a slow fallback. On each tick, a finished link
whose phones are still in range restarts if their summaries differ, or if it
started at least `resyncMillis` ago (default 10 s). Restarting closes the
finished link, which has nothing queued or in flight, and opens a new one.
`Mobility.syncsStarted` counts every sync, resyncs included.

## Consequences

- Tests: phones that never move pass on a record written after their first
  sync within one tick, with the fallback set very long, so the summary check
  alone does it. A quiet pair resyncs exactly at the fallback interval (7
  syncs in 60 s). Turning the resync off makes both tests fail.
- News waits at most one tick (1 s) per hop, plus the sync itself.
- If a phone keeps rejecting a peer's record (a forged one), their summaries
  never agree, and the pair resyncs every tick. The cost is bounded (one sync
  per second per pair), and such records are rare.
- Step 2.7 measures how fast records spread with this rule in place.
