# ADR-010: Simulated phones and links

Status: Accepted (2026-12-20)

## Context

Phase 2 needs virtual phones that sync with each other over links with latency,
driven by the discrete-event scheduler (ADR-009). The engine's `SyncSession`
(ADR-007) is a sans-I/O state machine: it hands bytes to a `Transport` and
accepts bytes through `onMessage`. The simulator must supply the `Transport`
and decide when each message arrives, and must do it deterministically (design
rule 7).

## Options

1. **Scheduled delivery**: `send` schedules `onMessage` on the receiving session
   at `now + latency`, through the scheduler.
2. **Synchronous delivery**: `send` calls `onMessage` at once. Simple, but every
   sync finishes in zero virtual time, so latency, link drops and mobility
   cannot be modelled.
3. **One thread per link**: each link blocks on a queue. Realistic, but not
   reproducible (design rule 7).

## Decision

Option 1.

- `SimPhone` wraps one `Replica`. Its key comes from its number, and its clock
  is the scheduler's `VirtualClock`.
- `SimLink` owns two `SyncSession`s and carries each message through
  `Scheduler.at`. Latency comes from a `Latency` the caller supplies, which
  keeps the randomness seeded.
- **FIFO per direction.** `Transport` promises in-order delivery, but latency may
  vary per message. Each direction remembers its last arrival time, and a new
  message never arrives earlier. Ties then fall back to scheduling order (ADR-009).
- **Close drops in-flight messages.** A closed link discards any message that
  would arrive after it closed. A session that breaks the protocol
  (`SyncProtocolException`) closes its link, as a real connection would.

## Consequences

- Reproducible: the same seed gives the same event trace (tested).
- The FIFO rule is tested: removing the clamp makes the ordering test fail.
- **One meeting per pair is not enough.** In a 4-phone test, each pair met once.
  A record that reached a phone only after that phone's last meeting never got
  there, so the phones did not converge. Convergence needs repeated contact,
  as the Phase 1 gate test (`repeat(2)`) already shows. Mobility (step 2.3)
  will provide repeated contact; the convergence target in step 2.8 is measured
  on that basis.
- Links are one-shot here. Step 2.3 decides which links exist from distance,
  and step 2.4 adds seeded drops and outages.
- No worker pool yet (step 2.6). Engine merges run on the scheduler's one thread.
