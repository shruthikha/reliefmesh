"""Draw the benchmark charts from runs.csv and spread.csv (ADR-016).

    python docs/bench/plot.py [--dir docs/bench] [--phones 500]

Writes spread.png (how fast a record spreads, SOS vs normal) and scale.png
(convergence time as the mesh grows). Only matplotlib is needed.
"""

import argparse
import csv
import os
import statistics
import textwrap

import matplotlib

matplotlib.use("Agg")
import matplotlib.pyplot as plt  # noqa: E402

# Reference palette, light mode (dataviz skill): slots 1 and 2 are validated as a pair.
SURFACE = "#ffffff"
TEXT = "#191919"
TEXT_SECONDARY = "#666666"
GRID = "#e6e6e6"
SOS = "#257de0"  # slot 1
NORMAL = "#f47230"  # slot 2
P50 = "#257de0"
P95 = "#f47230"
TARGET_S = 30.0


def read(path):
    with open(path, newline="", encoding="utf-8") as f:
        return list(csv.DictReader(f))


def percentile(values, q):
    """Linear-interpolated percentile, q in 0..100."""
    values = sorted(values)
    if len(values) == 1:
        return values[0]
    pos = (len(values) - 1) * q / 100.0
    low = int(pos)
    high = min(low + 1, len(values) - 1)
    return values[low] + (values[high] - values[low]) * (pos - low)


def style(ax, title, subtitle):
    fig = ax.figure
    fig.patch.set_facecolor(SURFACE)
    ax.set_facecolor(SURFACE)
    for side in ("top", "right"):
        ax.spines[side].set_visible(False)
    for side in ("left", "bottom"):
        ax.spines[side].set_color(GRID)
    ax.grid(True, color=GRID, linewidth=1, linestyle="-")
    ax.set_axisbelow(True)
    ax.tick_params(colors=TEXT_SECONDARY, labelsize=11, length=0)
    ax.xaxis.label.set_color(TEXT_SECONDARY)
    ax.yaxis.label.set_color(TEXT_SECONDARY)
    fig.text(0.06, 0.95, title, fontsize=17, fontweight="bold", color=TEXT, ha="left", va="top")
    fig.text(0.06, 0.885, textwrap.fill(subtitle, 88), fontsize=11.5, color=TEXT_SECONDARY,
             ha="left", va="top", linespacing=1.4)


def footnote(fig, text):
    fig.text(0.06, 0.025, textwrap.fill(text, 100), fontsize=10, color=TEXT_SECONDARY,
             ha="left", va="bottom", linespacing=1.4)


def end_labels(ax, ends, min_gap_pt=16):
    """Names each line at its end: a dot in the series color, the name in text ink.

    ends: list of (x, y, name, color). Labels whose ends sit close together are
    pushed apart vertically, so they never overlap.
    """
    fig = ax.figure
    fig.canvas.draw()  # transforms are final only after a draw
    min_gap_px = min_gap_pt * fig.dpi / 72
    to_px = ax.transData.transform
    placed = sorted(((to_px((x, y))[1], x, y, name, color) for x, y, name, color in ends))
    label_px = []
    for py, *_ in placed:
        label_px.append(max(py, label_px[-1] + min_gap_px) if label_px else py)
    # Centre the pushed group on the data, so labels do not all drift upwards.
    shift = (sum(p[0] for p in placed) - sum(label_px)) / len(placed)
    for (py, x, y, name, color), ly in zip(placed, label_px):
        ax.plot([x], [y], "o", color=color, markersize=8, markeredgecolor=SURFACE,
                markeredgewidth=2, zorder=5, clip_on=False)
        offset_pt = (ly + shift - py) * 72 / fig.dpi
        ax.annotate(name, (x, y), xytext=(10, offset_pt), textcoords="offset points", va="center",
                    fontsize=12, color=TEXT, fontweight="bold", annotation_clip=False)


def spread_chart(directory, phones, runs):
    rows = [r for r in read(os.path.join(directory, "spread.csv"))
            if r["scenario"] == "baseline" and int(r["phones"]) == phones]
    if not rows:
        raise SystemExit(f"spread.csv has no baseline rows for {phones} phones")
    seeds = sorted({r["seed"] for r in rows})

    fig, ax = plt.subplots(figsize=(8, 5), dpi=200)
    fig.subplots_adjust(left=0.1, right=0.8, top=0.78, bottom=0.2)
    t90 = {}
    ends = []
    for priority, color, name in (("sos", SOS, "SOS"), ("normal", NORMAL, "Normal")):
        curves = {}
        for r in rows:
            if r["priority"] == priority:
                curves.setdefault(float(r["t_s"]), []).append(float(r["coverage_pct"]))
        if not curves:
            continue
        ts = sorted(curves)
        median = [statistics.median(curves[t]) for t in ts]
        low = [percentile(curves[t], 10) for t in ts]
        high = [percentile(curves[t], 90) for t in ts]
        ax.fill_between(ts, low, high, color=color, alpha=0.10, linewidth=0)
        ax.plot(ts, median, color=color, linewidth=2, solid_capstyle="round", solid_joinstyle="round")
        ends.append((ts[-1], median[-1], name, color))
        key = "sos_t90_s" if priority == "sos" else "normal_t90_s"
        values = [float(r[key]) for r in runs if r[key]]
        if values:
            t90[name] = statistics.median(values)

    ax.set_xlim(0, max(float(r["t_s"]) for r in rows))
    ax.set_ylim(0, 102)
    end_labels(ax, ends)
    ax.axvline(TARGET_S, color=TEXT_SECONDARY, linewidth=1.5, linestyle=(0, (6, 4)), zorder=1)
    ax.annotate(f"Target {TARGET_S:.0f} s", (TARGET_S, 3), xytext=(6, 0), textcoords="offset points",
                fontsize=10.5, color=TEXT_SECONDARY)
    ax.set_xlabel("Seconds since the record was written", fontsize=11)
    ax.set_ylabel("Phones holding the record (%)", fontsize=11)

    if "SOS" in t90:
        title = f"An SOS reaches 90% of {phones:,} phones in {t90['SOS']:.1f} s"
    else:
        title = f"How fast a record spreads across {phones:,} phones"
    subtitle = "Phone-to-phone mesh, no internet."
    if "Normal" in t90:
        subtitle += f" Normal records: {t90['Normal']:.1f} s."
    subtitle += f" Median of {len(seeds)} seeded runs; band: 10th-90th percentile."
    style(ax, title, subtitle)
    footnote(fig, "ReliefMesh simulator. Phones walk at 0.5-1.5 m/s, about 6 neighbours each within 50 m radio range.")
    out = os.path.join(directory, "spread.png")
    fig.savefig(out, facecolor=SURFACE)
    plt.close(fig)
    return out


def scale_chart(directory, runs):
    baseline = [r for r in runs if r["scenario"] == "baseline"]
    sizes = sorted({int(r["phones"]) for r in baseline})
    points = {"p50": [], "p95": []}
    not_converged = 0
    for n in sizes:
        times = [float(r["convergence_after_last_edit_s"]) for r in baseline
                 if int(r["phones"]) == n and r["convergence_after_last_edit_s"]]
        not_converged += sum(1 for r in baseline if int(r["phones"]) == n and not r["convergence_after_last_edit_s"])
        if times:
            points["p50"].append((n, percentile(times, 50)))
            points["p95"].append((n, percentile(times, 95)))

    fig, ax = plt.subplots(figsize=(8, 5), dpi=200)
    fig.subplots_adjust(left=0.1, right=0.8, top=0.78, bottom=0.2)
    ends = []
    for key, color, name in (("p95", P95, "95th percentile"), ("p50", P50, "Median")):
        if not points[key]:
            continue
        xs, ys = zip(*points[key])
        ax.plot(xs, ys, color=color, linewidth=2, marker="o", markersize=8,
                markeredgecolor=SURFACE, markeredgewidth=2, solid_capstyle="round")
        ends.append((xs[-1], ys[-1], name, color))

    ax.axhline(TARGET_S, color=TEXT_SECONDARY, linewidth=1.5, linestyle=(0, (6, 4)), zorder=1)
    ax.annotate(f"Target {TARGET_S:.0f} s", (sizes[0], TARGET_S), xytext=(0, 6), textcoords="offset points",
                fontsize=10.5, color=TEXT_SECONDARY)
    top = max([TARGET_S] + [y for pts in points.values() for _, y in pts])
    ax.set_ylim(0, top * 1.15)
    ax.set_xticks(sizes)
    ax.set_xticklabels([f"{n:,}" for n in sizes])
    ax.set_xlabel("Phones in the mesh", fontsize=11)
    if ends:
        end_labels(ax, ends)
    ax.set_ylabel("Seconds after the last edit until all agree", fontsize=11)

    failure_runs = [r for r in runs if r["scenario"] == "failures"]
    failures = sum(int(r["failures"]) for r in failure_runs)
    missing = sum(int(r["missing_at_end"]) for r in failure_runs)
    duplicated = sum(int(r["duplicated"]) for r in failure_runs)
    style(ax, "Time until every phone agrees, as the mesh grows",
          f"Same density at every size. Median and 95th percentile over seeded runs; {len(baseline)} runs in all.")
    note = (f"Under {failures:,} injected link breaks and phone outages: {missing} records missing at the end, "
            f"{duplicated} duplicated.")
    if not_converged:
        note += f" {not_converged} of {len(baseline)} runs did not converge in time and are left out."
    footnote(fig, note)
    out = os.path.join(directory, "scale.png")
    fig.savefig(out, facecolor=SURFACE)
    plt.close(fig)
    return out


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--dir", default=os.path.dirname(os.path.abspath(__file__)))
    parser.add_argument("--phones", type=int, default=500, help="mesh size for the spread chart")
    args = parser.parse_args()
    runs = read(os.path.join(args.dir, "runs.csv"))
    spread_runs = [r for r in runs if r["scenario"] == "baseline" and int(r["phones"]) == args.phones]
    print(spread_chart(args.dir, args.phones, spread_runs))
    print(scale_chart(args.dir, runs))


if __name__ == "__main__":
    main()
