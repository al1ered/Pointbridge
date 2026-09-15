---
title: Encapsulation and invariants
minutes: 13
exercises: classes-mana, classes-health, classes-stack
teaches: constants, throw-illegal-argument
---
An **invariant** is a rule that must always hold for an object: health is never above its maximum, a stack never holds more than 64 items. Encapsulation is how you keep invariants true — by making fields `private` and changing them only through methods that check the rules.

```java
public class Health {
    private final int max;
    private int current;

    Health(int max) {
        if (max <= 0) throw new IllegalArgumentException("max must be positive: " + max);
        this.max = max;
        this.current = max;
    }

    void heal(int amount) {
        current = Math.min(max, current + amount);   // can't overheal
    }

    int current() { return current; }
}
```

### Fail fast on bad input
When a caller passes something meaningless (negative damage, a null name), throw `IllegalArgumentException` straight away with a message that says what was wrong. When the arguments are fine but the object is in the wrong state for the call — using an item that's already used up — throw `IllegalStateException` instead. A bug that fails at the call site takes minutes to fix; a bad value discovered three systems later takes hours.

A limit every object shares, like the stack size, is a constant: `static final int MAX = 64;` (the next lesson explains `static`).

### Getters aren't automatic
Don't generate a setter for every field. Expose what callers need (`current()`, `isDead()`), and give them *operations* (`damage`, `heal`) instead of raw setters — then the class decides what's valid.

:::tip
Access levels: `private` (this class), no modifier (this package), `protected` (package and subclasses), `public` (everyone). Start with `private` and open up only when you have a reason.
:::

:::quiz enc-why
Why is `private int current;` with `damage()` and `heal()` better than a public field?
- [ ] Private fields are faster
- [x] The class can enforce rules like "never above max" on every change
- [ ] Public fields can't be read from other classes
> Every change goes through methods that apply the rules, so no caller can put the object into an impossible state.
:::
