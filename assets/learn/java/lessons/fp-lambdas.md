---
title: Functional interfaces and lambdas
minutes: 13
exercises: fp-at-least, fp-filter, fp-pipeline
teaches: functional-interfaces, lambda-capture
---
A **functional interface** has exactly one abstract method. A **lambda** is a short way to write an implementation of one:

```java
Predicate<String> isLong = s -> s.length() > 10;
Function<Integer, String> label = n -> n + " kills";
Supplier<Long> now = () -> System.currentTimeMillis();
Consumer<String> log = msg -> System.out.println("[nil] " + msg);
Runnable tick = () -> counter++;      // only allowed for fields, see below
```

The ones in `java.util.function` cover most needs: `Predicate<T>` (test), `Function<T, R>` (transform), `Supplier<T>` (produce), `Consumer<T>` (use), `BiFunction`, `UnaryOperator`, plus primitive versions like `IntPredicate` that avoid boxing.

Call the one method to run it: `isLong.test("hello")`, `label.apply(3)`, `now.get()`, `log.accept("hi")`.

### Combining
Many have default methods for composition, and `Function.identity()` is the function that returns its input unchanged — a handy starting point:

```java
Predicate<String> ok = notBlank.and(isShort).negate();
Function<Double, Double> step = scale.andThen(clamp);
```

### Capturing variables
A lambda can use local variables from the surrounding method only if they're **effectively final** (never reassigned). Fields are fine. To count inside a lambda, use an `AtomicInteger` (`next.getAndIncrement()` returns the value, then adds one) or an `int[] count = {0}` holder, or better, restructure so you don't need to.

### Lambdas are objects
Every lambda expression that captures something allocates an object when it's evaluated. In a per-frame loop, that's garbage every frame (unit 10).

:::quiz lambda-capture
Why doesn't `int hits = 0; list.forEach(x -> hits++);` compile?
- [ ] `forEach` can't take lambdas
- [x] `hits` is reassigned, so it isn't effectively final
- [ ] `int` can't be used in lambdas
> Lambdas capture the value of local variables, so Java only allows captures of variables that never change.
:::
