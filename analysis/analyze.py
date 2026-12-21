"""Counts the reps in every recorded set, as the watch does, and scores it against the real count.

It finds each rep instead of trimming a window and counting inside it:

  1. clean     resample gyro + accel to one 50 Hz grid, smooth twice,
               remove slow drift. All 6 axes kept, no PCA. Once the rep period is known the
               drift is removed again over one period, so setup movement does not leak into
               the first and last reps.
  2. weigh     each axis by how well it repeats inside the most periodic stretch, so
               noisy axes (gyro on a hack squat) fade out instead of being dropped.
  3. learn     one rep: cut the periodic stretch into cycles, line them up, average.
               Done at 8 starting points in the cycle, because a set can start and end
               anywhere in it and a template cut elsewhere misses the first or last rep.
  4. match     slide each template over the whole recording (normalized cross-correlation
               summed over the axes). Every strong, well-separated match of a similar size
               is a candidate rep. The template may hang up to 40% off either end of the
               recording, so a set stopped right at its last rep still counts it.
  5. chain     keep the longest run of matches without a long gap, so lone matches in setup
               and racking do not count.
  6. extend    grow that run from both ends with a cutoff that follows the noise: when even
               the good reps match poorly (abductor, the wrist barely moves), weaker ones
               are accepted too, if they keep the rhythm and size.

The answer is the second longest run over the 8 templates: one odd template cannot raise it.

Every recording is taken to be a real set: one without reps still gets a count.
Keep in sync with RepCounter.kt.

    python analysis/analyze.py [recordings] [--plot]

Prints the count for every set, then how often it is exact or within 1 rep, by exercise and
by label. With --plot, each exercise folder gets a plot_<exercise>.png of all its sets.
Needs numpy, and matplotlib for --plot.
"""
import argparse
from collections import defaultdict
from pathlib import Path

import numpy as np
from numpy.lib.stride_tricks import sliding_window_view

FS = 50
SMOOTH_SEC = 0.25
DRIFT_SEC = 5.0
WINDOW_SEC = 7.0
HOP_SEC = 0.25
MIN_PERIOD_SEC = 0.8
MAX_PERIOD_SEC = 4.0
MATCH_MIN = 0.8              # how well a stretch must match the template to be a rep
SIZE_RANGE = (0.45, 2.5)     # its size relative to the template
MIN_GAP = 0.6                # matches closer than this many periods are the same rep
MAX_GAP = 2.2                # matches further apart than this many periods are not one set
DRIFT_PERIODS = 1.0          # drift window once the period is known
NOISE_SLACK = 6.0            # how fast the cutoff drops as the run's own matches get worse
EXTEND_MIN = 0.5             # but never below this
EXTEND_GAP = (0.7, 1.3)      # periods from the last rep to one added at the ends
EXTEND_SIZE = (0.5, 2.0)     # its size relative to the reps in the run
LOW_REPS = 4                 # sets this short get their own row in the summary
PHASES = 8                   # starting points in the cycle to cut a template at
EDGE = 0.4                   # how much of a rep may be cut off by the start or end of the recording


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
    lo, hi = np.maximum(0, i - half), np.minimum(len(x), i + half + 1)
    return (sums[hi] - sums[lo]) / (hi - lo)


def clean(data):
    """Both sensors on one grid: returns seconds and a smoothed 6 x N array (gyro xyz, accel xyz)."""
    present = [s for s in "ga" if len(data[s]) >= 10]
    if not present:
        return None, None
    t0 = min(data[s][0, 0] for s in present)
    t1 = min(data[s][-1, 0] for s in present)
    grid = np.arange(0, (t1 - t0) / 1e9, 1 / FS)
    if len(grid) < 4 * FS:
        return None, None
    w = int(SMOOTH_SEC * FS)
    rows = []
    for s in "ga":
        for k in (1, 2, 3):
            if s not in present:
                rows.append(np.zeros(len(grid)))
                continue
            a = np.interp(grid, (data[s][:, 0] - t0) / 1e9, data[s][:, k])
            rows.append(smooth(smooth(a - a.mean(), w), w))
    return grid, np.array(rows)


def remove_drift(x, window):
    return np.array([a - smooth(a, int(window)) for a in x])


def autocorr(x, lo, hi):
    """Normalized autocorrelation of each row of x at lags lo..hi-1 (rows x lags)."""
    x = x - x.mean(axis=1, keepdims=True)
    n = x.shape[1]
    spec = np.fft.rfft(x, 2 * n, axis=1)
    ac = np.fft.irfft(spec * np.conj(spec), axis=1)[:, :n]
    ac = ac / (n - np.arange(n))
    return ac[:, lo:hi] / (ac[:, :1] + 1e-12)


def periodic_stretch(x):
    """The most periodic 7 s window: its start and the rep period."""
    win, hop = int(WINDOW_SEC * FS), int(HOP_SEC * FS)
    lo, hi = int(MIN_PERIOD_SEC * FS), int(MAX_PERIOD_SEC * FS)
    z = x / (x.std(axis=1, keepdims=True) + 1e-12)
    best = None
    for start in range(0, x.shape[1] - win + 1, hop):
        ac = autocorr(z[:, start:start + win], lo, min(hi, win // 2)).sum(axis=0)
        i = np.arange(1, len(ac) - 1)
        peaks = i[(ac[i - 1] < ac[i]) & (ac[i] >= ac[i + 1])]
        if not len(peaks):
            continue
        top = ac[peaks].max()
        if top <= 0:
            continue
        k = next(p for p in peaks if ac[p] >= 0.8 * top)     # first strong lag, not a multiple
        if best is None or top > best[0]:
            best = (top, start, lo + k)
    if best is None:
        return None
    return best[1:]


def axis_weights(x, start, period):
    """Axes that repeat inside the stretch count, the rest fade out."""
    part = x[:, start:start + int(WINDOW_SEC * FS)]
    return np.clip(autocorr(part, period, period + 1)[:, 0], 0, None) ** 2


def match_curve(x, template, weights, edge=0):
    """Normalized cross-correlation of the template at every position, summed over axes.

    With edge > 0 the template also slides that far past both ends of the recording and is
    compared on the part that overlaps, so a set cut right at its first or last rep keeps it.
    """
    padded = np.pad(x, ((0, 0), (edge, edge)), constant_values=np.nan)
    windows = sliding_window_view(padded, template.shape[1], axis=1)    # axes x positions x L
    inside = ~np.isnan(windows[0])

    def centered(a):
        a = np.where(inside, a, 0.0)
        return (a - a.sum(axis=2, keepdims=True) / inside.sum(axis=1)[:, None]) * inside

    w = centered(windows)
    t = centered(np.broadcast_to(template[:, None, :], windows.shape))
    window_energy = np.einsum("a,apl->p", weights, w ** 2)
    template_energy = np.einsum("a,apl->p", weights, t ** 2)
    score = np.einsum("a,apl,apl->p", weights, w, t) / (np.sqrt(window_energy * template_energy) + 1e-12)
    return score, np.sqrt(window_energy / (template_energy + 1e-12))


def pick(score, energy, period, threshold=MATCH_MIN):
    """Best matches first, each at least MIN_GAP periods from any kept one."""
    gap = int(MIN_GAP * period)
    ok = (score >= threshold) & (energy >= SIZE_RANGE[0]) & (energy <= SIZE_RANGE[1])
    kept = []
    for i in np.argsort(-score):
        if not ok[i]:
            continue
        if all(abs(i - k) >= gap for k in kept):
            kept.append(int(i))
    return sorted(kept)


def learn_template(x, weights, start, period):
    """Average the reps in the periodic stretch into one, starting at the quietest point."""
    L = period
    core = x[:, start:start + int(WINDOW_SEC * FS)]
    first = core[:, :L]
    for _ in range(2):                                             # refine twice
        score, energy = match_curve(core, first, weights)
        hits = pick(score, np.ones_like(score), L, threshold=0.3)
        if len(hits) < 2:
            break
        first = np.mean([core[:, h:h + L] for h in hits], axis=0)
    # start the template at the quietest phase of the cycle
    activity = (weights[:, None] * np.diff(first, axis=1, append=first[:, :1]) ** 2).sum(axis=0)
    activity = smooth(np.concatenate([activity, activity, activity]), max(3, L // 8))[L:2 * L]
    phase = int(np.argmin(activity))
    anchor = start + phase
    score, _ = match_curve(x[:, max(0, anchor - L):], x[:, anchor:anchor + L], weights)
    hits = [h + max(0, anchor - L) for h in pick(score, np.ones_like(score), L, threshold=0.5)]
    hits = [h for h in hits if start - L <= h <= start + int(WINDOW_SEC * FS)]
    cycles = [x[:, h:h + L] for h in hits if h + L <= x.shape[1]]
    return np.mean(cycles, axis=0) if cycles else x[:, anchor:anchor + L]


def phase_templates(x, weights, start, period):
    """The typical rep, cut at PHASES different points of the cycle."""
    first = learn_template(x, weights, start, period)
    score, _ = match_curve(x, first, weights)
    hits = [h for h in pick(score, np.ones_like(score), period)
            if start - period <= h <= start + int(WINDOW_SEC * FS)] or [int(np.argmax(score))]
    templates = []
    for k in range(PHASES):
        shifted = [h + k * period // PHASES for h in hits]
        cycles = [x[:, h:h + period] for h in shifted if h + period <= x.shape[1]]
        if cycles:
            templates.append(np.mean(cycles, axis=0))
    return templates


def chain(hits, period):
    """The longest run of matches with no gap over MAX_GAP periods."""
    runs = [[]]
    for h in hits:
        if runs[-1] and h - runs[-1][-1] > MAX_GAP * period:
            runs.append([])
        runs[-1].append(h)
    return max(runs, key=len)


def edge_cutoff(score, run):
    """The match needed for reps added at the ends: lower when the run itself matches poorly."""
    if not run:
        return MATCH_MIN
    return float(np.clip(1 - NOISE_SLACK * (1 - np.median(score[run])), EXTEND_MIN, MATCH_MIN))


def extend(reps, score, energy, period):
    """Add reps at both ends of the run, as long as they keep its rhythm and size."""
    if not reps:
        return reps
    reps = list(reps)
    typical = np.median(energy[reps])
    cutoff = edge_cutoff(score, reps)
    near, far = EXTEND_GAP[0] * period, EXTEND_GAP[1] * period
    for step in (-1, 1):
        while True:
            last = reps[0] if step < 0 else reps[-1]
            lo, hi = sorted((last + step * near, last + step * far))
            lo, hi = max(0, int(lo)), max(0, int(hi))
            part = score[lo:hi]
            if len(part) < 3:
                break
            i = int(np.argmax(part))
            size = energy[lo + i] / typical
            if (i in (0, len(part) - 1) or part[i] < cutoff            # not a peak, or too weak
                    or not EXTEND_SIZE[0] <= size <= EXTEND_SIZE[1]):
                break
            reps.insert(0 if step < 0 else len(reps), lo + i)
    return reps


def count(data):
    grid, smoothed = clean(data)
    if smoothed is None:
        return None
    found = periodic_stretch(remove_drift(smoothed, DRIFT_SEC * FS))
    if found is None:
        return None
    start, period = found
    x = remove_drift(smoothed, DRIFT_PERIODS * period)
    weights = axis_weights(x, start, period)
    if not weights.any():
        return None
    edge = int(EDGE * period)
    results = []
    for template in phase_templates(x, weights, start, period):
        score, energy = match_curve(x, template, weights, edge)
        run = chain(pick(score, energy, period), period)
        results.append((extend(run, score, energy, period), run, score, energy, template))
    results.sort(key=lambda r: len(r[0]), reverse=True)
    reps, run, score, energy, template = results[min(1, len(results) - 1)]

    def on_grid(a, fill):                       # positions are shifted by edge: put them back on the grid
        a = a[edge:edge + x.shape[1]]
        return np.pad(a, (0, x.shape[1] - len(a)), constant_values=fill)

    return {"reps": len(reps), "starts": [max(0, r - edge) for r in reps], "period": period,
            "cutoff": edge_cutoff(score, run), "score": on_grid(score, -1), "energy": on_grid(energy, 0),
            "length": template.shape[1], "grid": grid}


def plot(sets, out):
    """One row per set: gyro, accel, and how well each moment matches a rep."""
    import matplotlib
    matplotlib.use("Agg")
    import matplotlib.pyplot as plt
    from matplotlib.lines import Line2D

    colors = ("#2a78d6", "#eb6834", "#1baf7a")
    fig, rows = plt.subplots(len(sets), 3, figsize=(19, 2.7 * len(sets) + 0.9), squeeze=False)
    for row, (path, meta, data, result) in zip(rows, sets):
        begin = min(d[0, 0] for d in data.values() if len(d))
        end = max(d[-1, 0] for d in data.values() if len(d))
        for ax, sensor, unit in zip(row, "ga", ("gyro rad/s", "accel m/s²")):
            seconds = (data[sensor][:, 0] - begin) / 1e9
            for k, axis, color in zip((1, 2, 3), "xyz", colors):
                ax.plot(seconds, data[sensor][:, k], lw=0.8, color=color, label=axis)
            ax.set_ylabel(unit)

        real = int(meta["actual_reps"])
        counted = result["reps"] if result else 0
        if result:
            grid, score, starts = result["grid"], result["score"], result["starts"]
            for s in starts:
                for ax in row:
                    ax.axvspan(grid[s], grid[min(s + result["length"], len(grid) - 1)],
                               color="#1baf7a", alpha=0.13, lw=0)
            bars = [(MATCH_MIN, "#e34948", "--")]
            if result["cutoff"] < MATCH_MIN:
                bars.append((result["cutoff"], "#e39b48", ":"))
            for level, color, style in bars:
                row[2].axhline(level, color=color, ls=style, lw=1.2)
                row[2].text(1.005, level, f"{level:.2f}", transform=row[2].get_yaxis_transform(),
                            color=color, va="center", fontsize=9)
            i = np.arange(1, len(score) - 1)
            tops = i[(score[i - 1] < score[i]) & (score[i] >= score[i + 1]) & (score[i] >= MATCH_MIN)]
            wrong_size = [t for t in tops
                          if not SIZE_RANGE[0] <= result["energy"][t] <= SIZE_RANGE[1]
                          and all(abs(t - s) > result["period"] // 2 for s in starts)]
            row[2].plot(grid, score, lw=1, color="#444")
            row[2].plot(grid[wrong_size], score[wrong_size], "x", ms=7, mew=2, color="#555")
            row[2].plot(grid[starts], score[starts], "o", ms=6, color="#e34948")
            row[2].set_ylim(-0.6, 1.05)

        time = f"{path.name[6:8]} Dec {path.name[9:11]}:{path.name[11:13]}"
        labels = meta.get("labels", "").replace(";", ", ") or "no label"
        verdict = "✓" if counted == real else f"off by {counted - real:+d}"
        row[0].set_title(f"{time}  {labels}  |  real reps: {real}", loc="left", fontweight="bold", fontsize=11)
        row[2].set_title(f"counted {counted} (real {real})  {verdict}", loc="left", fontsize=11,
                         color="#222" if counted == real else "#c0392b")
        row[2].set_ylabel("match with a rep")
        for ax in row:
            ax.grid(alpha=0.25)
            ax.set_xlim(0, (end - begin) / 1e9)
            ax.spines[["top", "right"]].set_visible(False)

    rows[0, 1].legend(ncol=3, loc="lower right", bbox_to_anchor=(1, 1), frameon=False)
    keys = [Line2D([], [], color="#e34948", ls="--", label="bar for a rep"),
            Line2D([], [], color="#e39b48", ls=":", lw=1.4, label="lower bar at the ends"),
            Line2D([], [], color="#e34948", marker="o", ls="", label="counted rep"),
            Line2D([], [], color="#555", marker="x", mew=2, ls="", label="matches, wrong size")]
    rows[0, 2].legend(handles=keys, ncol=4, loc="lower right", bbox_to_anchor=(1, 1.13), frameon=False,
                      fontsize=9, handletextpad=0.3, columnspacing=0.9)
    for ax in rows[-1]:
        ax.set_xlabel("seconds")
    fig.suptitle(sets[0][1]["exercise_name"], fontsize=16, fontweight="bold")
    fig.tight_layout()
    fig.savefig(out, dpi=75)
    plt.close(fig)


def print_scores(title, groups):
    print(f"\n{title:30} {'sets':>4} {'exact':>6} {'within 1':>9} {'error':>6} {'bias':>6}")
    for name, errors in groups:
        e = np.array(errors)
        print(f"{name[:30]:30} {len(e):4} {np.mean(e == 0):6.0%} {np.mean(abs(e) <= 1):9.0%}"
              f" {np.abs(e).mean():6.2f} {e.mean():+6.2f}")


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("folder", type=Path, nargs="?", default="recordings")
    parser.add_argument("--plot", action="store_true", help="save a plot in each exercise folder")
    args = parser.parse_args()

    sets, by_exercise, by_label, lifts = defaultdict(list), defaultdict(list), defaultdict(list), []
    print(f"{'file':48} {'real':>4} {'count':>5}")
    for path in sorted(args.folder.rglob("*.csv")):
        meta, data = load(path)
        if not any(len(d) for d in data.values()):
            continue                                               # not a recording
        result = count(data)
        counted, real = (result["reps"] if result else 0), int(meta["actual_reps"])
        print(f"{path.name[:48]:48} {real:4} {counted:5}")
        sets[path.parent].append((path, meta, data, result))

        by_exercise[meta["exercise_name"]].append(counted - real)
        if real == 0:
            continue                                               # "Not lifting" only scores in its own row
        lifts.append(counted - real)
        labels = [label for label in meta.get("labels", "").split(";") if label]
        if real <= LOW_REPS:
            labels.append(f"Low reps (1-{LOW_REPS})")
        for label in labels or ["No label"]:
            by_label[label].append(counted - real)

    print("\nerror is the average number of reps off; bias below 0 means it counts too few")
    print_scores("exercise", sorted(by_exercise.items()) + [("ALL LIFTS", lifts)])
    print_scores("label", sorted(by_label.items()))
    if args.plot:
        for folder, items in sets.items():
            plot(items, folder / f"plot_{folder.name}.png")


if __name__ == "__main__":
    main()
