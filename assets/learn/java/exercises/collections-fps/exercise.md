---
title: A sliding FPS window
lesson: collections-special
minutes: 7
---
@@prompt
Write `FpsWindow` in `FpsWindow.java`:

- `FpsWindow(int size)` — how many recent samples to keep (at least 1).
- `void add(double fps)` — adds a sample, dropping the oldest when there are more than `size`.
- `double average()` — the average of the kept samples, `0` when there are none.
- `double min()` — the lowest kept sample, `0` when there are none.
@@checks
average of samples: the average covers all samples while there are fewer than size
drops the oldest: only the newest size samples count
minimum: min reports the lowest kept sample
empty window: average and min are 0 before any sample
@@hint
An `ArrayDeque<Double>` works well: `addLast`, and `pollFirst` when it grows past `size`.
@@hint
Loop over the deque to compute the average and minimum.
@@explanation
A deque holds exactly the recent samples: new ones in at the back, old ones out at the front. Recomputing over at most `size` values is plenty fast for a HUD; a running sum is a nice optimisation if the window is large.
