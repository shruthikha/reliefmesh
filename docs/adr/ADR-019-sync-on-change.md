# ADR-019: Sync on change (updates ADR-015)

Status: Accepted (2026-12-24)

## Context

Step 2.7 measured 500 phones converging 60.2 s after the last edit (median),
against a 30 s target. The step 2.8 diagnosis (`diagnose`, `ContactOracle`)
replayed each run's exact contacts against three references:

- **Contact limit**: a record spreads instantly along any path. No protocol can
  beat it, and none did (0 of about 700,000 deliveries).
- **Ideal push**: one latency plus one record's airtime per hop (about 30 ms).
- **Tick-paced**: one hop per mobility step, the pace ADR-015 allows.

Over the ten 500-phone runs (817 s of convergence time in all), phones out of
range of everyone accounted for 41%, groups cut off from the rest 12%, and the
protocol 46%. The protocol's share was almost exactly the tick pace: every run
was within 0.9 s of the tick-paced reference. Handshakes, queueing, bandwidth
and signatures together cost under a second.

Under ADR-015 a phone passes news on only at the next tick: a record waits up
to a second per hop, and the zone at 500 phones is 11 to 25 hops across. Worse,
a slow record misses short windows: in one run an ideal protocol would have
reached a phone at 12.1 s along a 24-hop chain, but at one hop per second the
chain broke first, and the phone then spent 199 s alone.

ADR-015 also showed a side effect under link breaks: SOS records go first, so
they are the ones that land before a break, unpromised. A neighbour with an
equal summary then waits for the 10 s fallback. With a 1 s fallback the SOS
penalty disappeared (10% breaks: SOS 4.5 s vs normal 3.3 s behind the tick
reference, then 2.9 s vs 3.2 s).

## Options

1. **Faster ticks.** Run the resync check every 100 ms. Simple, but it couples
   the protocol to a simulator detail, still waits per hop, and multiplies the
   work of the O(n^2) link scan by ten.
2. **Push records directly.** Send new records to each open peer without a
   Hello, based on its last known summary. Fewest bytes, but a new message type
   and new rules for what the peer's summary may then claim (ADR-007), which
   ADR-015 avoided for good reason.
3. **Sync on change.** When a phone learns something new, restart the normal
   Hello / Records / Done sync on its other open links at once. No new message;
   the protocol and its guarantees are unchanged; only *when* a sync starts
   changes.

## Decision

Option 3.

- `Replica.changeCount` counts how often the store gained something new: a new
  record or a newer edit. Copies do not count. The engine stays free of I/O; a
  link owner compares the count before and after each message. Android needs
  the same trigger, since it has no ticks.
- When phone p learns something (its own write, or a message over link L),
  each of p's other open links gets a follow-up. L itself does not: that peer
  already has it.
- News learned over a link is passed on once p's side of that sync is
  complete (it got Done and adopted the peer's summary), or when the link
  closes first. Passing it on as soon as the records arrived made p's next
  Hellos understate what it holds, and peers sent the records back: at 500
  phones (seed 1) that version sent 1,380,822 records, 1,318,135 of them
  redundant. Waiting for Done costs one more message per hop (about 20 ms);
  it cut records sent to 1,088,597 and convergence from 11.6 s to 9.9 s.
- **At most one sync in flight per link, plus one follow-up.** A finished link
  restarts now. A link still syncing restarts when it finishes, once, however
  much news arrived meanwhile. A sync takes tens of milliseconds, so a link
  restarts at most a few dozen times per second, and only while news flows.
- Restarts run as their own scheduler event at the current time, never inside
  the delivery that caused them: no link is re-entered, and events at the same
  time keep their scheduling order (design rule 7).
- ADR-015's tick rules stay as a safety net: summaries that differ at a tick
  still resync, and the fallback for unpromised records stays. A local write
  made directly on the replica (tests) still spreads by those rules.
- `Scenario.syncOnChange` (default on) turns it off. Off reproduces step 2.7
  exactly; a test checks one 2.7 run number by number.

## Consequences

- Tests: news crosses a five-phone chain before the next tick with sync on
  change, and only one hop per tick without it. Ten records written on a busy
  link cost exactly two follow-up syncs, and nothing is sent back over the link
  it came from.
- More syncs while news flows: each burst of news costs a Hello pair on every
  link it crosses. Hellos were already most of the bytes in step 2.7, so the
  1,000-phone cost is the thing to watch. Measured results: see below.
- It removes the protocol's own delay, not the contact limit: phones out of
  reach still wait to walk into range.
