# ADR-017: Random waypoint mobility for benchmarks (updates ADR-011)

Status: Accepted (2026-12-24). Updates ADR-011: the random walk stays, but
benchmarks use random waypoint.

## Context

ADR-011 moves each phone by a random walk: every second, a new random heading.
The first benchmark runs in step 2.7 did not converge. A 100-phone run ended
with records held by groups of 6, 72 and 84 phones, and 6 different summaries.

The cause was the model, not the protocol:

- Phones barely moved. A fresh heading every step makes the distance covered
  grow only with the square root of time. The median phone moved **8.6 m in
  140 s** (max 27 m) in a 362 m zone.
- The protocol was fine: all **309** pairs still in range at the end held
  exactly the same records.

So the mesh was nearly frozen, and phones outside the main cluster at the
start never joined it. A benchmark on this model measures the partitions of a
static graph, and the step 2.8 gate could never pass, whatever the protocol did.

## Options

1. **Random waypoint**: pick a random destination and a speed, walk there in a
   straight line, pause, repeat. The standard model in mobile-network research.
   Phones cross the zone, so groups meet. Known quirk: phones gather slightly
   towards the centre of the zone.
2. **Random walk with a steady heading**: turn by a small angle each step
   instead of choosing a fresh heading. Smallest change, but mixing is slower
   and depends on a tuning knob.
3. **Keep the walk, measure only reachable phones**: no model change, but the
   headline becomes "every reachable phone agrees", and the 2.8 gate as written
   cannot be met.

## Decision

Option 1, next to the existing walk.

- `Movement` is the per-phone interface (`startPosition`, `next`), and
  `MovementModel` makes one per phone from the phone's own seeded `Random`.
- `Walker` (the random walk) is unchanged and stays the default in
  `Mobility`, so existing tests and their expected behaviour are untouched.
- `WaypointWalker`: destination uniform in the zone, speed uniform in
  0.5-1.5 m/s per leg, pause uniform in 0-30 s on arrival.
- The benchmarks (`Bench`) use `MovementModel.RANDOM_WAYPOINT`, and the run is
  320 s: edits in the first 20 s, then time for distant phones to walk into range.

## Consequences

- With waypoints, every quick-suite run converged, with 0 missing and 0
  duplicated records, including runs with 20% link breaks.
- Tests: a waypoint walker stays in the zone, never exceeds its top speed, and
  pauses on arrival. In five minutes at 1 m/s it gets more than 150 m from its
  start, where the random walk stays within 60 m. Two phones that start out of
  range in an 800 m zone meet within an hour.
- Starting positions are uniform, but waypoint phones drift towards the
  centre over time, so density is not exactly constant during a run. The
  benchmark keeps density equal across sizes at the start; this is noted in
  the bench README.
- The random walk remains for tests that want phones to stay put.
