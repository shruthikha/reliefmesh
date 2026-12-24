# Benchmarks

Simulated runs of the ReliefMesh sync protocol: phones that walk around a
zone and sync phone to phone, with no internet. How the numbers are collected
and what each one means: [ADR-016](../adr/ADR-016-metrics-and-benchmarks.md).

![How fast a record spreads](spread.png)
![Time until every phone agrees](scale.png)

## Reproduce

```
./gradlew :simulator:run --args="bench"    # 38 runs, 36 min on 8 logical cores
python docs/bench/plot.py                  # needs matplotlib
```

`runs.csv` and `spread.csv` depend only on the scenarios and seeds: any
machine and any thread count gives the same bytes. `cost.csv` holds the
wall-clock time of each run, which does not. `--quick` runs a small version
for checks.

## Scenario

| Setting | Value |
|---|---|
| Phones | 100, 250, 500 (10 seeds), 1,000 (3 seeds); 5 seeds otherwise |
| Density | about 6 neighbours within 50 m radio range, at every size (zone grows with phones) |
| Movement | random waypoint, 0.5-1.5 m/s, pauses up to 30 s ([ADR-017](../adr/ADR-017-random-waypoint-mobility.md)) |
| Records | phones / 4, written by random phones in the first 20 s; 20% are SOS |
| Radio | 100 KB/s per phone, 20 ms latency |
| Failures (250 phones) | link breaks before 10%, 20% or 30% of messages; outages 0.2% per phone per second, 5-30 s; all failures stop at 80 s |
| Run length | 320 s of simulated time |

## Results

Convergence is the time from the last edit until every phone holds every record.

| Scenario | Runs | Convergence median | 95th pct | Max | SOS t90 | Normal t90 | Delta vs full-state records |
|---|---|---|---|---|---|---|---|
| 100 phones | 5 | 12.2 s | 52.7 s | 59.1 s | 8.9 s | 8.7 s | 38.7x fewer |
| 250 phones | 5 | 20.5 s | 84.1 s | 99.6 s | 13.6 s | 13.4 s | 49.4x fewer |
| 500 phones | 10 | 60.2 s | 166.6 s | 215.4 s | 18.5 s | 19.3 s | 48.0x fewer |
| 1,000 phones | 3 | 98.2 s | 205.2 s | 217.1 s | 25.3 s | 27.1 s | 43.9x fewer |
| 250 phones, 10% breaks | 5 | 50.3 s | 109.9 s | 112.5 s | 18.0 s | 18.9 s | 50.4x fewer |
| 250 phones, 20% breaks | 5 | 86.1 s | 143.7 s | 148.3 s | 28.7 s | 31.9 s | 45.2x fewer |
| 250 phones, 30% breaks | 5 | 144.5 s | 178.1 s | 185.5 s | 49.1 s | 60.4 s | 36.7x fewer |

t90: median over records of the time until 90% of phones held the record.
With 3 runs at 1,000 phones, the 95th percentile is close to the maximum.

## Findings

Against the targets in CLAUDE.md:

- **No record lost or duplicated: met.** Every one of the 38 runs converged.
  Across 286,501 injected failures (285,853 link breaks and 648 outages),
  0 records were missing at the end and 0 were duplicated. The target asks for
  10,000 failures. The metrics' own cross-check (`bookkeeping_errors`) was 0
  in every run.
- **500 phones converge within 30 s of the last edit: not met.** The median
  at 500 phones is 60 s and the 95th percentile is 167 s. The target holds
  for the median up to 250 phones. Most records spread fast (90% of phones in
  under 20 s at 500 phones); the time goes into the last few phones. A likely
  cause, not yet checked, is phones that start far from everyone and have to
  walk into range. Step 2.8 should measure this before changing anything.
- **SOS first: small effect without congestion, larger under failures.** At
  500 phones an SOS reaches 90% of phones 0.8 s sooner than a normal record.
  With 30% link breaks it is 11.3 s sooner. SOS was faster in 30 of 38 runs.
  The priority queue only matters when there is a queue: at 100 KB/s and these
  record counts, links are rarely busy. The 5-hop test (ADR-013) shows the
  ordering itself.
- **Delta sync: 37-50x fewer records sent** than sending each side's whole
  store at every sync.

Also worth knowing:

- **Many deliveries are redundant**: 42-66% of records delivered were already
  held by the receiver, rising with size. A likely cause is a phone syncing
  with several neighbours at once and getting the same new record from each.
- **Hello summaries dominate the bytes**: about 1.1 GB per 1,000-phone run,
  because every Hello carries an entry per writer and phones resync often
  while records spread. A packed summary encoding is the next step if this
  matters ([ADR-018](../adr/ADR-018-verification-cache.md)).
- **Limits of the scenario**: records are created, never edited; waypoint
  phones drift slightly towards the centre of the zone over a run; time is
  simulated, and phone CPU time is not modelled.
