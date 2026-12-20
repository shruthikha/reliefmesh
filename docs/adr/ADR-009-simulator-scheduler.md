# ADR-009: Simulator scheduler as a discrete-event queue

Status: Accepted (2026-12-20)

## Context

The simulator must run 500 to 1,000 virtual phones, with mobility and link
failures, in a way that is reproducible: the same seed must give the same run,
byte for byte (design rule 7). Engine code reads time only through `Clock`
(rule 2), so the simulator has to supply the time.

## Options

1. **Discrete-event queue**: a priority queue of `(time, sequence, action)`.
   The loop jumps the clock to the next event. Nothing sleeps.
2. **Real-time loop**: each phone runs on its own thread and sleeps between
   actions. Simple to read, but not reproducible, and a 30-minute scenario takes
   30 minutes.
3. **Tick loop**: advance time by a fixed step (e.g. 10 ms) and check every
   phone each tick. Reproducible, but wastes work on quiet ticks and quantises
   timing.

## Decision

Option 1. `Scheduler` keeps a `PriorityQueue` ordered by `(atMillis, sequence)`.
`sequence` is a counter that increases on every `at`/`after` call, so no two
events ever compare equal. Ties at the same time therefore run in scheduling
order, never in hash or thread order. `VirtualClock` is the `Clock` the engine
reads; the scheduler sets it to each event's time before running the event.

## Consequences

- Reproducible: the queue order depends only on the schedule and the seed.
- Fast: a simulated hour costs only the events in it.
- One event loop runs on one thread. Phase 2's worker pool therefore has to
  be designed around this: workers can run engine merges in parallel, but the
  scheduler must still apply their results in a fixed order to keep runs
  deterministic.
- Events must be scheduled in the future (`at` rejects the past). This catches
  bugs where a phone "remembers" a time that has already gone.
