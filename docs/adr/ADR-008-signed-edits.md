# ADR-008: Every edit is signed by the phone that made it

Status: Accepted (2026-12-20)

## Context

Design rule 4 says every record is signed with its creator's Ed25519 key.
Records change after creation, though. If only the creator signs, a malicious
phone can forge "status = RESOLVED" in someone else's name, which is the most
damaging attack in a disaster. So each edit has to be attributable.

## Options

1. Creator signs the header (id and type) only. Cheapest, but edits stay unsigned.
2. **Every write is signed by the phone whose timestamp it carries**, bound to
   the record type, record id, field number, kind of write, value and timestamp.
3. Signed snapshots of the whole record on every edit. Simple, but a record of
   several KB every time.

## Decision

Option 2. The user chose to keep signing every edit and raise the record target
from 1 KB to 2 KB (CLAUDE.md updated).

- A key pair per phone (`PhoneIdentity`, Ed25519 from the JDK). The phone id is
  the first 12 characters of the Base64 SHA-256 of its public key (`PhoneKey`).
- `LwwRegister` carries the signature of its write. `OrSet` carries one
  signature per live tag and a `Tombstone` (tag, removedAt, signature) per
  removed tag, so a remove is signed by the phone that made it.
- `RecordSigner` builds the exact claim that gets signed: a kind string, record
  type, record id, field number, value and timestamp, encoded with Protobuf.
  Binding all of these stops a signature from being moved to another record,
  field or value.
- Records are only stored once `verify()` passes: the header and every write
  must match the public key of the phone named in its timestamp. Keys travel
  with records in sync messages, and a key is filed under the id derived from
  itself, so it cannot be registered under someone else's id.
- Ed25519 is deterministic, so identical honest copies have identical bytes.

## Measured (RecordSizeTest)

| Case | Before (1.5 - 1.7) | Now |
|---|---|---|
| Typical SOS | 234 B | 741 B |
| Typical missing person | 210 B | 642 B |
| Typical resource point | 235 B | 742 B |
| Long-text person | 512 B | 945 B |
| SOS edited by 5 phones | 498 B | 1,449 B |
| Add/remove cycles before the 2 KB limit | 39 (1 KB limit) | 12 (~120 B per signed tombstone) |

## Consequences

- Forged edits, forged headers, moved signatures and replayed old copies are
  rejected. `RecordSignatureTest` plants each attack.
- Cost: about 500 bytes per typical record and about 120 bytes per tombstone.
  Tombstones now dominate growth. An SOS that is edited a lot can approach
  2 KB, so long-lived busy records need attention in Phase 2 measurements.
- Signing and verifying are slow in the property tests: the record law and
  signature suites take minutes. Speed will matter for the 1,000-phone simulator.
- The phone's private key is held only in memory for now. Secure storage
  (Android Keystore) comes with the Android app in Phase 3.
- Unsigned records from a copy() edit are caught at `writeLocal` and during sync.
