---
title: Adding without wrapping around
lesson: basics-types
minutes: 10
needs: math-helpers, narrowing-cast, number-literals, overflow, primitive-types, println, program-structure, static-methods, widening
---
@@prompt
A damage counter that overflows turns huge hits into negative numbers. Write `static int safeAdd(int a, int b)` in `Main.java`: it returns `a + b`, but when the true sum is bigger than `Integer.MAX_VALUE` it returns `Integer.MAX_VALUE`, and when it's smaller than `Integer.MIN_VALUE` it returns `Integer.MIN_VALUE`.

You'll need a wider type for the sum, `Math.min`/`Math.max` and a cast back to `int` (see *Converting between numbers* and *The Math class*).
@@checks
normal sums: small positive and negative numbers add normally
clamps at the top: sums past Integer.MAX_VALUE stay at the maximum
clamps at the bottom: sums below Integer.MIN_VALUE stay at the minimum
@@hint
`a + b` has already wrapped by the time you look at it. Do the addition in a wider type.
@@hint
`long sum = (long) a + b;` can hold every possible sum of two ints.
@@hint
Clamp the `long` into the int range and cast back: `return (int) Math.max(Integer.MIN_VALUE, Math.min(Integer.MAX_VALUE, sum));`
@@explanation
Casting one operand to `long` makes the addition happen in 64 bits, where no sum of two ints can overflow. Then clamp with `Math.min` and `Math.max` (or two `if`s) and cast back. `Math.addExact` is the other common tool, but it throws instead of clamping, so you'd need a try/catch.
