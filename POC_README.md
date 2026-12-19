# HevyReps proof of concept: can the watch count reps?

The Wear OS app records raw accelerometer and gyroscope data at 100 Hz for one set at a time. You pick an exercise, tap Start, lift, tap Stop, then enter the real rep count. Each set is saved as a labeled CSV. A first-pass counter shows a live estimate on the watch. `analysis/analyze.py` scores that counter on all your recordings.

No Hevy API calls yet. This only answers "is wrist rep counting good enough?"

## Install on the Galaxy Watch

1. On the watch, go to Settings > About watch > Software and tap Software version 5 times to turn on Developer options.
2. Go to Developer options, turn on ADB debugging and Wireless debugging, then pair with Android Studio (Device Manager > Pair devices using Wi-Fi).
3. Run the `app` configuration on the watch.

## Recording protocol

- Wear the watch on the same wrist every time and note which one.
- Tap Start, get into position, then lift. Tap Stop as soon as the last rep ends. The counter copes with a few seconds of setup, but less is better.
- Aim for at least 5 sets per exercise, mixing rep counts (for example 5, 8, 10, 12, 15) and speeds.
- Enter the true count on the label screen. It starts at the watch's estimate, so only fix it when it's wrong.
- The screen stays on while recording. If the screen turns off, sensor data stops, so don't cover it.
- The swipe-to-close gesture is turned off. Use the back button to cancel a set.

## Get the data off the watch

```
adb pull /sdcard/Android/data/bmarian.hevyreps/files/sets recordings
```

## Score it

```
pip install numpy matplotlib
python analysis/analyze.py recordings --plot
```

For each set, the script prints the real count and what the counter found using the automatic choice, the gyroscope only and the accelerometer only. It then shows the share of sets that were exact and within 1 rep, plus the mean error, for each exercise. `--plot` saves a PNG next to each CSV showing the signal and the peaks counted as reps, which is the fastest way to see why a set was miscounted.

## Tuning

The constants at the top of `analysis/analyze.py` match those in `app/src/main/java/bmarian/hevyreps/reps/RepCounter.kt`. Tune them in Python against your recordings, then copy the winners into the Kotlin file.

A rough bar for "good enough": at least 90% of sets within 1 rep on the main lifts. Below that, try per-exercise settings, a set-start and set-end trim, or a small trained model on your labeled data.
