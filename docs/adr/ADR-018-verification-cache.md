# ADR-018: Remember verified records in the simulator

Status: Accepted (2026-12-24)

## Context

The step 2.7 benchmarks were too slow to run at 500 to 1,000 phones. A
250-phone run took 115 s; a profile put about 75% of the time in Ed25519
arithmetic, i.e. checking signatures.

The same few hundred records were checked thousands of times: once on every
phone they reached, and again on every resync. The worker pool (ADR-014)
helped little here, because a resync usually carries only 1-3 records, too
few to share across threads. ADR-014 had already named the fix and left it
for later: a shared cache of verified records.

## Options

1. **Remember records that verified, in the simulator only.** The engine gets
   a small `RecordVerifier` hook; phones keep checking every signature.
2. **Fewer or smaller runs.** No code change, but no 500 or 1,000-phone
   results within an hour, and those are the target sizes.
3. **A faster signature library.** Helps phones too, but adds a dependency
   and keeps the repeated work; the cache removes it.

## Decision

Option 1.

- Engine: `RecordVerifier` decides whether a received record's signatures
  check out. `Replica` takes one; the default, `RecordVerifier.DIRECT`, checks
  every signature every time, as before. Nothing in the engine caches.
- Simulator: `VerifiedRecordCache` remembers the exact bytes of records that
  verified. On a hit it still requires the phone to know every signer's key.
  Only "valid" is remembered; forged or junk records are checked every time.
  It is thread-safe, because worker threads check records in parallel.
- `Bench.run` uses a fresh cache per run, so runs stay independent.

Why the answer is the same: whether a record's signatures check out depends
only on its exact bytes and its signers' public keys. A phone id is derived
from its key (ADR-008), so every phone that knows a signer's id knows the same
key. A remembered "valid" is what any phone holding those keys would compute,
and a phone missing a key still gets "invalid". The simulator does not model
phone CPU time, so virtual time does not change either.

## Consequences

- A test runs the same failing scenario with `DIRECT` and with the cache and
  gets byte-identical CSV. Unit tests: a phone without the signer's key still
  gets "invalid" after the record was cached; forged bytes are never cached.
- The 250-phone run went from 115 s to 42 s. Together with the narrower resync
  fallback (ADR-015 update) and skipping Hello and Done in the metrics
  observer, the cost moved to decoding Hello summaries (kotlinx ProtoBuf,
  one element at a time).
- Next cost to cut, if needed for the step 2.8 gate: Hello summaries grow with
  the number of writers. A packed encoding would decode much faster. That
  changes the wire format, so it gets its own ADR.
- Phones must never use the cache. It is in the simulator module, which the
  Android app does not depend on.
