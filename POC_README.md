# HevyReps proof of concept: can the watch count reps?

The Wear OS app records raw accelerometer and gyroscope data at 100 Hz for one set at a time. You pick a training day and an exercise, tap Start, lift, tap Stop, then enter the real rep count. Each set is saved as a labeled CSV. A first-pass counter shows a live estimate on the watch. `analysis/analyze.py` scores that counter on all your recordings.

No Hevy API calls yet. This only answers "is wrist rep counting good enough?"

## Install on the Galaxy Watch

1. On the watch, go to Settings > About watch > Software and tap Software version 5 times to turn on Developer options.
2. Go to Developer options, turn on ADB debugging and Wireless debugging, then pair with Android Studio (Device Manager > Pair devices using Wi-Fi).
3. Run the `app` configuration on the watch.

## Recording protocol

- Wear the watch on the same wrist every time and note which one.
- If two of you share the watch, add each name as a label. Labels you typed stay ticked from set to set and show above Start, so when you pass the watch over, untick one name and tick the other. Built-in labels reset after every set.
- Tap Start, stay still for 2 to 3 seconds, then lift. Stay still again before tapping Stop.
- Count the reps yourself and ignore the live estimate. The label screen starts at 0; turn the bezel or tap + and − to set the count.
- Also tick a label if the set was unusual. Low-rep sets (1 to 4) are grouped automatically.
- After saving, the app goes back to the same exercise, ready for the next set. Use the back button to pick another one.
- For each exercise, aim for one normal set, one with 1 to 4 reps, and one with an uneven pace or a messy start.
- Also record a few "Not lifting" sets (walking, drinking, loading plates) and save them with 0 reps.
- The swipe-to-close gesture is turned off. Use the back button to cancel a set; it asks first.

## Adding labels and exercises

On the watch, use "Add label" on the label screen or "Add exercise" at the bottom of a training day. To build them in, add a line to `DEFAULT_LABELS` or `TRAINING_DAYS` in `app/src/main/java/bmarian/hevyreps/data/Exercises.kt`.

## Keeping the app open

The screen stays on while the app is open, which uses more battery. Covering the screen or pressing the side button can still turn it off, and sensor data may stop if that happens mid-set. If the watch has a PIN lock, taking it off locks it. The app asks to show above the lock screen, but try this before the gym.

## Get the data off the watch

```
adb pull /sdcard/Android/data/bmarian.hevyreps/files/sets/. incoming
robocopy incoming recordings /E /XC /XN /XO
```

Both the watch and `recordings` keep one folder per exercise. The second command adds only new sets. Don't pull straight into `recordings`: some names and rep counts were corrected there, and the watch still has the old versions.

To fix a set, edit the `#` lines at the top of its CSV. Leave the file name alone, even if it shows the old rep count, so the set isn't added again as a duplicate.

## Score it

```
pip install numpy matplotlib
python analysis/analyze.py recordings --plot
```

For each set, the script prints the real count and what the counter found using the automatic choice, the gyroscope only and the accelerometer only. It then shows the share of sets that were exact and within 1 rep, plus the mean error, for each exercise and label. `--plot` saves a PNG next to each CSV showing the signal and the peaks counted as reps, which is the fastest way to see why a set was miscounted.

## Tuning

The counter first finds the stretch of the recording that repeats best (shaded in the plots), then counts peaks there, so setup and racking are mostly ignored. It uses whichever sensor gives the more regular reps. It needs at least 4 seconds of data and a repeating pattern, so sets of 1 to 3 reps are unreliable.

The constants at the top of `analysis/analyze.py` match those in `app/src/main/java/bmarian/hevyreps/reps/RepCounter.kt`. Tune them in Python against your recordings, then copy the winners into the Kotlin file.

A rough bar for "good enough": at least 90% of sets within 1 rep on the main lifts. Below that, try per-exercise settings, a set-start and set-end trim, or a small trained model on your labeled data.
