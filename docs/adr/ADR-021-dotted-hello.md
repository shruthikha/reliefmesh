# ADR-021: Dots in Hello (dotted version vectors)

Status: Accepted (2026-12-24). Updates ADR-007 (the Hello message).

## Context

Sync on change (ADR-019) brought 500-phone convergence from 42.1 s to 9.9 s
(seed 1), but bytes rose from 231 MB to 1,027 MB, and 1,026,010 of the
1,088,597 records sent changed nothing at the receiver. At 1,000 phones bytes
rose from 1.15 GB to 4.31 GB, with 95% of records redundant.

A probe that looked at each redundant record when its sync started found that
93% of them were already held by the receiver at the moment it sent its
Hello. Only 7% were races: records that arrived from a third phone while the
sync was running.

The sender sent them because a Hello carries only the summary, and the
summary is a promise (ADR-007): "every edit by phone w up to summary[w] is
here". A phone may adopt a peer's summary only at Done, so a phone very often
holds records its summary does not promise:

- records from a sync that broke before Done (ADR-007 already noted that such a
  sync "resends everything from that sync next time");
- records from a sync that is still running, while a second link starts its
  own sync (ADR-019 makes this the normal case);
- records that came from a peer which itself held them unpromised. At Done the
  receiver adopts the peer's summary, and that summary does not cover them either.

The summary cannot describe these records: it holds one number per writer and
means "everything up to here". The phone can only say nothing about them, so
the peer sends them again.

## Options

1. **Dots: list the unpromised edits in Hello.** This is the "dotted version
   vector" idea: a summary plus a set of single events ("dots") beyond it.
   The sender skips a record if every edit in it is either promised or listed.
   This needs one new optional field and no new message.
2. **Two-round sync: send record ids and versions first, then only the records
   asked for.** This is exact, including for the races. But it costs an extra round trip
   per sync (about 20 ms per hop, on every hop) and a new message type, and it
   puts an id list the size of the store on the wire.
3. **Bloom filter of held edits in Hello.** This is compact, but a false positive
   means the sender skips a record the receiver does not hold. That loses data
   unless a later full sync repairs it, which breaks the "never lost" rule. It
   could be used only as a hint for ordering, not for skipping.

## Decision

Option 1.

**What a dot is.** A record's version holds, for each phone that wrote in it,
the timestamp of that phone's latest edit still in the record. An HLC
timestamp names exactly one edit to exactly one record. A phone's dots are the
version entries of the records it holds that its summary does not cover:
`Replica.dots()`. They are listed newest first and cached until the store or
the summary changes.

**The skip rule.** `missingFor(peerSummary, peerDots)` sends a record unless
every entry of its version is covered by the summary or appears in the dots.
Before ADR-021 the rule was "unless every entry is covered by the summary".

**Why skipping is safe.** Records travel and merge as whole states, never
field by field. So a copy that contains writer w's edit at t contains
everything w's own copy of that record contained when w made that edit. That
includes all of w's earlier edits to the record, or newer values that replaced
them. Take a record whose every entry (w, t) is promised or dotted at the
receiver. For each entry, the receiver's copy holds w's state of the record at
t. The record as sent is made only of those edits and older ones by the same
writers. So the receiver's copy already holds it: merging it would change
nothing.

**Dots are a hint, never a promise.** Nobody adopts a peer's dots, and dots
never move a summary. A dot (w, t) says something about one record only. It does
not say that w's other edits up to t are here. Reading it as a summary entry
would be wrong: that version of the code is one of the deliberate breaks
below, and the tests catch it.

### Wire format

`Hello` gains field 2, `dots`: a repeated `HlcTimestamp` message (fields 1 to 3:
wall millis, counter, node id), exactly as the summary's entries are encoded.
Field 1, the summary, is unchanged.

- **An old Hello still decodes.** An old Hello has no field 2. Protobuf decodes
  a missing repeated field as empty, and the field's default is an empty list.
  The receiver then sends exactly what it sent before ADR-021.
- **A Hello with no dots encodes to exactly the old bytes.** The ProtoBuf
  format does not write fields left at their default, so an empty dot list adds
  nothing.
- **An old phone reads a new Hello.** Protobuf skips fields it does not know,
  so an old decoder reads the summary and ignores the dots. It sends as before;
  the new phone merely gets no savings from it.

A mixed fleet (during an app update, Phase 3) still syncs correctly in every
pairing. Tests check all three points against a copy of the old message
class, byte for byte.

### Size limit

A Hello must fit one Nearby payload, 32 KB, like every message. Each dot costs
25 bytes, the same as a summary entry (26 when its HLC counter is 128 or more,
which happens only when many edits share one millisecond). `Hello.fitting(summary, dots)` keeps the
longest prefix of the dots (newest first) that fits:

| Summary | Hello without dots | Dots that fit in 32 KB |
|---|---|---|
| none | 11 B | 1,310 |
| 250 writers (the largest benchmark) | 6.3 KB | 1,060 |
| 1,000 writers | 25 KB | 310 |

**If there are too many dots to fit,** the oldest are left out. The peer
then sends those records again, exactly as it would have before ADR-021: more
bytes, nothing lost. Leaving dots out can only make the skip rule skip less.
Newest first is a guess that the newest unpromised edits are the ones
neighbours are most likely pushing right now. A test fills a phone with 2,000
held, unpromised records. The Hello keeps the 1,259 newest, stays under 32 KB,
the peer resends exactly the other 741, and both phones end equal.

**A limit this ADR does not fix:** the summary itself has no such cut-off. With
about 1,310 writers, the summary alone passes 32 KB, and a Hello with no dots
at all would be too big. That was already so before ADR-021. The benchmark has
at most 250 writers (1,000 phones, a quarter of them writing). A real
deployment with more writers would need the summary split or compressed. That
is left for Phase 3.

## Consequences

- Tests, written before the code:
  - `DottedHelloPropertyTest` runs 300 random histories in two worlds, one
    sending dots and one stripping them on the way. The histories mix SOS and
    normal records, edits, syncs cut after any message, and two syncs through
    one phone at the same time, stepped message by message. It checks:
    - each record skipped because of dots is already in the receiver's copy;
    - after every step, in both worlds, no summary promises a record its phone
      does not fully hold;
    - after final syncs, nothing is lost and all phones agree;
    - dots really skipped something (691 records, 11% fewer sent).
  - Deliberate breaks, each made on purpose, run, and then restored:
    - "Skip if any edit is in the dots" fails within 3 histories.
    - "Read a dot (w, t) as covering all of w's edits up to t" fails within 2
      histories. The end-to-end checks alone also catch it (promise broken at
      step 20, records lost). They catch it only because histories mix SOS and
      normal records: these travel in separate messages, so a cut can deliver a
      writer's newer record without its older one. With SOS records only, this
      break passed, so the test was changed.
  - `DottedHelloTest` covers the wire format both ways, the size limit (2,000
    held records; and 250 writers with 5,000 dots), a resumed sync that sends
    nothing twice, and the rule that dots never become part of the summary.
- The two worlds are not compared step by step. Dots send fewer messages, so
  "drop the link after k messages" falls at a different point of the protocol
  in each world. Phones then hold different records and later edits pick
  different targets.
- Hellos get bigger: 25 bytes per unpromised edit, on every sync. A redundant
  record costs about 1 KB, so a dot pays for itself when it saves one record
  per 40 Hellos. Whether it does depends on how many unpromised edits phones
  carry. The benchmark counts Hello and Done bytes separately (`control_bytes`)
  to show it.
- `dots()` walks the store once per change, and only when a Hello is sent.
- Races remain: records that reach the receiver from a third phone after it
  sent its Hello are still sent twice (7% of the redundant copies before this
  change).
