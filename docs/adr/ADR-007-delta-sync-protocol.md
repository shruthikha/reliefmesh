# ADR-007: Delta sync protocol as a sans-I/O state machine

Status: Accepted (2026-12-20). Updated by ADR-021: Hello also lists the
edits a phone holds beyond its summary ("dots"), so a resumed sync no longer
resends what already arrived.

## Context

When two phones meet they may be in range for seconds. They must exchange only
what the other is missing (design rule 3), SOS first, in messages of at most
32 KB, without losing records when the link drops. The engine has no I/O
(rule 5) and the simulator must be deterministic (rule 7).

## Options

1. **Sans-I/O state machine**: `SyncSession.onMessage(bytes)` reacts to each
   message and replies through a `Transport`; it never blocks.
2. Kotlin coroutines (`suspend fun sync()`), reading like the conversation.
3. Blocking calls on real threads.

## Decision

Option 1. `Transport` is just `send(bytes)`; the link owner feeds incoming
messages to `SyncSession`. Both sides run the same conversation:

    Hello(summary) -> Records(...)* (SOS first, then by id, <= 32 KB each) -> Done

A `Replica` holds one phone's records, clock and **summary** version vector.

The summary promise: for every phone w, every edit by w up to summary[w] is in
the store, or was replaced by a newer edit that is. It is kept by:

- local edits adding only this phone's own entry (`writeLocal`);
- merging the peer's Hello summary **only when its Done arrives** and no record
  was rejected. A dropped link keeps the records received but leaves the
  summary unchanged, so the next sync resends the rest.

Received records advance the local HLC (`receive`) so later local edits are
newer; records from a clock more than the drift limit ahead are rejected.

## Consequences

- Deterministic: tests and the simulator choose exactly when each message arrives.
- Verified: a random 3-phone test with dropped syncs converges with no record
  lost or invented; adopting the summary at Hello instead of Done loses records
  (caught by that test).
- Messages are not acknowledged one by one: a link that drops near the end of a
  large sync resends everything from that sync next time. Acceptable for
  records under 1 KB; revisit with simulator measurements in Phase 2.
- Any rejected record blocks the summary update for that sync, so one bad record
  causes repeated resends from that peer. Signatures (step 1.8) add more reasons
  to reject; the simulator should measure how often this happens.
- Records are sent as encoded bytes inside messages, so signatures can cover
  the exact bytes later.
