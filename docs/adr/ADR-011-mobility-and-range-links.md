# ADR-011: Mobility as scheduled ticks, with links decided by distance

Status: Accepted (2026-12-20). Updated by ADR-017: the random walk barely moves
phones (distance grows with the square root of time), so benchmarks use random
waypoint instead. The walk stays the default for tests.

## Context

Step 2.3 needs phones that move in a zone, so that which phones can sync
depends on where they are. Links must start when phones come into range and
end when they separate. Repeated contact is what makes the phones converge
(ADR-010). The run must stay deterministic (design rule 7).

## Options

1. **Scheduled ticks**: every second, the scheduler moves every phone one step,
   then checks every pair.
2. **Movement events per phone**: each phone schedules its own next move. More
   precise, but every link check then needs its own event, and the event count
   grows with the number of phones and pairs.
3. **Continuous geometry**: compute each contact's start and end times in
   advance. Exact, but much harder to read and to combine with random walks.

## Decision

Option 1.

- `Zone` is a rectangle in metres. Walls reflect: a phone that would leave
  bounces back in (`Zone.reflect`, which folds any coordinate, however far out).
- `Walker` is a seeded random walk: each step, a random heading and a speed that
  is fixed per phone.
- Each phone has its own `Random`, seeded from the run seed and its number, so
  one phone's walk does not depend on another's draws.
- `Mobility` runs one tick per `stepMillis` (default 1 s). A tick moves every
  phone, then updates links for each pair `i < j` in index order.
- A pair within `radioRangeMeters` (inclusive) gets an open link. If it has none,
  or its last link has closed, a new one starts. A pair that moves apart has its
  link closed, which drops in-flight messages (ADR-010).
- Ties at the boundary are not special: the check is `distance² <= range²` at
  each tick.

## Consequences

- Deterministic: the same seed gives the same positions and link history
  (tested).
- A pair that comes back into range syncs again, so records written while apart
  arrive once the phones meet (tested).
- **Contacts are seen only at ticks.** A contact shorter than one step can be
  missed, and a link can outlive its phones' real separation by up to one step.
  The step is a parameter, so the simulator can measure this effect.
- **Cost is O(N²) per tick.** Timed in a test run: 500 phones, 10 simulated
  minutes, 889 ms on this machine. 1,000 phones costs about four times as
  much. A spatial grid would make this cheaper; that waits until the metrics in
  step 2.7 show it matters.
- Phone failures and link drops are not here yet (step 2.4). Links only
  disappear when phones move apart.
