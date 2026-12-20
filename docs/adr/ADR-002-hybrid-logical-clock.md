# ADR-002: Hybrid Logical Clock for record timestamps

Status: Accepted (2026-12-20)

## Context

Last-writer-wins merges need to know which edit is newer. Phone clocks in a
disaster zone can be wrong by seconds or hours, and there is no network time.
Using raw wall-clock time lets an edit made *after* seeing another edit lose
to it if the first phone's clock was fast. The engine must also never read the
system clock directly (design rule 2), so the simulator can control time.

## Options

1. **Timestamp value class plus a stateful `HybridLogicalClock`** with `now()`
   and `receive(remote)`, following Kulkarni et al. (2014).
2. **Pure functions** `tick(last, physical)` / `receive(last, remote, physical)`;
   the caller stores the state.
3. **Timestamp packed into one `Long`** (48-bit ms + 16-bit counter).

## Decision

Option 1. A timestamp is `HlcTimestamp(wallMillis, counter, nodeId)`, ordered
by wall time, then counter, then node id, so every pair of timestamps from
different phones is strictly ordered. Physical time comes from an injected
`Clock` interface; the engine ships no real clock implementation.

`receive()` rejects a remote timestamp more than `maxDriftMillis` ahead of the
local physical clock (default 1 hour) by throwing `ClockDriftException`, and
leaves the clock unchanged.

## Consequences

- An edit made after receiving another edit always gets a bigger timestamp.
- Timestamps never go backwards on a phone, even if its clock is set back.
- The clock is not thread-safe; it relies on the single storage writer thread
  (design rule 6).
- Drift limit trade-off: if the *receiving* phone's clock is far behind,
  valid records are rejected until its clock is corrected. Too small a limit
  drops real data; too large lets one bad clock push all timestamps forward.
  One hour is a starting point; revisit with simulator results in Phase 2.
- If records exceed 1 KB (step 1.5), timestamps can be *serialized* in packed
  form (option 3) without changing this API.
