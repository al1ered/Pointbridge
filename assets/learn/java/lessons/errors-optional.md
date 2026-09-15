---
title: Optional and null-safety habits
minutes: 13
exercises: errors-or-else, errors-nearest, errors-optional-chain
teaches: optional
---
`null` means "no value", but nothing in a type like `Target findTarget()` tells the caller it might return `null`. `Optional<Target>` does: the absence is part of the signature.

```java
Optional<Target> nearest = targets.stream().min(Comparator.comparingDouble(Target::distance));

String label = nearest.map(Target::name).orElse("none");
nearest.ifPresent(t -> aimAt(t));
Target t = nearest.orElseThrow();    // when absence would be a bug
```

### Chains that might break anywhere
`map` and `flatMap` skip the rest as soon as something is empty — no nested `if (x != null)` pyramid:

```java
Optional<String> server = Optional.ofNullable(client.getConnection())
        .map(Connection::getServer)
        .map(Server::getName)
        .filter(n -> !n.isBlank());
```

### Rules of thumb
- Return `Optional` from methods that may have no result. Don't use it for fields or parameters.
- Never return `null` from a method declared to return `Optional`.
- Avoid `optional.get()` without a check; prefer `orElse`, `orElseGet`, `orElseThrow`, `ifPresent`.
- At boundaries you don't control, check early: `Objects.requireNonNull(name, "name")` fails fast with a clear message.

:::modding
Minecraft is full of legitimately-null state: `client.player` and `client.world` are `null` in menus. Guard at the top of a tick handler once (`if (client.player == null) return;`) instead of sprinkling checks everywhere.
:::

:::quiz optional-map
`Optional.ofNullable(null).map(String::valueOf).orElse("x")` — the result?
- [ ] `"null"`
- [x] `"x"`
- [ ] A `NullPointerException`
> `ofNullable(null)` is empty, `map` does nothing on an empty Optional, and `orElse` supplies the fallback.
:::
