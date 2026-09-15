---
title: The module manager
lesson: project-modules
minutes: 20
needs: access-modifiers, boolean-logic, classes-objects, collections-basics, comparators, compound-assignment, enums, final-fields, for-each, if-else, lambda-basics, maps, new-objects, optional, primitive-types, static-methods, string-case, string-concat, string-methods, throw-illegal-argument
---
@@prompt
`Module.java` (given) has `name()`, `category()`, `isEnabled()`, `setEnabled(boolean)`, `toggle()`, `key()` and `setKey(int)` (`-1` means unbound).

Write `ModuleManager` in `ModuleManager.java`:

- `void register(Module module)` — a second module with the same name **ignoring case** throws `IllegalArgumentException`.
- `Optional<Module> find(String name)` — by name, ignoring case and surrounding spaces.
- `boolean toggle(String name)` — toggles the module and returns its new state; unknown names throw `IllegalArgumentException`.
- `int onKey(int key)` — toggles every module bound to `key` and returns how many it toggled (`-1` never matches).
- `List<Module> enabled()` — enabled modules sorted by name, ignoring case.
- `Map<String, List<String>> byCategory()` — category → module names sorted (ignoring case), with categories in sorted order.

You'll need `orElseThrow` and `String.CASE_INSENSITIVE_ORDER` (see *Case-insensitive order*).
@@checks
register and find: modules are found by name ignoring case and spaces
duplicates rejected: registering the same name twice throws
toggle by name: toggle flips a module and returns its state
keybinds: a key toggles every module bound to it and unbound modules never match
enabled list: enabled modules are sorted by name
by category: modules are grouped by sorted category with sorted names
@@hint
Keep a `LinkedHashMap<String, Module>` keyed by lower-cased name.
@@hint
`enabled()` can filter the values and sort with `Comparator.comparing(Module::name, String.CASE_INSENSITIVE_ORDER)`. `byCategory` fits a `TreeMap<String, List<String>>`.
@@explanation
A lower-cased key gives case-insensitive lookups and duplicate detection in one place. Everything else is a view computed from the registry, sorted consistently, so every part of the UI shows modules in the same order.
