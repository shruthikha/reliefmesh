# ADR-006: Version vectors computed from HLC timestamps

Status: Accepted (2026-12-20)

## Context

Delta sync (design rule 3) needs each phone to summarise what it has seen, so
a peer sends only what is missing. A version vector maps each *writer* phone to
its latest seen edit. Records also need a version, so a sender can tell which
records hold edits the peer lacks.

While designing this we found that `OrSet.remove()` left no timestamp: a
remove changed a record without any new edit mark, so no version could see it
and delta sync would never send it.

## Options

1. Integer counter per phone; each record stores a vector bumped on every edit.
2. HLC timestamp entries; each record stores a vector bumped on every edit.
3. **HLC timestamp entries, computed from the timestamps already in the record.**

## Decision

Option 3. `VersionVector` maps phone id -> latest `HlcTimestamp` (sorted,
immutable, a CRDT with merge = newest per phone). `Record.version` is computed
from every timestamp the record holds: its id, every LWW field, and its OR-sets'
tags, tombstones and per-phone latest removes.

To make removes visible, `OrSet.remove(element, clock)` now takes a clock and
the set keeps `removals: VersionVector` (each phone's latest remove).

Also fixed: `LwwRegister.set()` now stamps the edit with `clock.receive(old)`,
so an edit always gets a bigger timestamp than the value it replaces, even on a
phone whose clock had not yet seen that value.

## Consequences

- No edit can forget to update a version: every change creates a timestamp, and
  a remove without a clock no longer compiles.
- No stored version field. Cost: ~2 B per OR-set when empty, ~20 B per phone
  that removed something (measured: typical SOS 232 -> 234 B).
- A forgotten field in a record's `version` getter is the remaining risk;
  `RecordVersionTest` checks every edit of every type raises the editor's entry.
- A record's version can go *down* after a merge, when one phone's only edit is
  overwritten by another phone's newer edit. That is correct (the old edit is
  subsumed), but a phone's summary vector must be kept as a running merge of
  everything it received, not recomputed from current records (step 1.7).
- Version vectors carry the full timestamp incl. node id per entry (~20 B);
  fine for tens of writer phones per zone.
