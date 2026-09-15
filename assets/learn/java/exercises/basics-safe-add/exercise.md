---
title: Adding without wrapping around
lesson: basics-types
minutes: 7
---
@@prompt
A damage counter that overflows turns huge hits into negative numbers. Write `static int safeAdd(int a, int b)` in `Main.java`: it returns `a + b`, but when the true sum is bigger than `Integer.MAX_VALUE` it returns `Integer.MAX_VALUE`, and when it's smaller than `Integer.MIN_VALUE` it returns `Integer.MIN_VALUE`.
@@checks
normal sums: small positive and negative numbers add normally
clamps at the top: sums past Integer.MAX_VALUE stay at the maximum
clamps at the bottom: sums below Integer.MIN_VALUE stay at the minimum
@@hint
`a + b` has already wrapped by the time you look at it. Do the addition in a wider type.
@@hint
`long sum = (long) a + b;` can hold every possible sum of two ints.
@@hint
Compare the `long` sum with `Integer.MAX_VALUE` and `Integer.MIN_VALUE`, then cast back.
@@explanation
Casting one operand to `long` makes the addition happen in 64 bits, where no sum of two ints can overflow. Then clamp and cast back. `Math.addExact` is the other common tool, but it throws instead of clamping, so you'd need a try/catch.
