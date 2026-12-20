#!/usr/bin/env python3
"""Score the watch rep counter on recorded sets.

Usage:
    python analysis/analyze.py recordings/            # table + summary
    python analysis/analyze.py recordings/ --plot     # also save a PNG per set (needs matplotlib)

Each CSV comes from the watch app (one labeled set). This file runs the same steps as
app/src/main/java/bmarian/hevyreps/reps/RepCounter.kt, so keep the two in step when tuning.
Needs numpy. matplotlib only for --plot.
"""
import argparse
import collections
import pathlib
import sys

import numpy as np

FS = 50.0
SMOOTH_SEC = 0.25
MIN_PERIOD_SEC = 1.0
MAX_PERIOD_SEC = 8.0
PEAK_DIST_FRACTION = 0.6
PEAK_THRESHOLD_SD = 0.3
FIRST_PEAK_FRACTION = 0.8

LOW_REPS = 4  # sets this short get their own row in the summary


def load(path):
    meta, rows = {}, {"a": [], "g": []}
    with open(path) as f:
        for line in f:
            line = line.strip()
            if not line:
                continue
            if line.startswith("#"):
                k, _, v = line[1:].strip().partition("=")
                meta[k] = v
                continue
            if line.startswith("sensor,"):
                continue
            sensor, t, x, y, z = line.split(",")
            rows[sensor].append((int(t), float(x), float(y), float(z)))
    return meta, {k: np.array(v, dtype=float).reshape(-1, 4) for k, v in rows.items()}


def smooth(x, window):
    if window <= 1:
        return x
    half = window // 2
    prefix = np.concatenate([[0.0], np.cumsum(x)])
    idx = np.arange(len(x))
    lo = np.maximum(0, idx - half)
    hi = np.minimum(len(x) - 1, idx + half)
    return (prefix[hi + 1] - prefix[lo]) / (hi - lo + 1)


def count_peaks(s, min_dist):
    i = np.arange(1, len(s) - 1)
    cand = i[(s[i] > PEAK_THRESHOLD_SD) & (s[i] > s[i - 1]) & (s[i] >= s[i + 1])]
    cand = cand[np.argsort(-s[cand], kind="stable")]
    kept = []
    for c in cand:
        if all(abs(k - c) >= min_dist for k in kept):
            kept.append(c)
    mean_h = float(np.mean(s[kept])) if kept else 0.0
    return sorted(kept), mean_h


def analyze(samples, source):
    """Returns dict(reps, period, source, periodicity, signal, peaks) or None."""
    if len(samples) < 10:
        return None
    t = samples[:, 0]
    dur = (t[-1] - t[0]) / 1e9
    if dur < 3.0:
        return None
    n = int(dur * FS) + 1
    grid = t[0] + np.arange(n) / FS * 1e9
    axes = np.stack([np.interp(grid, t, samples[:, k]) for k in (1, 2, 3)])
    w = int(SMOOTH_SEC * FS)
    axes = axes - axes.mean(axis=1, keepdims=True)
    axes = np.stack([smooth(smooth(a, w), w) for a in axes])

    cov = axes @ axes.T / n
    v = np.ones(3)
    for _ in range(50):
        nv = cov @ v
        norm = np.linalg.norm(nv)
        if norm < 1e-12:
            return None
        v = nv / norm
    s = v @ axes
    sd = s.std()
    if sd < 1e-6:
        return None
    s = (s - s.mean()) / sd

    min_lag = int(MIN_PERIOD_SEC * FS)
    max_lag = min(int(MAX_PERIOD_SEC * FS), n // 2)
    lag, periodicity = int(2.0 * FS), 0.0
    if max_lag > min_lag + 2:
        r = np.zeros(max_lag + 2)
        for l in range(min_lag - 1, max_lag + 2):
            r[l] = np.dot(s[: n - l], s[l:]) / (n - l)
        local_max = [l for l in range(min_lag, max_lag + 1) if r[l] > r[l - 1] and r[l] >= r[l + 1]]
        if local_max:
            best = max(r[l] for l in local_max)
            if best > 0:
                lag = next(l for l in local_max if r[l] >= FIRST_PEAK_FRACTION * best)
                periodicity = float(r[lag])

    min_dist = max(1, int(PEAK_DIST_FRACTION * lag))
    pos, pos_h = count_peaks(s, min_dist)
    neg, neg_h = count_peaks(-s, min_dist)
    peaks, sign = (pos, 1) if pos_h >= neg_h else (neg, -1)
    return dict(reps=len(peaks), period=lag / FS, source=source, periodicity=periodicity,
                signal=s * sign, peaks=peaks)


def count(data):
    cands = [c for c in (analyze(data["g"], "gyro"), analyze(data["a"], "accel")) if c]
    return max(cands, key=lambda c: c["periodicity"]) if cands else None


def plot(path, meta, results, out_dir):
    import matplotlib
    matplotlib.use("Agg")
    import matplotlib.pyplot as plt

    fig, axs = plt.subplots(len(results), 1, figsize=(10, 2.6 * len(results)), squeeze=False)
    for ax, (name, r) in zip(axs[:, 0], results.items()):
        if r is None:
            ax.set_title(f"{name}: not enough data")
            continue
        x = np.arange(len(r["signal"])) / FS
        ax.plot(x, r["signal"], lw=1)
        ax.plot(x[r["peaks"]], r["signal"][r["peaks"]], "o")
        ax.set_title(f"{name}: {r['reps']} reps, period {r['period']:.2f}s, "
                     f"periodicity {r['periodicity']:.2f}")
        ax.set_xlabel("seconds")
    fig.suptitle(f"{meta.get('exercise_name', '?')}: actual {meta.get('actual_reps', '?')} reps")
    fig.tight_layout()
    out = out_dir / (path.stem + ".png")
    fig.savefig(out, dpi=90)
    plt.close(fig)


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("folder", type=pathlib.Path)
    ap.add_argument("--plot", action="store_true", help="save a PNG per set next to the CSVs")
    args = ap.parse_args()

    files = sorted(args.folder.glob("*.csv"))
    if not files:
        sys.exit(f"No CSV files in {args.folder}")

    per_ex, per_label = (collections.defaultdict(collections.Counter) for _ in range(2))
    total = collections.Counter()
    print(f"{'file':44} {'actual':>6} {'auto':>5} {'gyro':>5} {'accel':>5}  src")
    for path in files:
        meta, data = load(path)
        actual = int(meta["actual_reps"])
        g, a = analyze(data["g"], "gyro"), analyze(data["a"], "accel")
        best = count(data)
        row = {"auto": best, "gyro": g, "accel": a}
        print(f"{path.name[:44]:44} {actual:6d} "
              + " ".join(f"{(r['reps'] if r else '-'):>5}" for r in row.values())
              + f"  {best['source'] if best else '-'}")
        groups = [per_ex[meta.get("exercise_name", meta.get("exercise", "?"))]]
        if actual > 0:  # "Not lifting" recordings only count in their own row
            groups += [total] + [per_label[k] for k in label_groups(meta, actual)]
        for stats in groups:
            stats["sets"] += 1
            for name, r in row.items():
                # No result shows as 0 reps on the watch, so score it as 0.
                err = abs((r["reps"] if r else 0) - actual)
                stats[f"{name}_exact"] += err == 0
                stats[f"{name}_within1"] += err <= 1
                stats[f"{name}_abs_err"] += err
        if args.plot:
            plot(path, meta, {"gyro": g, "accel": a}, args.folder)

    print("\nEach cell: exact / within 1 rep / mean abs error")
    print_table("exercise", per_ex, total)
    print_table("label", per_label)


def label_groups(meta, actual):
    """Labels picked on the watch, plus "Low reps" worked out from the count."""
    found = [x for x in meta.get("labels", "").split(";") if x]
    if actual <= LOW_REPS:
        found.append(f"Low reps (1-{LOW_REPS})")
    return found or ["No label"]


def print_table(title, groups, total=None):
    rows = sorted(groups.items())
    if total and total["sets"]:
        rows.append(("ALL LIFTS", total))
    if not rows:
        return
    print(f"\n{title:30} {'sets':>4}  {'auto':>18}  {'gyro':>18}  {'accel':>18}")
    for name, st in rows:
        print(f"{name[:30]:30} {st['sets']:4d}  " + "  ".join(fmt(st, k) for k in ("auto", "gyro", "accel")))


def fmt(st, k):
    n = st["sets"]
    return (f"{st[k + '_exact'] / n:4.0%} {st[k + '_within1'] / n:4.0%} "
            f"{st[k + '_abs_err'] / n:5.1f}").rjust(18)


if __name__ == "__main__":
    main()
