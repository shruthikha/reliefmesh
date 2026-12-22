# ADR-013: One priority send queue per phone, first in, first out per link

Status: Accepted (2026-12-21)

## Context

Design rule 6: all outgoing messages of a phone go through one shared priority
send queue. A phone has one radio but can have several links, and each link's
`SyncSession` produces messages in bursts (a 40 KB backlog the moment a peer
comes into range). Radio time is scarce and contacts are short, so the radio
should spend it on SOS records first (rule 3, and the target "SOS arrives
before normal messages queued at the same time, over 5 hops").

Until now each session handed its messages straight to its own link. SOS came
first only inside one sync's batch. A normal backlog for one peer could delay
an SOS for another, and links behaved as if each had its own radio.

One constraint is not negotiable: on one link, `Hello -> Records* -> Done` must
arrive in order. `Done` means "everything I promised has arrived" (ADR-007).
If it overtakes a Records message, the receiver adopts a summary it has not
earned and never asks for the missing records (ADR-012).

## Options

1. **Per-link lanes, most urgent head first.** One queue per phone holds one
   first-in-first-out lane per link. The radio takes the lane head with the
   most urgent priority (CONTROL, then SOS, then NORMAL); ties go to the older
   message.
2. **Two bands per phone.** All SOS messages before all normal ones, first in
   first out within a band. Simplest, but it reorders messages within a link:
   a link's SOS message can overtake its own Done, or Done can overtake records
   it vouches for.
3. **A priority queue per link, no shared sender.** Breaks rule 6, models one
   radio per link, and gives no priority between links.

## Decision

Option 1.

- `SendQueue` (engine) is the pure queue: no time, no threads, no I/O, so the
  Android app can use it too. Lanes are kept in a `LinkedHashMap` and every
  message gets a sequence number, so the order never depends on hashing.
- `Transport.send` now takes a `SendPriority`. Only the session knows which
  message carries SOS records. Hello and Done are `CONTROL`: tiny, and the peer
  is blocked until they arrive.
- **SOS and normal records never share a Records message.** The session starts
  a new message when the priority changes. Otherwise an SOS would ride in a
  32 KB message and wait for normal records to be transmitted along with it.
  Each Records message then has exactly one priority.
- `Radio` (simulator) is the single consumer. It sends one message at a time,
  busy for `size / Bandwidth`, then hands the message to its link (latency,
  faults and the arrival-order clamp from ADR-010/012 are unchanged). The
  default bandwidth is unlimited, which keeps earlier timings, so only tests
  that care about the radio set a rate.
- Closing a link drops its queued messages from the radio (`SendQueue.dropLane`),
  so a dead link never blocks the radio.

## Consequences

- Tests: a hub with one radio delivers an SOS to Carol (about 3.4 s) before
  a normal backlog queued earlier for Bob is finished (about 8 s). Over a
  5-hop chain, the SOS reaches every hop before any normal record written at
  the same moment. A seeded property test checks that the queue keeps each
  lane in order, loses nothing and always picks the most urgent head.
- The tests catch what they are meant to. A plain first-in-first-out queue
  fails the hub test, and so do three queue tests. Letting SOS share messages
  with normal records again fails the 5-hop test (see below). Both
  injections were reverted.
- The 5-hop test alone does not need the shared queue. On a chain, each link
  already sends SOS first. Cross-link priority only matters when one radio
  serves several peers, and that is what the hub test covers.
- An SOS cannot overtake normal messages already queued **on its own link**.
  In practice a session queues its SOS messages first, so this only bites if
  an SOS is created in the middle of a long sync to the same peer. It then goes
  in the next sync. Fixing it would need the protocol to allow reordering
  within a link. That is not worth it now.
- NORMAL messages can starve while SOS or CONTROL messages keep coming. That is
  intended: SOS traffic is small and must win. Revisit with aging if the
  simulator shows normal records stuck.
- On Android, link threads add to the queue and one sender thread polls it.
  `SendQueue` is not thread-safe, so Phase 3 must guard it with a lock, or the
  sender must wait on a condition when the queue is empty.
- `SimLink.isFinished` was added so tests (and later metrics) can tell when a
  sync is over while the link stays open.
