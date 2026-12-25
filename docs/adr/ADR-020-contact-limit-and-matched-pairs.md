# ADR-020: Report the contact limit next to raw convergence; matched SOS pairs; edits (updates ADR-016)

Status: Accepted (2026-12-24)

## Context

Step 2.7 reported one convergence number per run: when the last phone got its
last record, counted from the last edit. At 500 phones it was 60.2 s
(median), against a 30 s target. The step 2.8 diagnosis showed that number
mixes two things the protocol does not equally control:

- **Contacts.** Over the ten 500-phone runs, 53% of the convergence time was
  phones, or groups of phones, with no path to anyone holding the record.
  Even an ideal protocol would have a median of 48.2 s; only 4 of 10 runs
  could have made 30 s.
- **The protocol.** The other 46%: in step 2.7, one hop per tick (ADR-019).

Two other measures were weak:

- **SOS first.** "SOS t90 vs normal t90" compares different records written
  by different phones at different times. With 4 to 29 SOS records per run, it
  mostly measured where the SOS records happened to be written: the 6 baseline
  runs where SOS lost all lost by the same margin in a reference with no
  priorities at all. The target in CLAUDE.md is about SOS and normal messages
  queued *at the same time*.
- **Edits.** Only new records were written, so "agree" meant "hold the same
  records" (ADR-016 left this open).

And the CSVs were written only at the end, so an interrupted suite kept nothing.

## Options

1. **Keep the raw number only**, and explain it in prose. Honest, but the
   reader cannot tell protocol progress from luck in the contacts.
2. **Replace it with a protocol-only number** (actual minus best possible).
   Measures what the protocol controls, but hides what users would see.
3. **Both, side by side**: raw convergence, the contact limit, and the
   overhead (raw minus limit), in every run, every table and every chart.

## Decision

Option 3. The raw number stays first and visible everywhere.

- **Contact limit.** `ContactOracle` watches every benchmark run. 1 ms after
  each mobility step it reads positions and outages (it changes nothing; the
  CSVs are identical with and without it) and records which phones were
  connected. The contact limit of a write is when each phone could first have
  held it, spreading instantly along any path; no protocol can do better.
  The run's contact limit is when the last phone could have had the last write.
  It ignores per-message link breaks, so in failure runs the cost of breaks
  shows as overhead. New columns: `contact_limit_s`, `overhead_s` (both counted
  from the last edit, like `convergence_after_last_edit_s`), and the median and
  95th percentile of per-delivery overhead (`delivery_overhead_p50_s`, `_p95_s`).
- **Matched pairs.** A workload scenario has a phone write a normal record
  and then an SOS in one event (normal first, so the write order gives SOS no
  head start). For every pair and every other phone that got both, the SOS
  arrived first, at the same moment, or after: `sos_first_pct`, `tie_pct`,
  `normal_first_pct`, and the median lead `sos_lead_p50_s`. The old t90
  columns stay, counted over the mixed records only.
- **Edits.** A workload scenario also edits existing records: at a seeded
  time, a random record written by then, edited (its status) by a random phone
  that holds it. A phone holds a write once merging in the record as it was
  right after the write changes nothing in its copy: it has the write or a
  newer one that replaced it (last writer wins). Checking the version vector
  alone is wrong here: an edit replaced by a later one disappears from every
  version, and the run would never "converge". The same rule applies when a
  phone writes: an earlier edit that the phone's own newer edit replaces
  counts as arrived there at that moment, though it was never delivered.
  Until 2026-12-24 only deliveries were checked. A run where that happened
  reported a bookkeeping error and no convergence, though every phone held
  the same records (found by a 30-phone test run after ADR-022 changed its
  timing).
- **Same mixed records.** Mixed records, edits and pairs each draw from their
  own seeded random numbers, so adding edits or pairs leaves the mixed records,
  their writers and their times exactly as they were (test).
- **Suite.** The baseline and failure scenarios are exactly step 2.7's, so the
  before/after chart compares the same scenarios and seeds: before is the 2.7
  CSV (tick protocol), after is sync on change (ADR-019). The workload
  scenario (500 phones, edits and pairs) runs with both protocols.
- **Output.** Rows are written and flushed as each run finishes. Results go to
  `docs/bench/2.8/`; `bench` refuses to replace an existing `runs.csv` without
  `--overwrite`, so the step 2.7 results in `docs/bench/` stay as they were.

## Consequences

- Tests: every run's contact limit is at or before its raw convergence; no
  delivery in a real run beats its contact limit; an edit counts as arrived
  only when the edit has; on one link the SOS of a pair arrives first; edits
  and pairs leave the mixed records unchanged; the suite file grows by one row
  per finished run.
- The contact limit adds simulator work to every run: one snapshot of the
  contact graph per second (all pairs, like the mobility tick), and one flood
  per write when the run is summed up.
- The gate in CLAUDE.md still speaks of raw convergence. Whether it should
  name the overhead instead is the owner's decision; the numbers for both are
  in every row.
- Decided 2026-12-25, after the step 2.8 results were in: the target now
  reads "Overhead above the contact limit is under 2 s in most runs; the raw
  convergence time is always reported next to it." The raw 30 s target stays
  listed as not met ([docs/bench/2.8](../bench/2.8/README.md)).
