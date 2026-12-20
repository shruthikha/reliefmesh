# ADR-005: Record types and Protobuf encoding

Status: Accepted (2026-12-20)

## Context

Phones share three kinds of record: rescue requests (SOS), missing persons and
resource points. Each must be a CRDT (design rule 1), be sent SOS-first
(rule 3), and encode to under 1 KB. Step 1.8 will sign records, so the same
record must always encode to the same bytes.

## Options

Record shape:
1. **One Kotlin class per record type**, each field an LWW-register or OR-set.
2. One generic record holding maps of fields.
3. Generic core with typed views on top.

Byte format (all via kotlinx.serialization):
1. JSON: readable, 2-3x larger.
2. CBOR: compact, self-describing.
3. **Protocol Buffers**: smallest, numbered fields for adding fields across app versions.

## Decision

One class per type (`RescueRequest`, `MissingPerson`, `ResourcePoint`) behind a
`sealed interface Record` with `id`, `priority` and `mergeWith()`. Merge is
field by field. Encoded with Protobuf via `RecordCodec`.

- Record id = the HLC timestamp of creation (unique, deterministic, names the creator).
- Locations are whole micro-degrees with zigzag (`SIGNED`) encoding.
- `@ProtoNumber` field numbers and enum value order are permanent: never change,
  reuse or reorder them; only append.
- OR-sets encode through a surrogate in sorted order, and decoding re-checks
  every invariant, so bytes from other phones are never trusted as-is.

## Measured sizes (RecordSizeTest, 8-char phone ids)

| Case | Bytes |
|---|---|
| Typical RescueRequest / MissingPerson / ResourcePoint | 232 / 210 / 233 |
| MissingPerson with 60-char name and 280-char description | 512 |
| RescueRequest with fields edited by 5 different phones | 496 |
| Tombstone cost | ~21 B each; a typical SOS passes 1 KB after **40** add/remove cycles |

## Consequences

- Every field carries its own HLC timestamp (~20 B), so timestamps are about
  half of a typical record. Phone ids must stay short (8 chars here); a 44-char
  public key as node id would roughly double record size.
- 40 add/remove cycles is comfortable for real use; tombstones stay (ADR-004).
  Revisit ORSWOT if the simulator shows records near the limit.
- A forgotten field in one type's `merge()` is a likely bug with this shape; the
  per-type law tests catch it (verified by planting one).
- Text length is not yet limited in code; the app (Phase 3) must cap input.
