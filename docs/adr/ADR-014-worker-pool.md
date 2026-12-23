# ADR-014: Worker pool as fork-join per Records message

Status: Accepted (2026-12-23)

## Context

Step 2.6: the simulator must use the machine's cores, or 500 to 1,000 phones
will be slow to simulate. The run must stay deterministic (design rule 7),
the store keeps one writer (rule 6), and the engine itself starts no threads
(CLAUDE.md).

Where the time goes: receiving a record means decoding it, checking every
signature in it (about 6-7 Ed25519 checks per record, ADR-008), merging it
and moving the clock. The checks dominate; a merge is a few comparisons.
Every record is checked again on every phone it reaches.

The danger: threads finish in an unpredictable order. Applying results as
they finish would let the store and the HLC see records in a different order
on each run.

## Options

1. **Fork-join per Records message, inside its event.** Split receiving into a
   pure check (decode + verify, writes nothing) and an apply step (merge, move
   the clock). Fork the checks of one message to the workers, wait for all of
   them, then apply the results on the event thread in message order.
2. **Batch every delivery due at the same virtual time**, across all phones,
   check them all in parallel, then run the events in order. More parallel
   work, but one event can change what a later one sees (keys learned, links
   closed), so it needs speculation and rollback.
3. **Asynchronous workers with simulated CPU time**: a check finishes as a
   later event. Models phone CPU delay, but changes protocol timing, and for
   real speed it still needs option 1 or 2 underneath.

## Decision

Option 1.

- Engine: `Workers` is a small interface: run tasks, return results in input
  order. `Workers.SEQUENTIAL` is the default. The engine never starts threads;
  whoever owns it supplies the workers.
- `Replica.receiveRemote` is now `check` (pure; only reads the key ring) plus
  `accept` (writes). `check` returns a `CheckedRecord`, which only the engine
  can construct, so `accept` can never be handed a record that skipped the
  signature check (rule 4).
- `SyncSession.onRecords` learns the message's keys first, then maps `check`
  over its records with the workers, then `accept`s the results in message
  order. Keys do not change during the checks, so each check sees exactly
  what it saw when records were received one by one.
- Simulator: `WorkerPool(threads)` is a fixed pool of daemon threads, shared
  by all phones and called only from the scheduler's thread. Each `SimPhone`
  takes a `Workers` (sequential by default). Virtual time does not move while
  an event waits for its checks: the pool makes the run faster on the wall
  clock and changes nothing in the simulated world.

## Consequences

- Measured on the owner's laptop (8 logical cores): 40 phones with 20 records
  each, moving for 120 simulated seconds. The sequential runs took 28.5-29.2 s
  (three runs, interleaved with the pool runs).

  | Threads | Time | Speed-up |
  |---|---|---|
  | 1 | 28.7 s | 1.0x |
  | 2 | 14.0 s | 2.0x |
  | 4 | 7.6 s | 3.8x |
  | 8 | 5.4 s | 5.3x |

  The scaling is close to linear, so the checks are the bottleneck and one
  message's records are enough work per fork. Option 2 is not needed for now.
  This was a one-off measurement; step 2.7 adds repeatable benchmarks.
- Tests: running the checks in 50 scrambled orders gives a byte-identical
  replica to running them one by one, including forged records, junk bytes,
  duplicates and an older copy arriving after a newer one. A mesh run with
  mobility, link breaks and outages gives the same event trace and the same
  final bytes on every phone with 1 thread and with 4.
- The CRDT laws already make the *final store* independent of apply order.
  The fixed order also keeps everything else identical: the HLC's state, and
  therefore the timestamps of later local edits.
- Repeat checks of the same record on different phones are still the biggest
  cost. A shared cache of verified records would cut it, at the price of
  phones no longer being independent in the simulation. Not done.
- `check` is only safe in parallel while nothing writes to the replica. On
  Android the same split applies: verify on a pool, apply on the single
  storage writer thread (rule 6).
