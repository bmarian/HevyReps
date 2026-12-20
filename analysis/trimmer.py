"""
Detect periodic segments in a noisy multichannel IMU recording
(sliding-window autocorrelation + hysteresis thresholding).

Usage:  python detect_periodic.py <folder_or_csv> [-o out_dir] [--fs 100]

For every CSV found, writes <name>.png (signals + score + detected segments)
to out_dir (default: <folder>/periodic_plots) and a summary.csv of all segments.
"""
import argparse
import glob
import os
import sys
import numpy as np
import pandas as pd
from scipy.signal import butter, sosfiltfilt, find_peaks


# ----------------------------------------------------------------- loading
def load_imu(path, fs=100.0):
    """Read CSV with '#' metadata and columns sensor,t_ns,x,y,z (sensor in {a,g}).
    Returns uniform time axis t (s) and array (N, 6) = [ax ay az gx gy gz]."""
    df = pd.read_csv(path, comment="#")
    t0 = df.t_ns.min()
    chans = []
    t_lo, t_hi = -np.inf, np.inf
    parts = {}
    for s in df.sensor.unique():
        d = df[df.sensor == s].sort_values("t_ns")
        t = (d.t_ns.values - t0) / 1e9
        parts[s] = (t, d[["x", "y", "z"]].values)
        t_lo, t_hi = max(t_lo, t[0]), min(t_hi, t[-1])
    t_new = np.arange(t_lo, t_hi, 1.0 / fs)
    for s, (t, v) in parts.items():          # resample each sensor to common grid
        chans.append(np.column_stack([np.interp(t_new, t, v[:, i]) for i in range(3)]))
    return t_new, np.hstack(chans)


# --------------------------------------------------------------- core score
def periodicity_score(X, fs, win_s=6.0, hop_s=0.25, pmin=0.8, pmax=2.5, hp_hz=0.2):
    """
    X: (N, C) multichannel signal.
    Per window: autocorrelation summed over channels (energy-weighted, so it is
    independent of sensor orientation), restricted to lags in [pmin, pmax].
    Returns window-center times, score (peak normalized autocorr), period (s).
    """
    sos = butter(2, hp_hz, "highpass", fs=fs, output="sos")
    X = sosfiltfilt(sos, X, axis=0)

    W, H = int(win_s * fs), int(hop_s * fs)
    lo, hi = int(pmin * fs), int(pmax * fs)
    taper = np.hanning(W)[:, None] ** 0.5      # mild taper, reduces edge leakage

    times, score, period = [], [], []
    for s in range(0, len(X) - W + 1, H):
        seg = X[s:s + W]
        seg = (seg - seg.mean(0)) * taper
        F = np.fft.rfft(seg, 2 * W, axis=0)
        ac = np.fft.irfft(F * np.conj(F), axis=0)[:W].sum(1)   # sum over channels
        ac = ac / (W - np.arange(W))                           # unbiased
        ac /= ac[0] + 1e-12
        # require a real local maximum, not just the edge of the lag range
        pk, _ = find_peaks(ac[lo:hi])
        if len(pk):
            k = lo + pk[np.argmax(ac[lo:hi][pk])]
            sc, per = ac[k], k / fs
        else:
            sc, per = 0.0, np.nan
        times.append((s + W / 2) / fs)
        score.append(sc)
        period.append(per)
    return np.array(times), np.array(score), np.array(period)


# ------------------------------------------------------------- segmentation
def hysteresis_segments(t, score, hi_thr, lo_thr, min_dur=3.0, max_gap=1.0):
    """Start a segment when score > hi_thr, end when it drops < lo_thr.
    Merge segments closer than max_gap, drop segments shorter than min_dur."""
    segs, start, active = [], None, False
    for ti, si in zip(t, score):
        if not active and si >= hi_thr:
            active, start = True, ti
        elif active and si < lo_thr:
            segs.append([start, ti]); active = False
    if active:
        segs.append([start, t[-1]])

    merged = []
    for s in segs:
        if merged and s[0] - merged[-1][1] <= max_gap:
            merged[-1][1] = s[1]
        else:
            merged.append(s)
    return [tuple(s) for s in merged if s[1] - s[0] >= min_dur]


# ------------------------------------------------------ threshold calibration
def surrogate_threshold(X, fs, n=20, q=99, seed=0, **kw):
    """Phase-randomize each channel (keeps spectrum, destroys periodic
    structure) and return the q-th percentile of the resulting scores."""
    rng = np.random.default_rng(seed)
    scores = []
    for _ in range(n):
        Xs = np.empty_like(X)
        for c in range(X.shape[1]):
            F = np.fft.rfft(X[:, c])
            ph = rng.uniform(0, 2 * np.pi, len(F)); ph[0] = 0
            Xs[:, c] = np.fft.irfft(np.abs(F) * np.exp(1j * ph), len(X))
        scores.append(periodicity_score(Xs, fs, **kw)[1])
    return np.percentile(np.concatenate(scores), q)


# ------------------------------------------------- boundary refinement (v2)
def _cycle_vec(Z, fs, a, b, n=64):
    """Resample samples [a,b) (seconds) of Z (N,C) to n points, flatten."""
    i0, i1 = int(round(a * fs)), int(round(b * fs))
    if i0 < 0 or i1 > len(Z) or i1 - i0 < 10:
        return None
    seg = Z[i0:i1]
    u = np.linspace(0, 1, len(seg))
    v = np.linspace(0, 1, n)
    return np.column_stack([np.interp(v, u, seg[:, c]) for c in range(Z.shape[1])]).ravel()


def refine_segment(X, fs, seg, period, corr_thr=0.5, max_miss=1, lp_hz=6.0, hp_hz=0.2, verbose=True):
    """
    Cycle-by-cycle template matching.
      1. Build a landmark signal (PC1 of the smoothed, standardized channels).
      2. Find landmarks (one per cycle) inside the confident core `seg`.
      3. Template = mean cycle (landmark to landmark) in the core.
      4. Walk outward from the core one cycle at a time; accept a cycle while
         its correlation with the template stays above corr_thr.
      5. Trim the start back to the true motion onset with an amplitude envelope.
    Returns (start_s, end_s, cycle_table)
    """
    t = np.arange(len(X)) / fs
    Z = sosfiltfilt(butter(2, hp_hz, "highpass", fs=fs, output="sos"), X, axis=0)
    Z = sosfiltfilt(butter(4, lp_hz, "lowpass", fs=fs, output="sos"), Z, axis=0)
    core = (t >= seg[0]) & (t <= seg[1])
    Z = Z / (Z[core].std(0) + 1e-12)                       # per-channel scale from core

    # landmark signal: first principal component of the core
    U, S, Vt = np.linalg.svd(Z[core] - Z[core].mean(0), full_matrices=False)
    pc = (Z - Z[core].mean(0)) @ Vt[0]
    pc = -pc if np.abs(pc.min()) < np.abs(pc.max()) else pc   # landmarks = deep minima
    prom = 0.5 * np.percentile(-pc[core], 95)
    pk, _ = find_peaks(-pc, distance=int(0.6 * period * fs), prominence=prom)
    lm = t[pk]                                              # landmark times
    lm_core = lm[(lm >= seg[0]) & (lm <= seg[1])]
    assert len(lm_core) >= 3, "core too short to build a template"

    # template from core cycles
    cyc = [_cycle_vec(Z, fs, a, b) for a, b in zip(lm_core[:-1], lm_core[1:])]
    cyc = np.array([c for c in cyc if c is not None])
    tmpl = np.median(cyc, axis=0)
    corr = lambda v: np.corrcoef(v, tmpl)[0, 1]

    P = np.median(np.diff(lm_core))
    table = [(a, b, corr(_cycle_vec(Z, fs, a, b))) for a, b in zip(lm_core[:-1], lm_core[1:])]

    def next_landmark(cur, direction):
        """landmark closest to cur +/- P within +/-35%"""
        exp = cur + direction * P
        c = lm[np.abs(lm - exp) < 0.35 * P]
        return c[np.argmin(np.abs(c - exp))] if len(c) else exp   # fall back to expected

    def walk(cur, direction):
        """Step outward cycle by cycle. A cycle that fails the correlation test
        is tolerated (up to max_miss in a row) if a good cycle follows it."""
        best, probe, misses = cur, cur, 0
        while True:
            nxt = next_landmark(probe, direction)
            a, b = (nxt, probe) if direction < 0 else (probe, nxt)
            v = _cycle_vec(Z, fs, a, b)
            if v is None:
                break
            r = corr(v); table.append((a, b, r))
            if r >= corr_thr:
                best, misses = nxt, 0
            else:
                misses += 1
                if misses > max_miss:
                    break
            probe = nxt
        return best

    start = walk(lm_core[0], -1)
    end = walk(lm_core[-1], +1)

    # trim start back to motion onset using RMS envelope of the core-normalized signal
    env = np.sqrt(np.convolve((Z ** 2).sum(1), np.ones(int(0.25 * fs)) / int(0.25 * fs), "same"))
    lvl = 0.55 * np.median(env[core])
    i = int(start * fs)
    lim = max(0, i - int(P * fs))
    while i > lim and env[i] > lvl:
        i -= 1
    onset = max(i / fs, 0.0)
    if verbose:
        for a, b, r in sorted(table):
            print(f"   cycle {a:6.2f} -> {b:6.2f}  corr={r:5.2f}  {'ok' if r >= corr_thr else 'miss'}")
    return min(onset, start), end, sorted(table)


# ------------------------------------------------------------ per-file driver
def process_file(path, out_dir, fs=100.0, verbose=False):
    """Detect periodic segments in one recording, save a PNG, return a list of dicts."""
    import matplotlib
    matplotlib.use("Agg")
    import matplotlib.pyplot as plt

    t, X = load_imu(path, fs)
    kw = dict(win_s=7.0, hop_s=0.25, pmin=0.8, pmax=3.0)
    tc, score, period = periodicity_score(X, fs, **kw)

    thr_noise = surrogate_threshold(X, fs, q=97, **kw)
    hi_thr = max(thr_noise, 0.45)
    lo_thr = 0.6 * hi_thr                      # lenient: favour recall over precision

    coarse = hysteresis_segments(tc, score, hi_thr, lo_thr, min_dur=2.0, max_gap=3.0)
    PAD = 0.5                                   # extra margin, in periods, on both sides
    cand = []                                   # (start, end, period, cycles)
    for s, e in coarse:
        m = (tc >= s) & (tc <= e)
        P = np.nanmedian(period[m])
        try:
            rs, re_, table = refine_segment(X, fs, (s, e), P, verbose=verbose)
            n_ok = sum(r >= 0.5 for _, _, r in table)
            rs, re_ = min(rs, s), max(re_, e)   # refinement may only grow the segment
        except AssertionError:                  # core too short for a template: keep coarse
            rs, re_, n_ok = s, e, 0
        cand.append([max(rs - PAD * P, 0.0), min(re_ + PAD * P, t[-1]), P, n_ok])

    merged = []                                 # merge overlapping / nearby pieces
    for c in sorted(cand):
        if merged and c[0] - merged[-1][1] <= 1.5 * max(c[2], merged[-1][2]):
            merged[-1][1] = max(merged[-1][1], c[1])
            merged[-1][3] += c[3]
            merged[-1][2] = (merged[-1][2] + c[2]) / 2
        else:
            merged.append(c)

    segs, rows = [], []
    for rs, re_, P, n_ok in merged:
        segs.append((rs, re_))
        rows.append(dict(file=os.path.basename(path), start_s=round(rs, 2), end_s=round(re_, 2),
                         duration_s=round(re_ - rs, 2), period_s=round(P, 2), cycles=n_ok))

    # ---- plot: BEFORE (full recording) on top, AFTER (cropped to each segment) below
    name = os.path.splitext(os.path.basename(path))[0]
    n_after = max(len(segs), 1)
    fig, axs = plt.subplots(2 * (1 + n_after), 1, figsize=(11, 3.0 * (1 + n_after) + 1.5),
                            squeeze=False)
    axs = axs[:, 0]
    ylim = [(X[:, 3:].min() * 1.05, X[:, 3:].max() * 1.05),
            (X[:, :3].min() * 1.05, X[:, :3].max() * 1.05)]
    sensors = [(slice(3, 6), "gyro"), (slice(0, 3), "accel")]

    # before
    for r, (cols, lab) in enumerate(sensors):
        axs[r].plot(t, X[:, cols], lw=.7)
        axs[r].set_ylabel(lab); axs[r].set_ylim(ylim[r]); axs[r].set_xlim(0, t[-1])
        for s, e in segs:                      # highlight the detected periodic region
            axs[r].axvspan(s, e, color="g", alpha=.2)
    axs[0].set_title(f"BEFORE: full recording ({t[-1]:.1f}s)", fontsize=10)
    axs[1].set_xlabel("time (s)")

    # after
    if segs:
        for k, (s, e) in enumerate(segs):
            m = (t >= s) & (t <= e)
            a0 = 2 * (k + 1)
            for r, (cols, lab) in enumerate(sensors):
                axs[a0 + r].plot(t[m] - s, X[m][:, cols], lw=.7)
                axs[a0 + r].set_ylabel(lab)           # y-axis left on auto for the cropped view
                axs[a0 + r].set_xlim(0, e - s)
            axs[a0].set_title(f"AFTER: {s:.1f}-{e:.1f}s ({e - s:.1f}s, {rows[k]['cycles']} cycles)",
                              fontsize=10)
            axs[a0 + 1].set_xlabel("time in segment (s)")
    else:
        axs[2].text(.5, .5, "no periodic segment found", ha="center", va="center",
                    fontsize=11, transform=axs[2].transAxes)
        axs[2].axis("off"); axs[3].axis("off")
    fig.suptitle(name, fontsize=10)
    plt.tight_layout()
    os.makedirs(out_dir, exist_ok=True)
    plt.savefig(os.path.join(out_dir, name + ".png"), dpi=110)
    plt.close(fig)
    return rows


# --------------------------------------------------------------------- main
if __name__ == "__main__":
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("path", help="folder of CSV files (or a single CSV)")
    ap.add_argument("-o", "--out", default=None, help="output folder for the PNGs")
    ap.add_argument("--fs", type=float, default=100.0, help="resampling rate (Hz)")
    ap.add_argument("-r", "--recursive", action="store_true", help="also search subfolders")
    a = ap.parse_args()

    if os.path.isdir(a.path):
        pat = "**/*.csv" if a.recursive else "*.csv"
        files = sorted(glob.glob(os.path.join(a.path, pat), recursive=a.recursive))
        base = a.path
    else:
        files, base = [a.path], os.path.dirname(os.path.abspath(a.path))
    out_dir = a.out or os.path.join(base, "periodic_plots")
    files = [f for f in files if os.path.abspath(out_dir) not in os.path.abspath(f)]
    if not files:
        sys.exit(f"no CSV files found in {a.path}")

    all_rows, failed = [], []
    for k, f in enumerate(files, 1):
        try:
            rows = process_file(f, out_dir, a.fs)
            all_rows += rows
            desc = ", ".join(f"{r['start_s']}-{r['end_s']}s" for r in rows) or "none found"
            print(f"[{k}/{len(files)}] {os.path.basename(f)}: {desc}")
        except Exception as ex:           # one bad file shouldn't stop the batch
            failed.append((f, ex))
            print(f"[{k}/{len(files)}] {os.path.basename(f)}: FAILED ({type(ex).__name__}: {ex})")

    pd.DataFrame(all_rows, columns=["file", "start_s", "end_s", "duration_s", "period_s", "cycles"]
                 ).to_csv(os.path.join(out_dir, "summary.csv"), index=False)
    print(f"\nPNGs + summary.csv written to {out_dir}"
          + (f"  ({len(failed)} file(s) failed)" if failed else ""))
