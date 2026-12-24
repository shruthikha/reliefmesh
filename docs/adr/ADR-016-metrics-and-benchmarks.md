# ADR-016: Metrics through passive link hooks; CSV first, charts after

Status: Accepted (2026-12-24). Updated by ADR-020: every run also reports the
contact limit and the overhead, SOS priority is measured with matched pairs,
the workload includes edits, and CSV rows are written as each run finishes.

## Context

Step 2.7 must measure the targets in CLAUDE.md: convergence time after the
last edit, lost and duplicated records under failures, bytes sent and SOS
priority. The results go to `docs/bench/` as CSV, with two charts for a
general audience. Measuring must not change the run: the same seed must
still give the same output, byte for byte (design rule 7).

## Options

1. **Event hooks**: a passive observer is called where things happen
   (sync started, message sent, link broken, records delivered).
2. **Periodic snapshots**: copy every phone's record set every 250 ms.
3. **Full event log**, analysed offline in Python.

## Decision

Option 1, with plotting as a separate step.

- `LinkObserver` (simulator) has four hooks with empty defaults. `SimLink`
  calls them; `Mobility` passes the observer to every link. The engine is
  unchanged: the link decodes Records messages itself, only when an observer
  is attached, and only messages with SOS or NORMAL priority. Hello and Done
  are CONTROL and are never decoded for metrics.
- `MetricsRecorder` keeps one table: for each record written, when it first
  reached each phone. Convergence, spread curves, t90 and missing records all
  come from that table, and `summarize()` checks it against what each phone
  really holds (`bookkeeping_errors` must be 0).
- Definitions:
  - **converged**: the time the last phone got its last record.
  - **missing at end**: (phone, record) pairs still missing when the run ends.
    Runs end long after failures stop, so a missing pair means a lost record.
  - **duplicated**: the same id held twice, or a record nobody wrote.
  - **full-state records**: what sending each side's whole store at every
    sync would have cost, against **records sent** by delta sync.
  - **failures**: link breaks plus phone outages injected.
- `Bench` defines the scenarios. Density is the same at every size (about 6
  neighbours within 50 m), so the scale chart shows size, not crowding.
  Phones move by random waypoint (ADR-017).
- Output: `runs.csv` (one row per run) and `spread.csv` (coverage over time)
  depend only on scenario and seed, so they are identical on every machine and
  with any thread count. `cost.csv` holds wall-clock times, which are not.
  Numbers always use a dot as the decimal point, whatever the machine's language.
- `docs/bench/plot.py` (matplotlib) draws `spread.png` and `scale.png` from
  the CSVs: one message per chart, a labelled target line, lines named at their
  ends, a 10th-90th percentile band, and a caption sentence.

## Consequences

- Tests: the same scenario gives the same CSV with 1 thread or 4, and with or
  without the verification cache (ADR-018). Watching a run does not change its
  event trace. The arrival table agrees with every phone's store. One sync is
  counted exactly: 6 messages, 4 records, converged at 20 ms.
- The first runs exposed two simulator problems before any number was
  published: links that stayed in range never resynced (ADR-015), and the
  random walk barely moved phones (ADR-017).
- The full suite is slow: over an hour on 8 threads. Most of the time now goes
  to decoding Hello summaries; see ADR-018 for the next step.
- Not measured yet: edits to existing records. The scenarios create records
  only, so "agree" means "hold the same records". Step 2.8 should add edits.
