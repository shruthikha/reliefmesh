# Benchmarks, step 2.8

The step 2.7 suite rerun after three protocol changes, compared with step 2.7
on the same scenarios and seeds:

- **Sync on change** ([ADR-019](../../adr/ADR-019-sync-on-change.md)): a phone
  passes news on as soon as the sync that brought it completes, instead of at
  the next 1 s tick.
- **Dots** ([ADR-021](../../adr/ADR-021-dotted-hello.md)): Hello lists edits a
  phone holds but cannot yet promise, so peers skip them.
- **Hello deltas** ([ADR-022](../../adr/ADR-022-hello-deltas.md)): after the
  first Hello of a contact, Hellos carry only what changed.

New measures ([ADR-020](../../adr/ADR-020-contact-limit-and-matched-pairs.md)):
the **contact limit** (the earliest every phone could have held every write,
given who was in radio range of whom; no protocol can beat it), **overhead**
(raw convergence minus the contact limit), **matched SOS pairs**, and
**edits** to existing records. Step 2.7's results stay in
[`docs/bench/`](../README.md), unchanged.

![Convergence before and after](convergence.png)
![Bytes and messages before and after](cost.png)

## Reproduce

```
./gradlew :simulator:run --args="bench --overwrite"   # 58 runs, about 3 h on 8 logical cores
python docs/bench/compare.py                          # these two charts; needs matplotlib
```

`bench` writes here (`docs/bench/2.8/`) by default, a row as soon as each run
finishes, and refuses to replace an existing `runs.csv` without `--overwrite`.
`runs.csv` and `spread.csv` depend only on the scenarios and seeds, never on
wall-clock time. This run was paused for about 13 hours in the middle (most
likely the machine sleeping) and then continued. The 21 rows written before
the pause are unchanged byte for byte, and a short separate restart gave the
same results for the runs it reached.

`cost.csv` holds wall-clock times. **One row is not valid:** `baseline,1000,2`
shows 49,445 s because the pause fell inside that run, and for a few minutes a
second benchmark shared the CPU. The other 57 runs took
9,995 s in all, against 2,151 s for the 38 runs of step 2.7. The simulator
itself got slower: failure runs take 27 s instead of 12 s (median), and a
500-phone workload run takes 500 s with sync on change against 150 s without.

## Scenario

Same as [step 2.7](../README.md#scenario): 100, 250, 500 (10 seeds) and 1,000
(3 seeds) phones, about 6 neighbours in 50 m radio range, random waypoint
movement, phones / 4 records written in the first 20 s, 20% SOS, 100 KB/s per
phone, 320 s per run. Failure runs: 250 phones, 10/20/30% link breaks,
outages until 80 s. Mobility depends only on the seed, so before and after met
exactly the same contacts.

New: a **workload** scenario at 500 phones (10 seeds) adds up to 62 edits to
existing records (57 to 62 happened: an edit needs a record written by then) and 25 matched pairs (one phone writes a normal record and then an SOS
in the same moment). It runs twice: with sync on change, and with it off
(ticks only) as a control. The control still has dots and Hello deltas, so it
is not step 2.7.

## Results

Convergence is the time from the last edit until every phone holds every
write. All times are in seconds. The "before" numbers are step 2.7's.

### Convergence

| Scenario | Runs | Median before → after | 95th pct | Max | Contact limit (median) | Overhead (median) | SOS t90 | Normal t90 |
|---|---|---|---|---|---|---|---|---|
| 100 phones | 5 | 12.2 → **3.5** | 52.7 → 46.4 | 59.1 → 51.2 | 3.1 | 0.4 | 8.9 → 0.6 | 8.7 → 0.5 |
| 250 phones | 5 | 20.5 → **1.1** | 84.1 → 79.9 | 99.6 → 99.0 | 0.0 | 0.9 | 13.6 → 0.8 | 13.4 → 0.8 |
| 500 phones | 10 | 60.2 → **50.6** | 166.6 → 105.7 | 215.4 → 106.6 | 48.2 | 0.6 | 18.5 → 1.1 | 19.3 → 1.1 |
| 1,000 phones | 3 | 98.2 → **29.8** | 205.2 → 130.0 | 217.1 → 141.1 | 29.0 | 1.9 | 25.3 → 1.5 | 27.1 → 1.6 |
| 250 phones, 10% breaks | 5 | 50.3 → **28.2** | 109.9 → 86.9 | 112.5 → 99.0 | 27.1 | 0.9 | 18.0 → 7.0 | 18.9 → 6.8 |
| 250 phones, 20% breaks | 5 | 86.1 → **56.3** | 143.7 → 90.5 | 148.3 → 99.0 | 27.1 | 18.2 | 28.7 → 18.1 | 31.9 → 20.5 |
| 250 phones, 30% breaks | 5 | 144.5 → **86.1** | 178.1 → 143.8 | 185.5 → 148.3 | 27.1 | 50.2 | 49.1 → 34.0 | 60.4 → 43.9 |

The 95th percentile uses linear interpolation, as in step 2.7. With 3 runs at
1,000 phones it is close to the maximum. The contact limit ignores
per-message link breaks, so in failure runs the cost of the breaks shows up
as overhead.

No run converged later than its step 2.7 twin. Several barely changed (for
example 500 phones seed 6: 106.9 → 106.6 s). In those, the contact limit set
the time, not the protocol.

### What the mesh sends

Medians, before → after. The ratio is the median of the per-seed ratios.

| Scenario | Bytes (MB) | Messages (thousands) | Records sent | Already held by the receiver |
|---|---|---|---|---|
| 100 phones | 6.1 → 7.3 (**1.14x**) | 23.3 → 58.8 (**2.41x**) | 4,306 → 6,767 (1.54x) | 41.9% → 61.7% |
| 250 phones | 46.7 → 41.2 (0.89x) | 90.3 → 273.7 (**2.96x**) | 28,684 → 36,518 (1.29x) | 46.2% → 57.8% |
| 500 phones | 221.5 → 171.4 (0.77x) | 249.6 → 1,008.8 (**4.00x**) | 141,221 → 152,493 (1.09x) | 55.7% → 59.0% |
| 1,000 phones | 1,094.4 → 662.7 (0.58x) | 697.6 → 3,224.3 (**4.43x**) | 756,164 → 602,827 (0.80x) | 66.3% → 58.2% |
| 250 phones, 10% breaks | 51.5 → 46.9 (0.92x) | 90.3 → 129.6 (1.44x) | 31,633 → 27,654 (0.87x) | 32.0% → 24.7% |
| 250 phones, 20% breaks | 66.7 → 56.1 (0.85x) | 102.5 → 113.2 (1.10x) | 44,952 → 31,306 (0.70x) | 29.5% → 13.4% |
| 250 phones, 30% breaks | 97.4 → 70.2 (0.73x) | 131.1 → 124.8 (0.95x) | 76,480 → 37,081 (0.48x) | 30.9% → 6.7% |

"Already held" is pooled over the runs of a row: records delivered that the
receiver already had, as a share of records sent. Hello and Done are about 40%
of the bytes at every size.

Step 2.7's "delta vs full-state" ratio is left out here. Its base (each side
sending its whole store at every sync) grows with the number of syncs, so the
ratio grew from 48x to 188x at 500 phones without anything getting better.
The column is still in `runs.csv` (`records_full_state`).

### Workload: edits and matched pairs (500 phones, 10 seeds)

| | Sync on change off (control) | Sync on change |
|---|---|---|
| Converged | 8 of 10 runs | 10 of 10 runs |
| Convergence median / 95th pct / max | 77.8 / 176.9 / 215.4 (8 runs) | 53.7 / 105.9 / 107.0 |
| Contact limit (median) | 50.1 | 50.1 |
| Per-delivery overhead, median / 95th pct | 11.8 / 21.8 | 0.75 / 1.36 |
| SOS t90 / normal t90 | 18.9 / 19.6 | 1.1 / 1.2 |
| Matched pairs: SOS first / tie / normal first | 100% / 0% / 0% | 100% / 0% / 0% |
| Median SOS lead within a pair | 0.075 | 0.108 |
| Bytes (MB, median) | 207.5 | 299.6 (**1.44x**) |
| Messages (thousands, median) | 272 | 1,482 (**5.47x**) |
| Records sent (median) | 187,246 | 280,162 (1.50x) |
| Writes undelivered at the end | 3 (phone, write) pairs in 2 runs | 0 |

249,499 pair deliveries over the 20 runs. In every one the SOS arrived first.

## Findings

Against the targets in CLAUDE.md:

- **No record lost or duplicated: met for the protocol under test.** All 48
  runs with sync on change converged. Across 308,780 injected failures (308,132
  link breaks and 648 outages), no write was undelivered at the end and none
  was duplicated. The metrics' own cross-check (`bookkeeping_errors`) was 0 in
  all 58 runs.
  - Two **control** runs (sync on change off, workload seeds 4 and 6) ended
    with writes undelivered: 3 (phone, write) pairs in all. A replay of both
    runs showed what happened. In each, one phone lacked one write (seed 4:
    one matched pair, normal and SOS; seed 6: the newer of two status edits,
    so the phone held the older one). 499 of 500 phones held the write. At one
    hop per second, the path to that phone broke before the write crossed it.
    After that, no neighbour of the phone ever held the write, and the phone
    spent the last 163 s (seed 4) and 126 s (seed 6) of the run alone. That is
    the missed-window failure ADR-019 describes for tick pacing. Replayed with
    Hello deltas off, the result is identical, so the deltas are not the cause.
    The writes were not destroyed: the run ended before the phone met a holder.
- **The target was changed after seeing these results.** CLAUDE.md now
  reads: "Overhead above the contact limit is under 2 s in most runs; the raw
  convergence time is always reported next to it." This wording was chosen
  after the data below was in, not before. The original target (raw
  convergence within 30 s) stays listed as not met. Against the new
  wording: overhead was under 2 s in 35 of the 48 runs with sync on change.
  That is 30 of 33 without injected failures, but only 5 of 15 with link
  breaks (4 of 5 at 10%, 1 of 5 at 20%, 0 of 5 at 30%). The contact limit
  ignores link breaks, so in those runs the overhead includes their cost.
- **500 phones converge within 30 s of the last edit: not met.** The median
  is 50.6 s (60.2 s before), and 3 of 10 runs make 30 s. The contact limit
  alone allows only 4 of 10 runs (median 48.2 s): in most runs some phones are
  out of everyone's reach for longer than 30 s, whatever the protocol does.
  The fourth run, seed 5, is the protocol's: its contact limit was 26.1 s, but
  it converged at 57.8 s (31.7 s overhead). 1,000 phones seed 1 has a similar
  outlier (38.1 s overhead). Neither has been diagnosed yet. In the other 11
  large baseline runs, overhead was under 2 s. Both outliers are listed in
  CLAUDE.md as open items.
- **SOS first: met in the matched pairs.** With an SOS and a normal record
  written at the same moment, the SOS arrived first at every phone that got
  both, in all 20 workload runs, with both protocols. The lead is small
  (about 0.1 s), because links are rarely congested at these record counts.
  The 5-hop test (ADR-013) checks the ordering itself.

## What got worse

- **Messages: 2.4x (100 phones) to 4.4x (1,000 phones) step 2.7**, and 5.5x
  the control in the workload. Every burst of news restarts a sync (Hello,
  records, Done) on every link it crosses. Each message is small (125 to 207
  bytes on average), so bytes went down while the count went up. Whether the
  count matters depends on the per-message cost of Nearby Connections, which
  only real phones can tell (Phase 3). This is accepted for now, as a known
  limitation. ADR-022 says "about 3 times"; at 500 and 1,000 phones it is 4.0
  to 4.4 times.
- **Bytes are not lower everywhere.** At 100 phones they are 1.14x step 2.7.
  In the workload, sync on change sends 1.44x the bytes of the control, and
  1.50x the records. Bytes are lower than step 2.7 at 250 phones and up (0.58
  to 0.89x) and in every failure scenario (0.73 to 0.92x).
- **More redundant records at 100 to 500 phones.** The share of delivered
  records the receiver already held rose from 42-56% to 58-62%, and records
  sent rose 1.09-1.54x. At 1,000 phones and under failures it fell.
- **Two protocol outliers** (above): 31.7 s and 38.1 s of overhead, not yet
  explained.
- **Simulator wall time** is 2.2x (failure runs) to 3.3x (workload) higher.
  The suite takes about 3 hours instead of 36 minutes.

## Limits of the scenario

Same as step 2.7: time is simulated, phone CPU time is not modelled, and
waypoint phones drift slightly towards the centre of the zone. The 1,000-phone
numbers rest on 3 seeds. The contact limit differs between the two workload
protocols in seed 6 (268.0 s vs 106.0 s). An edit is made by a random phone
that already holds the record, and who holds it depends on the protocol.
