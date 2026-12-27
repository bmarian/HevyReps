"""Counts the reps in every recorded set like the watch does and scores it against the real count.

    python analysis/analyze.py [folder] [--plot]

How a set is counted:
  1. clean     both sensors on one 50 Hz grid, smoothed, slow drift removed
  2. weigh     axes that repeat well count more
  3. learn     average the most periodic stretch into one rep, cut at 8 points of the cycle
  4. match     slide each cut over the recording and keep the strong matches
  5. chain     keep the longest run without a long gap
  6. extend    grow the run at both ends while the rhythm and size hold
  7. repeat    look for more runs before and after it: the other side, or the rest of a paused set

The second longest of the 8 runs is used. Keep in sync with RepCounter.kt and StepCounter.kt.
"""
import argparse
from collections import defaultdict
from datetime import datetime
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
MATCH_MIN = 0.8              # match needed to be a rep
SIZE_RANGE = (0.45, 2.5)     # size next to the template
MIN_GAP = 0.6                # gaps are in rep periods
MAX_GAP = 2.2
NOISE_SLACK = 6.0            # how fast the cutoff drops when the run itself matches poorly
EXTEND_MIN = 0.5
EXTEND_GAP = (0.7, 1.3)
EXTEND_SIZE = (0.5, 2.0)     # size next to the reps in the run
PHASES = 8
EDGE = 0.4                   # part of a rep that may be cut off by the start or stop
MIN_RUN = 3                  # reps in an extra run
SAME_PERIOD = 1.25           # how close an extra run must be to belong to a paused set
SAME_SIZE = 2.0
SIDE_PERIOD = 1.5            # both sides keep about the same tempo
SIDE_SIZE = 0.35
STEP_WINDOW_SEC = 4.0
STEP_HOP_SEC = 0.5
STEP_LAGS = (14, 71)         # 0.28-1.4 s
MAX_STEP_LAG = 38            # longer than this is a full stride, two steps
STEP_MATCH = 0.2
MIN_BOUNCE = 0.4             # m/s²
LOW_REPS = 4                 # sets this short get their own row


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
    """Seconds, and a smoothed 6 x N array: gyro xyz, accel xyz."""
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
    """Normalized autocorrelation of each row at lags lo..hi-1."""
    x = x - x.mean(axis=1, keepdims=True)
    n = x.shape[1]
    spec = np.fft.rfft(x, 2 * n, axis=1)
    ac = np.fft.irfft(spec * np.conj(spec), axis=1)[:, :n]
    ac = ac / (n - np.arange(n))
    return ac[:, lo:hi] / (ac[:, :1] + 1e-12)


def periodic_stretch(x):
    """Start of the most periodic window, and its rep period."""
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
        k = next(p for p in peaks if ac[p] >= 0.8 * top)    # first strong lag, not a multiple
        if best is None or top > best[0]:
            best = (top, start, lo + k)
    return best and best[1:]


def axis_weights(x, start, period):
    part = x[:, start:start + int(WINDOW_SEC * FS)]
    return np.clip(autocorr(part, period, period + 1)[:, 0], 0, None) ** 2


def match_curve(x, template, weights, edge=0):
    """Normalized cross-correlation; the template may hang over both ends by edge samples."""
    padded = np.pad(x, ((0, 0), (edge, edge)), constant_values=np.nan)
    windows = sliding_window_view(padded, template.shape[1], axis=1)    # axes x positions x length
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
    """Best matches first, at least MIN_GAP periods apart."""
    gap = int(MIN_GAP * period)
    ok = (score >= threshold) & (energy >= SIZE_RANGE[0]) & (energy <= SIZE_RANGE[1])
    kept = []
    for i in np.argsort(-score):
        if ok[i] and all(abs(i - k) >= gap for k in kept):
            kept.append(int(i))
    return sorted(kept)


def learn_template(x, weights, start, period):
    """The average rep of the stretch, starting at the quietest point of the cycle."""
    L = period
    core = x[:, start:start + int(WINDOW_SEC * FS)]
    first = core[:, :L]
    for _ in range(2):
        score, energy = match_curve(core, first, weights)
        hits = pick(score, np.ones_like(score), L, threshold=0.3)
        if len(hits) < 2:
            break
        first = np.mean([core[:, h:h + L] for h in hits], axis=0)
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
    """The average rep cut at several points of the cycle, since a set can start anywhere in it."""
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
    """The longest run without a long gap, which drops stray matches in setup and racking."""
    runs = [[]]
    for h in hits:
        if runs[-1] and h - runs[-1][-1] > MAX_GAP * period:
            runs.append([])
        runs[-1].append(h)
    return max(runs, key=len)


def edge_cutoff(score, run):
    if not run:
        return MATCH_MIN
    return float(np.clip(1 - NOISE_SLACK * (1 - np.median(score[run])), EXTEND_MIN, MATCH_MIN))


def extend(reps, score, energy, period):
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
            is_peak = 0 < i < len(part) - 1
            if not is_peak or part[i] < cutoff or not EXTEND_SIZE[0] <= size <= EXTEND_SIZE[1]:
                break
            reps.insert(0 if step < 0 else len(reps), lo + i)
    return reps


def find_run(smoothed):
    """The best run of reps in this part of the recording."""
    if smoothed.shape[1] < WINDOW_SEC * FS:
        return None
    found = periodic_stretch(remove_drift(smoothed, DRIFT_SEC * FS))
    if found is None:
        return None
    start, period = found
    x = remove_drift(smoothed, period)  # keeps setup movement out of the first and last reps
    weights = axis_weights(x, start, period)
    if not weights.any():
        return None
    edge = int(EDGE * period)
    results = []
    for template in phase_templates(x, weights, start, period):
        score, energy = match_curve(x, template, weights, edge)
        run = chain(pick(score, energy, period), period)
        results.append((extend(run, score, energy, period), run, score, energy))
    results.sort(key=lambda r: len(r[0]), reverse=True)
    reps, run, score, energy = results[min(1, len(results) - 1)]
    if not reps:
        return None

    def on_grid(a, fill):
        a = a[edge:edge + x.shape[1]]
        return np.pad(a, (0, x.shape[1] - len(a)), constant_values=fill)

    first, end = max(0, reps[0] - edge), min(x.shape[1], reps[-1] - edge + period)
    power = (x[:, first:end] ** 2).mean(axis=1)
    return {"first": first, "end": end, "period": period, "starts": [max(0, r - edge) for r in reps],
            "size": np.sqrt([power[:3].sum(), power[3:].sum()]), "cutoff": edge_cutoff(score, run),
            "offset": 0, "score": on_grid(score, -1), "energy": on_grid(energy, 0)}


def find_runs(smoothed, offset=0, extra=False):
    """The best run, then the same again in what's left before and after it, in order of time."""
    run = find_run(smoothed)
    if run is None:
        return []
    run["offset"] = offset
    if len(run["starts"]) < MIN_RUN:
        return [] if extra else [run]
    return (find_runs(smoothed[:, :run["first"]], offset, True) + [run]
            + find_runs(smoothed[:, run["end"]:], offset + run["end"], True))


def gap(a, b):
    """Samples between two runs."""
    if a["offset"] > b["offset"] or (a["offset"] == b["offset"] and a["first"] > b["first"]):
        a, b = b, a
    return b["offset"] + b["first"] - a["offset"] - a["end"]


def same_set(run, main):
    """The rest of a set that was paused for a moment."""
    ratio = run["size"] / (main["size"] + 1e-12)
    period = run["period"] / main["period"]
    return (1 / SAME_PERIOD < period < SAME_PERIOD and gap(run, main) < main["period"]
            and np.all((ratio > 1 / SAME_SIZE) & (ratio < SAME_SIZE)))


def other_side(run, main):
    return (1 / SIDE_PERIOD < run["period"] / main["period"] < SIDE_PERIOD
            and np.any(run["size"] >= SIDE_SIZE * main["size"]))


def split_sides(reps):
    """Both sides do about the same reps, so the switch is where the runs balance best."""
    cut = min(range(1, len(reps) + 1), key=lambda i: abs(sum(reps[:i]) - sum(reps[i:])))
    return [sum(reps[:cut]), sum(reps[cut:])] if cut < len(reps) else [sum(reps)]


def reps_per_side(sides):
    """A side the watch can't see counts far too few."""
    if len(sides) == 2 and 2 * min(sides) >= max(sides):
        return (sum(sides) + 1) // 2
    return max(sides)


def count(data, per_side=False):
    grid, smoothed = clean(data)
    runs = [] if smoothed is None else find_runs(smoothed)
    if not runs:
        return None
    main = max(runs, key=lambda r: len(r["starts"]))
    belongs = other_side if per_side else same_set
    runs = [r for r in runs if r is main or belongs(r, main)]
    reps = [len(r["starts"]) for r in runs]
    sides = split_sides(reps) if per_side else [sum(reps)]

    score, energy = np.full(len(grid), np.nan), np.zeros(len(grid))
    for r in sorted(runs, key=lambda r: -len(r["score"])):
        part = slice(r["offset"], r["offset"] + len(r["score"]))
        score[part], energy[part] = r["score"], r["energy"]
    return {"reps": reps_per_side(sides), "sides": sides, "period": main["period"], "cutoff": main["cutoff"],
            "spans": [(r["offset"] + s, r["period"]) for r in runs for s in r["starts"]],
            "score": score, "energy": energy, "grid": grid}


def count_steps(accel):
    """Steps from the bounce in the size of the acceleration, whatever way the wrist is turned."""
    if len(accel) < 10:
        return 0
    seconds = (accel[:, 0] - accel[0, 0]) / 1e9
    size = np.interp(np.arange(0, seconds[-1], 1 / FS), seconds, np.linalg.norm(accel[:, 1:], axis=1))
    bounce = smooth(size, 5) - smooth(size, FS)
    win, hop = int(STEP_WINDOW_SEC * FS), int(STEP_HOP_SEC * FS)
    if len(bounce) < win:
        return 0
    steps = 0.0
    for now in range(0, len(bounce) - hop + 1, hop):
        if bounce[max(0, now - hop // 2):now + hop + hop // 2].std() < MIN_BOUNCE:
            continue
        start = min(max(0, now + hop // 2 - win // 2), len(bounce) - win)
        part = bounce[start:start + win]
        ac = autocorr(part[None], *STEP_LAGS)[0]
        i = np.arange(1, len(ac) - 1)
        peaks = i[(ac[i - 1] < ac[i]) & (ac[i] >= ac[i + 1])]
        if not len(peaks) or ac[peaks].max() < STEP_MATCH:
            continue
        lag = STEP_LAGS[0] + next(p for p in peaks if ac[p] >= 0.5 * ac[peaks].max())
        steps += hop / lag if lag <= MAX_STEP_LAG else 2 * hop / lag
    return round(steps)


def plot(sets, out):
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
            grid, score, spans = result["grid"], result["score"], result["spans"]
            starts = [s for s, _ in spans]
            for s, length in spans:
                for ax in row:
                    ax.axvspan(grid[s], grid[min(s + length, len(grid) - 1)],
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

        time = datetime.strptime(path.name[:15], "%Y%m%d-%H%M%S").strftime("%d %b %H:%M")
        labels = meta.get("labels", "").replace(";", ", ") or "no label"
        verdict = "✓" if counted == real else f"off by {counted - real:+d}"
        row[0].set_title(f"{time}  {labels}  |  real reps: {real}", loc="left", fontweight="bold", fontsize=11)
        sides = f" ({' + '.join(map(str, result['sides']))})" if result and len(result["sides"]) > 1 else ""
        row[2].set_title(f"counted {counted}{sides} (real {real})  {verdict}", loc="left", fontsize=11,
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

    sets, by_exercise, by_label = defaultdict(list), defaultdict(list), defaultdict(list)
    lifts, walks = [], []
    print(f"{'file':48} {'real':>4} {'count':>5}")
    for path in sorted(args.folder.rglob("*.csv")):
        meta, data = load(path)
        if not any(len(d) for d in data.values()):
            continue
        if "distance_m" in meta:
            meters, steps = int(meta["distance_m"]), count_steps(data["a"])
            walks.append(f"{path.name[:48]:48} {meters:5} m {steps:5} steps {meters / max(steps, 1):5.2f} m/step")
            continue
        result = count(data, meta.get("per_side") == "true")
        counted, real = (result["reps"] if result else 0), int(meta["actual_reps"])
        print(f"{path.name[:48]:48} {real:4} {counted:5}")
        sets[path.parent].append((path, meta, data, result))

        by_exercise[meta["exercise_name"]].append(counted - real)
        if real == 0:  # "Not lifting"
            continue
        lifts.append(counted - real)
        labels = [label for label in meta.get("labels", "").split(";") if label]
        if real <= LOW_REPS:
            labels.append(f"Low reps (1-{LOW_REPS})")
        for label in labels or ["No label"]:
            by_label[label].append(counted - real)

    print("\nerror is the average number of reps off; bias below 0 means it counts too few")
    print_scores("exercise", sorted(by_exercise.items()) + [("ALL LIFTS", lifts)])
    print_scores("label", sorted(by_label.items()))
    if walks:
        print("\ndistance\n" + "\n".join(walks))
    if args.plot:
        for folder, items in sets.items():
            plot(items, folder / f"plot_{folder.name}.png")


if __name__ == "__main__":
    main()
