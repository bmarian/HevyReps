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
SEARCH_HZ = 10  # the search for the lifting part runs on a thinned-out signal, for speed
SMOOTH_SEC = 0.25
MIN_PERIOD_SEC = 0.7
MAX_PERIOD_SEC = 8.0
FIRST_PEAK_FRACTION = 0.8
MIN_SEGMENT_SEC = 4
LENGTH_POWER = 0.3  # higher prefers longer lifting parts over more regular ones
PEAK_DIST_FRACTION = 0.6
PEAK_THRESHOLD_SD = 0.3
MIN_PEAK_FRACTION = 0.5  # of the median peak height
MAX_PEAK_FRACTION = 2.0  # taller than this outside the lifting part is setup, not a rep
MAX_GAP_PERIODS = 1.6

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


def main_axis(axes):
    """Direction of most movement: first principal component, by power iteration."""
    c = axes - axes.mean(axis=1, keepdims=True)
    cov = c @ c.T / c.shape[1]
    v = np.ones(3)
    for _ in range(50):
        nv = cov @ v
        norm = np.linalg.norm(nv)
        if norm < 1e-12:
            return None
        v = nv / norm
    return v


def find_period(s, fs):
    """Returns (seconds per rep, how well the signal repeats from 0 to 1), or (0, 0)."""
    n = len(s)
    lo, hi = int(MIN_PERIOD_SEC * fs), min(int(MAX_PERIOD_SEC * fs), n // 2)
    if hi <= lo + 1:
        return 0.0, 0.0
    r = {}
    for l in range(lo - 1, hi + 2):
        x, y = s[: n - l], s[l:]
        r[l] = float(x @ y / np.sqrt((x @ x) * (y @ y) + 1e-12))
    local_max = [l for l in range(lo, hi + 1) if r[l] > r[l - 1] and r[l] >= r[l + 1]]
    best = max((r[l] for l in local_max), default=0.0)
    if best <= 0:
        return 0.0, 0.0
    lag = next(l for l in local_max if r[l] >= FIRST_PEAK_FRACTION * best)
    return lag / fs, r[lag]


def find_lifting(axes):
    """Finds the stretch that repeats best, so setup and racking don't drown out the reps.

    Returns (start, end) as indexes into axes, or None.
    """
    step = int(FS) // SEARCH_HZ
    thin = axes[:, ::step]
    n = thin.shape[1]
    move = SEARCH_HZ * (n // (60 * SEARCH_HZ) + 1)  # 1 s, coarser for recordings over a minute
    best, found = 0.0, None
    for a in range(0, n, move):
        b = a + MIN_SEGMENT_SEC * SEARCH_HZ
        while b < n + move:
            part = thin[:, a:min(b, n)]
            b += move
            if part.shape[1] < MIN_SEGMENT_SEC * SEARCH_HZ:
                continue
            v = main_axis(part)
            if v is None:
                continue
            s = v @ part
            _, periodicity = find_period(s - s.mean(), SEARCH_HZ)
            score = periodicity * (part.shape[1] / SEARCH_HZ) ** LENGTH_POWER
            if score > best:
                best, found = score, (a * step, min((a + part.shape[1]) * step, axes.shape[1]))
    return found


def count_peaks(s, start, end, period):
    """Counts reps inside the lifting part, then outwards while peaks keep the same size and rhythm."""
    min_dist = int(PEAK_DIST_FRACTION * period)
    i = np.arange(1, len(s) - 1)
    cand = i[(s[i] > PEAK_THRESHOLD_SD) & (s[i] > s[i - 1]) & (s[i] >= s[i + 1])]
    inside = cand[(cand >= start) & (cand < end)]
    kept = []
    for c in inside[np.argsort(-s[inside], kind="stable")]:
        if all(abs(k - c) >= min_dist for k in kept):
            kept.append(int(c))
    if not kept:
        return []
    typical = float(np.median(s[kept]))
    kept = sorted(k for k in kept if s[k] >= MIN_PEAK_FRACTION * typical)
    for d in (1, -1):
        while True:
            edge = kept[-1] if d > 0 else kept[0]
            near = [int(c) for c in cand
                    if min_dist <= d * (c - edge) <= MAX_GAP_PERIODS * period
                    and MIN_PEAK_FRACTION * typical <= s[c] <= MAX_PEAK_FRACTION * typical]
            if not near:
                break
            kept.append(max(near, key=lambda c: s[c]))
            kept.sort()
    return kept


def regularity(s, peaks, period):
    """0 to 1: how even the peaks are in height and spacing."""
    if len(peaks) < 2:
        return 0.0
    gaps = np.diff(peaks) / period
    heights = s[peaks]
    spacing = 1 / (1 + gaps.std() + abs(np.median(gaps) - 1))
    return float(spacing / (1 + heights.std() / heights.mean()))


def analyze(samples, source):
    """Returns dict(reps, period, source, quality, signal, peaks, lifting) or None."""
    if len(samples) < 10:
        return None
    t = samples[:, 0]
    dur = (t[-1] - t[0]) / 1e9
    if dur < MIN_SEGMENT_SEC:
        return None
    n = int(dur * FS) + 1
    grid = t[0] + np.arange(n) / FS * 1e9
    w = int(SMOOTH_SEC * FS)
    axes = np.stack([np.interp(grid, t, samples[:, k]) for k in (1, 2, 3)])
    axes = np.stack([smooth(smooth(a - a.mean(), w), w) for a in axes])

    lifting = find_lifting(axes)
    if lifting is None:
        return None
    start, end = lifting
    part = axes[:, start:end]
    v = main_axis(part)
    s = v @ (axes - part.mean(axis=1, keepdims=True))
    s = s / s[start:end].std()
    period, periodicity = find_period(s[start:end], FS)
    if period <= 0:
        return None

    # Try both ways up and keep the one with the most even peak heights.
    best = None
    for sign in (1, -1):
        peaks = count_peaks(sign * s, start, end, period * FS)
        if not peaks:
            continue
        h = sign * s[peaks]
        evenness = h.mean() / (h.std() + 0.3)
        if best is None or evenness > best[0]:
            best = (evenness, sign, peaks)
    if best is None:
        return None
    _, sign, peaks = best
    quality = periodicity * regularity(sign * s, peaks, period * FS)
    return dict(reps=len(peaks), period=period, source=source, quality=quality,
                signal=s * sign, peaks=peaks, lifting=(start / FS, end / FS))


def count(data):
    cands = [c for c in (analyze(data["g"], "gyro"), analyze(data["a"], "accel")) if c]
    return max(cands, key=lambda c: c["quality"]) if cands else None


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
                     f"quality {r['quality']:.2f}")
        ax.axvspan(*r["lifting"], alpha=0.12, lw=0)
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

    files = sorted(args.folder.rglob("*.csv"))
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
            plot(path, meta, {"gyro": g, "accel": a}, path.parent)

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
