# ADR-004: OR-set with tombstones for collections

Status: Accepted (2026-12-20)

## Context

Records hold collections (a shelter's supply list, people at a location) that
phones add to and remove from while offline. Plain set union brings removed
elements back ("zombies"). Design rule 1 requires an OR-set for collections,
with the three merge laws proven by property tests.

## Options

1. **Classic OR-set with tombstones**: each add gets a unique tag; a remove
   records the tags it observed as tombstones. Merge = union adds, union tombstones.
2. **OR-set without tombstones (ORSWOT)**: a version-vector causal context
   replaces tombstones. Needs version vectors (step 1.6).
3. **LWW-element set**: per-element add/remove timestamps. Not add-wins; would
   break design rule 1.

## Decision

Option 1, add-wins semantics. Tags are HLC timestamps (ADR-002): unique per
write and deterministic, unlike random UUIDs (design rule 7).

Elements must be `Comparable`. The set is kept in canonical form: sorted, with
tombstoned tags removed from `adds` and no empty entries. So equal knowledge
means equal objects, and iteration order is the same on every phone.

A tag claimed by two different elements breaks "one timestamp = one write";
merge throws `DuplicateTagException` (handled with signatures in step 1.8).

## Consequences

- A concurrent add survives a remove that did not observe it.
- Tombstones are never deleted. Each is one HLC timestamp (~20-30 bytes
  serialized), so an item added and removed many times grows the record.
  Safe garbage collection needs to know every phone has seen the removal,
  which an offline mesh cannot know. Measure against the 1 KB record limit in
  step 1.5; if it matters, switch to option 2 after step 1.6.
- `build()` re-sorts and re-checks on every operation: O(n log n) per edit,
  fine for lists of tens of items.
