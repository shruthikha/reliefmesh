# ADR-012: Link breaks and phone outages, with seeded faults

Status: Accepted (2026-12-20)

## Context

Step 2.4 needs failures in the simulator: links that break partway through a
sync, and phones that go offline for a while. ADR-007 promises that a sync
cut short loses no records. The failures must be seeded, so the same seed
gives the same run (design rule 7).

## Options

1. **Drop single messages**: a message is lost, and later messages still arrive.
2. **Break the whole link**: the link closes, and anything in flight on it is lost.
3. **Phone outages by hand**: the test schedules each outage.

## Decision

Option 2 for links. `LinkFaults` decides, before each message is carried,
whether the link breaks. A break closes the link, and the message and anything
still in flight are lost (`SimLink`).

Option 1 would break the Transport contract. Messages must arrive complete and
in order, or not at all. If a `Records` message vanished while a later `Done`
arrived, the receiver would accept the `Done`, adopt the peer's summary and
never ask for the missing records. ADR-007 relies on `Done` meaning "everything
arrived", so a dropped message must take the whole link down with it.

For phones, `Mobility` switches each online phone off with a seeded chance per
step, for a seeded number of steps (`outageSteps`). An offline phone has no
usable links (`SimPhone.online`). Its records stay on the phone.

## Consequences

- A test runs a sync broken before each of its first 13 messages, then syncs
  cleanly. Every break point leaves both phones with every record.
- A mesh test with 20% link breaks, phone outages and records written during
  the run converges across three seeds once faults stop. Each seed checks that
  breaks and outages happened, so the test cannot pass by doing nothing.
- The tests catch the bug ADR-007 warns about. Injecting an early adoption of
  the peer's summary (at `Hello`, before the records arrive) makes the
  break-point test and the mesh test fail. The injection was reverted.
- A broken link reconnects at the next tick if the phones are still in range.
  Each retry restarts the sync, but records received before the break are kept,
  so each retry moves the phones closer to having everything.
- A phone that is offline keeps its records and rejoins the mesh when its outage
  ends. Records written during an outage spread afterwards.
- Not yet: priority send queue (2.5), and the dynamic SOS-first order under
  failures is untested here.
