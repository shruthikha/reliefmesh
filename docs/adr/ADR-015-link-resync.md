# ADR-015: Resync links that stay in range

Status: Accepted (2026-12-23). Fallback narrowed on 2026-12-24 (see the end).
Updated by ADR-019: a phone that learns something now resyncs its other links
at once; the tick rules below stay as a safety net.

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

## Update (2026-12-24): fallback only for unpromised records

Profiling the step 2.7 benchmarks showed the 10 s fallback firing on every
finished link, though in most cases nothing could be missing: about half of
all syncs at 500 phones.

If two phones' summaries are equal, their stores can only differ by records
one of them holds but its summary does not promise: records that arrived in
a sync that broke before Done. Without such records, the stores are provably
the same. The fallback now fires (still at most every `resyncMillis`) only
when one of the two phones holds an unpromised record.

- Syncs at 250 phones fell from 43,886 to 17,861; convergence times did not change.
- The quiet-pair test now expects one sync in 60 s, not seven.
- A new test makes exactly the case the fallback exists for: Bob gets a
  record from a sync that breaks before Done, so his summary still equals
  Carol's. Carol gets the record at the fallback, 10 s after their last sync.
  With the fallback turned off, that test fails.
- A record that stays unpromised everywhere (no phone holding it ever completes
  a sync with its writer's chain) is resent at most every 10 s per pair. That
  is the same bound as before.

