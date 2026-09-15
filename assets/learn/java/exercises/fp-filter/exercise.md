---
title: Filters from predicates
lesson: fp-lambdas
minutes: 12
needs: collections-basics, for-each, functional-interfaces, if-else, lambda-basics, new-objects, program-structure, static-methods, string-case, string-methods
---
@@prompt
In `Main.java` write:

- `static List<String> filter(List<String> items, Predicate<String> keep)` — a new list with only the items `keep` accepts, in order.
- `static Predicate<String> startsWithIgnoringCase(String prefix)` — a predicate for "starts with `prefix`, ignoring case".
- `static Predicate<String> all(List<Predicate<String>> rules)` — a predicate that accepts an item only when **every** rule does (an empty list accepts everything).

You'll need `and`, `startsWith` and `test` (see *Combining* and *Everyday methods* in *Strings and StringBuilder*).
@@checks
filter keeps matches: only accepted items remain, in order
prefix predicate: prefix matching ignores case
all rules must pass: combined predicates require every rule
@@hint
`filter` is a loop that calls `keep.test(item)`.
@@hint
`startsWithIgnoringCase` can return `s -> s.toLowerCase().startsWith(prefix.toLowerCase())`. For `all`, start from `s -> true` and combine with `.and(rule)`.
@@explanation
Predicates are values you can build, combine and pass around. `all` folds the rules together with `and`, starting from a predicate that accepts everything, so an empty rule list naturally accepts everything.
