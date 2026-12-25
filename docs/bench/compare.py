"""Before/after charts: step 2.7 (docs/bench/runs.csv) against step 2.8 (docs/bench/2.8/runs.csv).

    python docs/bench/compare.py [--before docs/bench] [--after docs/bench/2.8]

Writes, into the after directory:
  convergence.png  time until every phone agrees, before and after, with the contact limit
  cost.png         bytes and messages sent, before and after (two panels, one scale each)

Only the scenarios both runs share are compared (the step 2.7 baseline runs),
and only the after rows with sync on change. Raw convergence is always shown;
the contact limit is drawn next to it, never subtracted from it. Mobility
depends only on the seed, so both versions met exactly the same contacts.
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
AFTER = "#257de0"  # slot 1
BEFORE = "#f47230"  # slot 2
LIMIT = "#8a8a8a"  # a reference, not a series: recessive grey
TARGET_S = 30.0


def read(path):
    with open(path, newline="", encoding="utf-8") as f:
        return list(csv.DictReader(f))


def key(r):
    return r["scenario"], int(r["phones"]), int(r["seed"])


def number(r, column):
    value = r.get(column, "")
    return float(value) if value not in ("", None) else None


def style(ax):
    ax.set_facecolor(SURFACE)
    for side in ("top", "right"):
        ax.spines[side].set_visible(False)
    for side in ("left", "bottom"):
        ax.spines[side].set_color(GRID)
    ax.grid(True, color=GRID, linewidth=1)
    ax.set_axisbelow(True)
    ax.tick_params(colors=TEXT_SECONDARY, labelsize=10.5, length=0)
    ax.xaxis.label.set_color(TEXT_SECONDARY)
    ax.yaxis.label.set_color(TEXT_SECONDARY)


def titles(fig, title, subtitle, note):
    fig.patch.set_facecolor(SURFACE)
    fig.text(0.06, 0.955, title, fontsize=16, fontweight="bold", color=TEXT, ha="left", va="top")
    fig.text(0.06, 0.895, textwrap.fill(subtitle, 95), fontsize=11, color=TEXT_SECONDARY, ha="left", va="top",
             linespacing=1.4)
    fig.text(0.06, 0.02, textwrap.fill(note, 110), fontsize=9.5, color=TEXT_SECONDARY, ha="left", va="bottom",
             linespacing=1.4)


def paired(before_rows, after_rows):
    """(before, after) rows for every baseline scenario and seed both runs have."""
    before = {key(r): r for r in before_rows if r["scenario"] == "baseline"}
    after = {key(r): r for r in after_rows
             if r["scenario"] == "baseline" and r.get("protocol", "change") == "change"}
    return [(before[k], after[k]) for k in sorted(before) if k in after]


LABEL_AT = (500, 1000)  # selective direct labels: the gate size and the largest size only


def line(ax, xs, ys, color, name, dashed=False, labels=True, fmt="{:.0f}", other=None):
    """Plot one series. Labels go on LABEL_AT points only, above the point, unless
    `other` (the series it is compared with) is just above it there: then below,
    so the before and after labels never sit on top of each other. A surface-colored
    box behind each label keeps reference lines from running through the text."""
    style_kw = dict(linestyle=(0, (5, 3)), linewidth=1.5) if dashed else dict(linewidth=2)
    ax.plot(xs, ys, color=color, marker="o", markersize=8 if not dashed else 6, markeredgecolor=SURFACE,
            markeredgewidth=2, solid_capstyle="round", label=name, zorder=4 if not dashed else 3, **style_kw)
    if labels:
        span = max(list(ys) + list(other or [])) * 1.18  # the y-limit the charts set
        for i, (x, y) in enumerate(zip(xs, ys)):
            if x not in LABEL_AT:
                continue
            above = other is None or y >= other[i] or other[i] - y > 0.15 * span
            ax.annotate(fmt.format(y), (x, y), xytext=(0, 9 if above else -10), textcoords="offset points",
                        ha="center", va="bottom" if above else "top", fontsize=9.5, color=TEXT, zorder=5,
                        bbox=dict(boxstyle="square,pad=0.1", facecolor=SURFACE, edgecolor="none"))


def legend(ax):
    leg = ax.legend(loc="upper left", frameon=False, fontsize=10.5, labelcolor=TEXT)
    for handle in leg.legend_handles:
        handle.set_markeredgecolor(SURFACE)


def convergence_chart(pairs, after_rows, out_dir):
    sizes = sorted({int(a["phones"]) for _, a in pairs})
    before_p50, after_p50, limit_p50, counts, dropped = [], [], [], [], 0
    for n in sizes:
        rows = [(b, a) for b, a in pairs if int(a["phones"]) == n]
        bs = [number(b, "convergence_after_last_edit_s") for b, _ in rows]
        as_ = [number(a, "convergence_after_last_edit_s") for _, a in rows]
        ls = [number(a, "contact_limit_s") for _, a in rows]
        ok = [i for i in range(len(rows)) if bs[i] is not None and as_[i] is not None and ls[i] is not None]
        dropped += len(rows) - len(ok)
        before_p50.append(statistics.median(bs[i] for i in ok))
        after_p50.append(statistics.median(as_[i] for i in ok))
        limit_p50.append(statistics.median(ls[i] for i in ok))
        counts.append(len(ok))

    fig, ax = plt.subplots(figsize=(8.5, 5.6), dpi=200)
    fig.subplots_adjust(left=0.1, right=0.96, top=0.76, bottom=0.2)
    style(ax)
    line(ax, sizes, before_p50, BEFORE, "Before (step 2.7)", fmt="{:.1f}", other=after_p50)
    line(ax, sizes, after_p50, AFTER, "After (step 2.8)", fmt="{:.1f}", other=before_p50)
    line(ax, sizes, limit_p50, LIMIT, "Contact limit (no protocol can beat it)", dashed=True, labels=False)
    ax.axhline(TARGET_S, color=TEXT_SECONDARY, linewidth=1, linestyle=(0, (2, 3)), zorder=1)
    ax.annotate(f"Target {TARGET_S:.0f} s", (sizes[0], TARGET_S), xytext=(0, 5), textcoords="offset points",
                fontsize=9.5, color=TEXT_SECONDARY)
    ax.set_xticks(sizes)
    ax.set_xticklabels([f"{n:,}\n({c} seeds)" for n, c in zip(sizes, counts)])
    ax.set_xlabel("Phones in the mesh", fontsize=10.5)
    ax.set_ylabel("Seconds after the last edit until all agree (median)", fontsize=10.5)
    ax.set_ylim(0, max(before_p50 + after_p50 + [TARGET_S]) * 1.18)
    legend(ax)

    i500 = sizes.index(500) if 500 in sizes else len(sizes) - 1
    titles(fig,
           f"{sizes[i500]:,} phones agree in {after_p50[i500]:.1f} s instead of {before_p50[i500]:.1f} s",
           "Raw time from the last edit until every phone holds every record, median over the same seeded "
           "runs before and after sync on change, dots and Hello deltas. The dashed line is the contact limit: "
           "when the records could have arrived at best, given who was in radio range of whom.",
           "ReliefMesh simulator, baseline scenarios of step 2.7. Same phones, walks and writes in both runs."
           + (f" {dropped} run(s) without a value on either side are left out." if dropped else ""))
    out = os.path.join(out_dir, "convergence.png")
    fig.savefig(out, facecolor=SURFACE)
    plt.close(fig)
    return out


def cost_chart(pairs, after_rows, out_dir):
    sizes = sorted({int(a["phones"]) for _, a in pairs})

    def median(column, side, n, scale):
        values = [number(r[side], column) for r in pairs if int(r[1]["phones"]) == n]
        return statistics.median(v for v in values if v is not None) / scale

    fig, axes = plt.subplots(1, 2, figsize=(10, 5.2), dpi=200)
    fig.subplots_adjust(left=0.08, right=0.97, top=0.74, bottom=0.2, wspace=0.28)
    panels = (("bytes_sent", 1e6, "Bytes sent (MB, median)", "{:.0f}"),
              ("messages_sent", 1e3, "Messages sent (thousands, median)", "{:.0f}"))
    ratios = {}
    for ax, (column, scale, label, fmt) in zip(axes, panels):
        style(ax)
        before = [median(column, 0, n, scale) for n in sizes]
        after = [median(column, 1, n, scale) for n in sizes]
        ratios[column] = after[-1] / before[-1]
        line(ax, sizes, before, BEFORE, "Before (step 2.7)", fmt=fmt, other=after)
        line(ax, sizes, after, AFTER, "After (step 2.8)", fmt=fmt, other=before)
        ax.set_xticks(sizes)
        ax.set_xticklabels([f"{n:,}" for n in sizes])
        ax.set_xlabel("Phones in the mesh", fontsize=10.5)
        ax.set_title(label, fontsize=11, color=TEXT, loc="left")
        ax.set_ylim(0, max(before + after) * 1.18)
    legend(axes[0])

    # missing_at_end counts (phone, write) pairs not held when the run stopped: undelivered, not
    # necessarily lost. Split it by protocol: the control runs with sync on change off are not the
    # protocol under test.
    on = [r for r in after_rows if r.get("protocol", "change") == "change"]
    off = [r for r in after_rows if r.get("protocol", "change") != "change"]
    missing_on = sum(int(r["missing_at_end"]) for r in on)
    missing_off = sum(int(r["missing_at_end"]) for r in off)
    off_runs = sum(1 for r in off if int(r["missing_at_end"]) > 0)
    duplicated = sum(int(r["duplicated"]) for r in after_rows)
    faults = sum(int(r["failures"]) for r in after_rows if r["scenario"] == "failures")
    note = (f"All {len(after_rows)} step 2.8 runs: {duplicated} duplicated. The {len(on)} runs with sync on change: "
            f"{missing_on} writes undelivered at the end ({faults:,} injected link breaks and phone outages).")
    if off:
        note += (f" The {len(off)} control runs with it off: {missing_off} (phone, write) pairs undelivered"
                 f" at the end, in {off_runs} run(s).")
    biggest = sizes[-1]
    titles(fig,
           f"At {biggest:,} phones: {ratios['bytes_sent']:.2f}x the bytes, {ratios['messages_sent']:.1f}x the messages",
           "What the mesh sends over a run, before and after sync on change, dots and Hello deltas. "
           "Same baseline scenarios and seeds; each panel has its own scale.",
           note)
    out = os.path.join(out_dir, "cost.png")
    fig.savefig(out, facecolor=SURFACE)
    plt.close(fig)
    return out


def main():
    here = os.path.dirname(os.path.abspath(__file__))
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--before", default=here)
    parser.add_argument("--after", default=os.path.join(here, "2.8"))
    args = parser.parse_args()
    before = read(os.path.join(args.before, "runs.csv"))
    after = read(os.path.join(args.after, "runs.csv"))
    pairs = paired(before, after)
    if not pairs:
        raise SystemExit("no baseline scenario appears in both runs.csv files")
    print(convergence_chart(pairs, after, args.after))
    print(cost_chart(pairs, after, args.after))


if __name__ == "__main__":
    main()
