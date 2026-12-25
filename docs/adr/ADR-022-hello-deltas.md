# ADR-022: Hello deltas within a contact

Status: Accepted (2026-12-24). Updates ADR-007 and ADR-021 (the Hello message).

## Context

With sync on change (ADR-019) and dots (ADR-021), records sent are back at
the step 2.7 level, but bytes are 2 to 2.5 times higher. Hello and Done make
up 83% of the bytes. A temporary probe in the three comparison runs (500
phones seeds 1 and 2, 1,000 phones seed 1) found:

- 94 to 95% of syncs are follow-ups: a new sync between two phones that are
  still in range and have already synced.
- A follow-up Hello repeats the previous Hello almost entirely. The median
  share of summary entries and dots that changed was 2.8 to 3.2% (p90 12 to
  13%). An average follow-up Hello carries 54 to 97 summary entries, and only
  1% of them changed.
- Re-encoding each follow-up Hello with only what changed (and 2 bytes for a
  flag) turns 430 MB into 17 MB at 500 phones, and 1,745 MB into 63 MB at
  1,000. Estimated totals: 171, 168 and 633 MB, against 231, 219 and 1,147 MB
  in step 2.7.
- Only 1 to 2% of first syncs were between phones that had met before, so
  remembering anything across contacts would save almost nothing.

## Options

1. **Full Hello every time** (now). Simple, and 83% of the bytes.
2. **Hello deltas within a contact.** The first Hello of a contact is full.
   Later ones send only what changed since a Hello the peer is known to have
   applied.
3. **Deltas across contacts, by peer id.** This saves 1 to 2% more. But it
   needs state for every phone ever met, and a mistake there would mix up two
   different contacts, which is the one thing this design must never do (see
   Safety).

## Decision

Option 2.

**A contact** is one stretch of time in which two phones stay connected: in
the simulator, from the sync that opens a link until the link closes or
breaks. Each phone keeps one `Contact` object per contact. A new contact
always starts with a new, empty `Contact`, so its first Hello is full. A
`Contact` is never reused, merged or looked up by peer id.

**Sequence numbers.** Each Hello a phone sends on a contact gets the next
sequence number `seq` (1, 2, 3, ...). A delta Hello also names its `base`: the
sequence number of the earlier Hello it builds on. A full Hello has base 0.

**What the sender knows.** The peer sends Done only after it has applied this
phone's Hello for that sync. So when Done arrives, the sender marks that Hello
as applied by the peer. The next Hello on the contact is a delta against the
latest Hello so marked. If none is marked, or the peer's Hellos showed it does
not understand deltas (`seq` 0, a phone from before this ADR), the Hello is
full.

**The delta.** It is built against the base: the summary entries that differ
from the base, the dots not in the base, and the base's dots that are gone.
Dots now covered by the summary are dropped by both sides, so they need not
be listed as gone. A delta that would not fit in 32 KB, or would be no smaller
than the full Hello, is sent as a full Hello.

**Applying it.** The receiver keeps the latest Hello it applied from the peer
on this contact, rebuilt in full. A delta applies only if its base is exactly
that Hello's seq. The result is: summary = base summary merged with the
changed entries; dots = (base dots + new dots - gone dots), minus any the
summary covers. That is exactly the sender's full summary and dots for this
Hello, the same as a full Hello without the 32 KB cut.

**When a delta cannot be applied** (its base is not the Hello the receiver
holds: a Hello missed, out of order, or a Done that never arrived), the
receiver never guesses. It sends a new message, `NeedFullHello`, and waits.
The sender answers with a full Hello carrying the same seq and **the same
summary and dots as the delta it replaces**: the state at the start of this
sync, not its current state. This matters. The peer's records and Done were
already sent against the original Hello, and the peer will adopt this
summary at Done. A newer summary could promise records the peer never
received. Meanwhile the receiver accepts the peer's records, and it may get
the peer's Done before the full Hello. It adopts the summary only once the
full Hello arrives.

**Safety, and what the seq is for.** Summaries only grow, and a dot is
evidence of an edit the phone held. So even a delta applied to the wrong
earlier Hello *of the same phone on the same contact* errs only one way. It
claims less than the truth (a smaller summary, fewer dots), so the peer
sends more, or it lists an old dot that is still a valid hint. The real
danger is mixing contacts: a delta applied to another phone's Hello could
claim edits the sender never had, and records would be skipped and lost.
That is why a contact never outlives its connection, and why nothing is kept
by peer id.

The seq makes the result *exact*: a delta gives the same summary and dots as
a full Hello, never less. The tests check both properties.

**Rule for link owners.** Start a new sync on a contact only once the
previous one finished, or once none of its messages can still arrive. If that
cannot be told, end the contact. The tests also run histories that break
this rule. Hellos get dropped, swapped and delivered late into the next sync,
and protocol errors then end the contact. Nothing is lost.

**An assumption this ADR does not change.** Within one sync, messages must
arrive in order and without gaps, or not at all (the Transport contract,
ADR-007). The end-to-end test, when its faults could hit any message, found
a loss. A Records message was dropped, Done still arrived, and the phone
adopted a summary promising records it never got. The same history fails
with deltas switched off, so the problem is not the deltas. Nearby
Connections delivers a connection's byte payloads in order or disconnects,
and the simulator drops everything on the way when a link breaks. So the
test's faults now target Hellos and NeedFullHello only. Android must keep
this guarantee: a link that cannot must end the sync (Phase 3).

### Wire format

`Hello` gains three optional fields; `NeedFullHello` is a new message.

| Field | Meaning | Default |
|---|---|---|
| 3 `seq` | this Hello's number in the contact | 0: no contact, or an old phone |
| 4 `base` | seq of the Hello this delta builds on | 0: a full Hello |
| 5 `gone` | dots of the base that are no longer dots | none |

In a delta, fields 1 and 2 hold only the changed summary entries and the new
dots.

- An old phone never sends `seq`, so a new phone never sends it a delta, nor
  a `NeedFullHello`. It reads the new phone's full Hellos and skips fields 3
  to 5. The pair syncs exactly as before this ADR.
- A `SyncSession` without a `Contact` (engine tests, tools) sends seq 0 and
  encodes the same bytes as before this ADR. Given a delta, it asks for a
  full Hello.

## Consequences

- Tests, written before the code:
  - A focused property test on `Contact`. A sender's summary and dots change
    at random, and its Hellos reach the receiver dropped, reordered or
    duplicated, with acks for any Hello, including ones never applied. Each
    Hello the receiver applies must equal the sender's state when it was
    made. Every other Hello must be refused.
  - An end-to-end property test. Random histories keep contacts open across
    several syncs. They cut syncs at any message, drop or swap messages, and
    break links mid-sync. Checked:
    - after every step, no summary promises a record its phone does not fully
      hold;
    - every Hello applied equals the sender's full state at that sync;
    - after final syncs on new contacts, nothing is lost and all phones agree.
  - `HelloDeltaTest` builds the one timeline where the resent full Hello
    matters, step by step. A's delta is refused. A sends its records and Done.
    A then learns a record from a third phone, and its summary now covers it.
    Only after that does A answer the request for the full Hello. B must not
    end up promising the new record.
  - Deliberate breaks, each made on purpose, run, and then restored:
    - "Ignore the seq: rebuild a delta on whatever Hello is held" fails
      `ContactPropertyTest` within 3 histories: a Hello is rebuilt wrongly.
      The end-to-end test does not catch this break as a wrong result. It
      fails only on its guard, because no full Hello was ever asked for. As
      the safety argument predicts, a wrong base from the same sender only
      makes a Hello claim less, so no promise broke and nothing was lost.
    - "Answer NeedFullHello with the current state" passed both random
      tests: it needs the four steps above in that exact order. The
      targeted test then fails it ("B promises a record it does not hold").
      Random histories are not enough for this rule, and that is why the
      targeted test exists.
- Each Hello carries 2 to 3 more bytes (the seq), and a phone keeps two Hello
  states per open contact (a few KB).
- Message count does not change. Measured over the full step 2.8 suite
  (median of per-seed ratios, [docs/bench/2.8](../bench/2.8/README.md)),
  messages are 2.4 times step 2.7 at 100 phones, 4.0 times at 500 and 4.4
  times at 1,000. Option 2 of the earlier analysis (a short pause before
  passing news on) would address that, and is left for real-phone
  measurements in Phase 3.
