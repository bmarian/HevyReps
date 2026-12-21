"""Counts reps by finding each one, instead of trimming a window and counting inside it.

  1. clean     resample gyro + accel to one 50 Hz grid, smooth twice (as the analysis),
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
               is a candidate rep.
  5. chain     keep the longest run of matches without a long gap, so lone matches in setup
               and racking do not count.
  6. extend    grow that run from both ends with a cutoff that follows the noise: when even
               the good reps match poorly (abductor, the wrist barely moves), weaker ones
               are accepted too, if they keep the rhythm and size.

The answer is the second longest run over the 8 templates: one odd template cannot raise it.

Every recording is taken to be a real set: one without reps still gets a count.
Keep in sync with RepCounter.kt.

    python template_count.py recordings [--plot] [-o plots_folder]

With --plot, every plot goes into one folder (default: recordings/match_plots).
"""
import argparse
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
PHASES = 8                   # starting points in the cycle to cut a template at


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


def match_curve(x, template, weights):
    """Normalized cross-correlation of the template at every position, summed over axes."""
    L = template.shape[1]
    t = template - template.mean(axis=1, keepdims=True)
    windows = sliding_window_view(x, L, axis=1)                    # axes x positions x L
    windows = windows - windows.mean(axis=2, keepdims=True)
    num = np.einsum("a,apl,al->p", weights, windows, t)
    den = np.sqrt(np.einsum("a,apl->p", weights, windows ** 2) * np.einsum("a,al->", weights, t ** 2))
    energy = np.sqrt(np.einsum("a,apl->p", weights, windows ** 2) / np.einsum("a,al->", weights, t ** 2))
    return num / (den + 1e-12), energy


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


def extend(reps, score, energy, period):
    """Add reps at both ends of the run, as long as they keep its rhythm and size."""
    if not reps:
        return reps
    reps = list(reps)
    typical = np.median(energy[reps])
    cutoff = np.clip(1 - NOISE_SLACK * (1 - np.median(score[reps])), EXTEND_MIN, MATCH_MIN)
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
    results = []
    for template in phase_templates(x, weights, start, period):
        score, energy = match_curve(x, template, weights)
        reps = chain(pick(score, energy, period), period)
        reps = extend(reps, score, energy, period)
        results.append((reps, score, template))
    results.sort(key=lambda r: len(r[0]), reverse=True)
    reps, score, template = results[min(1, len(results) - 1)]
    score = np.pad(score, (0, x.shape[1] - len(score)), constant_values=-1)
    return {"reps": len(reps), "starts": reps, "period": period, "weights": weights,
            "score": score, "template": template, "grid": grid, "x": x}


def plot(path, meta, result, out):
    import matplotlib
    matplotlib.use("Agg")
    import matplotlib.pyplot as plt

    x, grid, L = result["x"], result["grid"], result["template"].shape[1]
    names = ["gyro x", "gyro y", "gyro z", "accel x", "accel y", "accel z"]
    colors = ["#2a78d6", "#eb6834", "#1baf7a"] * 2
    fig, ax = plt.subplots(3, 1, figsize=(15, 9), sharex=True, gridspec_kw={"height_ratios": [3, 3, 2]})
    for i in range(6):
        row = 0 if i < 3 else 1
        ax[row].plot(grid, x[i], lw=1, color=colors[i], label=f"{names[i]} (weight {result['weights'][i]:.2f})")
    for s in result["starts"]:
        for a in ax[:2]:
            a.axvspan(grid[s], grid[min(s + L, len(grid) - 1)], color="#1baf7a", alpha=0.12, lw=0)
    ax[0].set_ylabel("gyro (cleaned)"); ax[1].set_ylabel("accel (cleaned)")
    ax[0].legend(loc="upper right", fontsize=8, ncol=3); ax[1].legend(loc="upper right", fontsize=8, ncol=3)
    ax[2].plot(grid, result["score"], color="#444", lw=1)
    ax[2].axhline(MATCH_MIN, color="#e34948", ls="--", lw=1)
    ax[2].plot(grid[result["starts"]], result["score"][result["starts"]], "o", color="#e34948", ms=6)
    ax[2].set_ylim(-0.6, 1.05); ax[2].set_ylabel("template match"); ax[2].set_xlabel("seconds")
    for a in ax:
        a.grid(alpha=0.25)
    fig.suptitle(f"{path.name}   |   counted {result['reps']}   |   real {meta.get('actual_reps', '?')}"
                 f"   |   period {result['period'] / FS:.2f}s", fontweight="bold")
    fig.tight_layout()
    fig.savefig(out, dpi=80)
    plt.close(fig)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("folder", type=Path, nargs="?", default="recordings")
    parser.add_argument("--plot", action="store_true", help="save a plot per recording")
    parser.add_argument("-o", "--out", type=Path, default=None,
                        help="folder for the plots (default: <folder>/match_plots)")
    args = parser.parse_args()
    out_dir = args.out or args.folder / "match_plots"
    if args.plot:
        out_dir.mkdir(parents=True, exist_ok=True)
    exact = within = total = error = 0
    print(f"{'file':48} {'real':>4} {'count':>5}")
    for path in sorted(p for p in args.folder.rglob("*.csv") if out_dir.resolve() not in p.resolve().parents):
        meta, data = load(path)
        if not any(len(d) for d in data.values()):
            continue                                               # not a recording
        result = count(data)
        n = result["reps"] if result else 0
        real = meta.get("actual_reps", "?")
        print(f"{path.name[:48]:48} {real:>4} {n:>5}")
        if real.isdigit():
            total += 1
            exact += n == int(real)
            within += abs(n - int(real)) <= 1
            error += abs(n - int(real))
        if args.plot and result:
            plot(path, meta, result, out_dir / f"{path.parent.name}_{path.stem}.png")
    if total:
        print(f"\nexact {exact}/{total}   within 1: {within}/{total}   mean error {error / total:.2f}")
    if args.plot:
        print(f"plots written to {out_dir}")


if __name__ == "__main__":
    main()
