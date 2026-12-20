# ADR-003: LWW-register for single-value fields

Status: Accepted (2026-12-20)

## Context

Records such as a missing person have single-value fields (status, name,
location) that phones edit while offline. Copies must merge to the same value
on every phone, in any order, any number of times (design rule 1).

## Options

1. **Immutable data class** `LwwRegister<T>(value, timestamp)`; `merge()` returns
   a new register.
2. **Mutable class** that merges in place.
3. **Option 1 plus a shared `Crdt<T>` interface** and a reusable law-test helper.

## Decision

Option 1. One register per field, not per record, so concurrent edits to
*different* fields of the same record both survive. Merge keeps the write with
the bigger HLC timestamp (ADR-002).

Two registers with equal timestamps but different values break the invariant
"one timestamp = one write". merge() throws `ConflictingWriteException` instead
of silently picking one, because silently picking would break commutativity
and hide a bug or a forged record (to be handled with signatures in step 1.8).

The three laws are checked with Kotest property tests, using timestamps drawn
from small ranges so ties on wall time and counter are tested often.

## Consequences

- Concurrent edits to the *same* field: one is silently lost. Acceptable for
  status-like fields; collections use an OR-set instead (step 1.4).
- No shared `Crdt` interface yet: each CRDT gets its own law tests. If the
  duplication grows (OR-set, records), revisit option 3.
- Every edit allocates a small new object; negligible at our record sizes.
