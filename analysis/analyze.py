"""Scores the older peak counter on recorded sets. The app now uses template_count.py."""
import argparse
from collections import Counter, defaultdict
from pathlib import Path

import numpy as np

FS = 50
SEARCH_HZ = 10
SMOOTH_SEC = 0.25
MIN_PERIOD_SEC = 0.7
MAX_PERIOD_SEC = 8.0
FIRST_PEAK_FRACTION = 0.8
MIN_SEGMENT_SEC = 4
LENGTH_POWER = 0.3
PEAK_DIST_FRACTION = 0.6
PEAK_THRESHOLD_SD = 0.3
MIN_PEAK_FRACTION = 0.5
MAX_PEAK_FRACTION = 2.0
MAX_GAP_PERIODS = 1.6

LOW_REPS = 4
COUNTERS = ("auto", "gyro", "accel")


def load(path):
    meta, rows = {}, {"a": [], "g": []}
    for line in path.read_text(encoding="utf-8").splitlines():
        if line.startswith("# "):
            key, _, value = line[2:].partition("=")
            meta[key] = value
        elif line[:2] in ("a,", "g,"):
            sensor, *values = line.split(",")
            rows[sensor].append([float(v) for v in values])
    return meta, {k: np.array(v).reshape(-1, 4) for k, v in rows.items()}


def smooth(x, window):
    half = window // 2
    sums = np.concatenate([[0.0], np.cumsum(x)])
    i = np.arange(len(x))
    lo = np.maximum(0, i - half)
    hi = np.minimum(len(x), i + half + 1)
    return (sums[hi] - sums[lo]) / (hi - lo)


def main_axis(axes):
    """First principal component, by power iteration."""
    centered = axes - axes.mean(axis=1, keepdims=True)
    cov = centered @ centered.T / axes.shape[1]
    v = np.ones(3)
    for _ in range(50):
        v = cov @ v
        norm = np.linalg.norm(v)
        if norm < 1e-12:
            return None
        v = v / norm
    return v


def autocorrelation(s, lag):
    x, y = s[:len(s) - lag], s[lag:]
    return x @ y / np.sqrt((x @ x) * (y @ y) + 1e-12)


def find_period(s, fs):
    """Returns the seconds per rep and how well the signal repeats, from 0 to 1."""
    lo, hi = int(MIN_PERIOD_SEC * fs), min(int(MAX_PERIOD_SEC * fs), len(s) // 2)
    if hi <= lo + 1:
        return 0.0, 0.0
    r = {lag: autocorrelation(s, lag) for lag in range(lo - 1, hi + 2)}
    peaks = [lag for lag in range(lo, hi + 1) if r[lag - 1] < r[lag] >= r[lag + 1]]
    best = max((r[lag] for lag in peaks), default=0)
    if best <= 0:
        return 0.0, 0.0
    lag = next(lag for lag in peaks if r[lag] >= FIRST_PEAK_FRACTION * best)
    return lag / fs, r[lag]


def find_lifting(axes):
    """Setup and racking often move the wrist more than the reps do,
    so find the stretch that repeats best and work from there."""
    step = FS // SEARCH_HZ
    thin = axes[:, ::step]
    n = thin.shape[1]
    stride = SEARCH_HZ * (n // (60 * SEARCH_HZ) + 1)
    min_length = MIN_SEGMENT_SEC * SEARCH_HZ
    best, found = 0, None
    for start in range(0, n - min_length + 1, stride):
        for stop in range(start + min_length, n + stride, stride):
            end = min(stop, n)
            part = thin[:, start:end]
            axis = main_axis(part)
            if axis is None:
                continue
            s = axis @ part
            strength = find_period(s - s.mean(), SEARCH_HZ)[1]
            score = strength * (len(s) / SEARCH_HZ) ** LENGTH_POWER
            if score > best:
                best, found = score, (start * step, min(end * step, axes.shape[1]))
    return found


def count_peaks(s, start, end, period):
    min_gap = int(PEAK_DIST_FRACTION * period)
    candidates = [i for i in range(1, len(s) - 1)
                  if s[i] > PEAK_THRESHOLD_SD and s[i - 1] < s[i] >= s[i + 1]]
    inside = []
    for c in sorted((c for c in candidates if start <= c < end), key=lambda c: -s[c]):
        if all(abs(c - i) >= min_gap for i in inside):
            inside.append(c)
    if not inside:
        return []

    typical = np.median(s[inside])
    lowest, highest = MIN_PEAK_FRACTION * typical, MAX_PEAK_FRACTION * typical
    peaks = sorted(i for i in inside if s[i] >= lowest)

    # Pick up the reps on either side that keep the same size and rhythm.
    def extend(gap):
        near = [c for c in candidates
                if min_gap <= gap(c) <= MAX_GAP_PERIODS * period and lowest <= s[c] <= highest]
        return [max(near, key=lambda c: s[c])] if near else []

    while after := extend(lambda c: c - peaks[-1]):
        peaks = peaks + after
    while before := extend(lambda c: peaks[0] - c):
        peaks = before + peaks
    return peaks


def regularity(heights, peaks, period):
    if len(peaks) < 2:
        return 0.0
    gaps = np.diff(peaks) / period
    spacing = 1 / (1 + gaps.std() + abs(np.median(gaps) - 1))
    return spacing / (1 + heights.std() / heights.mean())


def analyze(samples, source):
    if len(samples) < 10:
        return None
    t = (samples[:, 0] - samples[0, 0]) / 1e9
    if t[-1] < MIN_SEGMENT_SEC:
        return None
    grid = np.arange(int(t[-1] * FS) + 1) / FS
    window = int(SMOOTH_SEC * FS)
    axes = np.stack([np.interp(grid, t, samples[:, k]) for k in (1, 2, 3)])
    axes = np.stack([smooth(smooth(a - a.mean(), window), window) for a in axes])

    lifting = find_lifting(axes)
    if not lifting:
        return None
    part = slice(*lifting)
    signal = main_axis(axes[:, part]) @ axes
    signal = (signal - signal[part].mean()) / signal[part].std()
    period, strength = find_period(signal[part], FS)
    if period <= 0:
        return None

    # Reps can point up or down, so keep the side with the more even peaks.
    sides = [(s, count_peaks(s, *lifting, period * FS)) for s in (signal, -signal)]
    sides = [(s, peaks) for s, peaks in sides if peaks]
    if not sides:
        return None
    s, peaks = max(sides, key=lambda side: side[0][side[1]].mean() / (side[0][side[1]].std() + 0.3))
    return {
        "reps": len(peaks),
        "source": source,
        "quality": strength * regularity(s[peaks], peaks, period * FS),
        "signal": s,
        "peaks": peaks,
        "lifting": lifting,
    }


def count(data):
    gyro, accel = analyze(data["g"], "gyro"), analyze(data["a"], "accel")
    auto = max(filter(None, (gyro, accel)), key=lambda r: r["quality"], default=None)
    return {"auto": auto, "gyro": gyro, "accel": accel}


def plot(sets, path):
    import matplotlib
    matplotlib.use("Agg")
    import matplotlib.pyplot as plt

    fig, rows = plt.subplots(len(sets), 3, figsize=(19, 2.7 * len(sets) + 0.9), squeeze=False)
    for row, (file, meta, data, result) in zip(rows, sets):
        begin = min(d[0, 0] for d in data.values() if len(d))
        for ax, sensor, unit in zip(row, "ga", ("gyro rad/s", "accel m/s²")):
            seconds = (data[sensor][:, 0] - begin) / 1e9
            for k, axis, color in zip((1, 2, 3), "xyz", ("#2a78d6", "#eb6834", "#1baf7a")):
                ax.plot(seconds, data[sensor][:, k], lw=0.8, color=color, label=axis)
            ax.set_ylabel(unit)
        time = f"{file.name[9:11]}:{file.name[11:13]}"
        labels = meta["labels"].replace(";", ", ") or "no label"
        row[0].set_title(f"{time}  {labels}  |  real reps: {meta['actual_reps']}",
                         loc="left", fontweight="bold", fontsize=11)
        row[2].set_ylabel("counter curve")
        if result:
            samples = data["g" if result["source"] == "gyro" else "a"]
            offset = (samples[0, 0] - begin) / 1e9
            seconds = offset + np.arange(len(result["signal"])) / FS
            row[2].plot(seconds, result["signal"], lw=1, color="#444")
            row[2].plot(seconds[result["peaks"]], result["signal"][result["peaks"]],
                        "o", ms=6, color="#e34948")
            row[2].set_title(f"counted {result['reps']} (real {meta['actual_reps']}), "
                             f"using {result['source']}", loc="left", fontsize=11)
        end = max(d[-1, 0] for d in data.values() if len(d))
        for ax in row:
            if result:
                ax.axvspan(*(i / FS for i in result["lifting"]), color="#888", alpha=0.12, lw=0)
            ax.grid(alpha=0.25)
            ax.set_xlim(0, (end - begin) / 1e9)
            ax.spines[["top", "right"]].set_visible(False)
    rows[0, 1].legend(ncol=3, loc="lower right", bbox_to_anchor=(1, 1), frameon=False)
    for ax in rows[-1]:
        ax.set_xlabel("seconds")
    fig.suptitle(sets[0][1]["exercise_name"], fontsize=16, fontweight="bold")
    fig.tight_layout()
    fig.savefig(path, dpi=75)
    plt.close(fig)


def add_score(stats, results, actual):
    stats["sets"] += 1
    for name, result in results.items():
        error = abs((result["reps"] if result else 0) - actual)
        stats[name, "exact"] += error == 0
        stats[name, "within 1"] += error <= 1
        stats[name, "error"] += error


def print_scores(title, groups):
    print(f"\n{title:30} {'sets':>4}" + "".join(f"  {c:>18}" for c in COUNTERS))
    for name, stats in groups:
        n = stats["sets"]
        cells = (f"{stats[c, 'exact'] / n:4.0%} {stats[c, 'within 1'] / n:4.0%} {stats[c, 'error'] / n:5.1f}"
                 for c in COUNTERS)
        print(f"{name[:30]:30} {n:4}" + "".join(f"  {cell:>18}" for cell in cells))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("folder", type=Path, nargs="?", default="recordings")
    parser.add_argument("--plot", action="store_true", help="save a plot in each exercise folder")
    args = parser.parse_args()

    by_exercise, by_label, total = defaultdict(Counter), defaultdict(Counter), Counter()
    sets = defaultdict(list)
    print(f"{'file':44} {'actual':>6} {'auto':>5} {'gyro':>5} {'accel':>5}  src")
    for path in sorted(args.folder.rglob("*.csv")):
        meta, data = load(path)
        actual = int(meta["actual_reps"])
        results = count(data)
        sets[path.parent].append((path, meta, data, results["auto"]))
        counts = " ".join(f"{r['reps'] if r else '-':>5}" for r in results.values())
        source = results["auto"]["source"] if results["auto"] else "-"
        print(f"{path.name[:44]:44} {actual:6} {counts}  {source}")

        add_score(by_exercise[meta["exercise_name"]], results, actual)
        if actual == 0:
            continue
        add_score(total, results, actual)
        labels = [label for label in meta["labels"].split(";") if label]
        if actual <= LOW_REPS:
            labels.append(f"Low reps (1-{LOW_REPS})")
        for label in labels or ["No label"]:
            add_score(by_label[label], results, actual)

    print("\nEach cell: exact / within 1 rep / mean abs error")
    all_lifts = [("ALL LIFTS", total)] if total else []
    print_scores("exercise", sorted(by_exercise.items()) + all_lifts)
    print_scores("label", sorted(by_label.items()))

    if args.plot:
        for folder, items in sets.items():
            plot(items, folder / f"plot_{folder.name}.png")


if __name__ == "__main__":
    main()
