---
title: Conditions, switch and loops
minutes: 10
exercises: basics-clamp, basics-difficulty
---
### if, else and the ternary
`if`/`else` needs a `boolean`, never a number. For picking between two values, the conditional operator is shorter: `int shown = hp > 0 ? hp : 0;`.

### Switch expressions
Modern Java's `switch` with arrows is an **expression**: it produces a value, has no fall-through, and the compiler checks you covered every case of an enum.

```java
double multiplier = switch (difficulty) {
    case "easy" -> 0.5;
    case "normal" -> 1.0;
    case "hard" -> {
        log("hard mode");
        yield 1.5;          // yield returns a value from a block
    }
    default -> 1.0;
};
```

The old colon form (`case "easy": ... break;`) still works but falls through into the next case when you forget `break`.

### Loops
- `for (int i = 0; i < n; i++)` when you need the index.
- `for (Item item : items)` when you don't.
- `while (condition)` when you don't know how many rounds.
- `break` leaves the loop, `continue` skips to the next round. A **label** (`outer:`) lets you break out of an outer loop from inside an inner one.

```java
outer:
for (int y = 0; y < height; y++) {
    for (int x = 0; x < width; x++) {
        if (isDiamond(x, y)) {
            found = true;
            break outer;
        }
    }
}
```

:::tip
Compare `String`s with `.equals`, and use `equalsIgnoreCase` or `toLowerCase()` when case shouldn't matter. `switch` on strings uses `equals` for you.
:::

:::quiz flow-continue
How many lines does this print? `for (int i = 0; i < 4; i++) { if (i % 2 == 0) continue; System.out.println(i); }`
- [ ] 4
- [x] 2
- [ ] 0
> `continue` skips the print for 0 and 2, so only 1 and 3 are printed.
:::
