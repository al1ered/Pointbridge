---
title: A text progress bar
lesson: basics-strings
minutes: 8
---
@@prompt
Write `static String bar(int filled, int total)` in `Main.java`. It returns `total` characters between square brackets: `#` for each filled cell and `-` for the rest. `bar(3, 5)` is `[###--]`.

If `filled` is below `0` treat it as `0`, and if it's above `total` treat it as `total`.
@@checks
partly filled: filled cells are # and the rest are -
empty and full: 0 and total give all - and all #
out of range: filled below 0 or above total is clamped
@@hint
Start with `new StringBuilder("[")`, append one character per cell, then append `"]"`.
@@hint
Clamp first: `int shown = Math.max(0, Math.min(total, filled));`
@@explanation
Clamping first keeps the loop simple: each of the `total` cells is `#` while its index is below the clamped count. One `StringBuilder` builds the whole string. `"#".repeat(n) + "-".repeat(total - n)` is a neat alternative.
