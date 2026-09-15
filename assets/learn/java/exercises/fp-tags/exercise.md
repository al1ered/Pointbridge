---
title: Every tag, once
lesson: fp-streams
minutes: 7
---
@@prompt
`Waypoint.java` (given) is `record Waypoint(String name, List<String> tags)`. Write `static List<String> allTags(List<Waypoint> waypoints)` in `Main.java`: every tag from every waypoint, **lower-cased**, without duplicates, sorted alphabetically.
@@checks
flattens tags: tags from all waypoints are included
lower case and unique: tags differing only in case appear once, lower-cased
sorted: the result is sorted
@@hint
`flatMap(w -> w.tags().stream())` turns a stream of waypoints into a stream of tags.
@@hint
Then `map(String::toLowerCase)`, `distinct()`, `sorted()`, `toList()`.
@@explanation
`flatMap` is the tool when each element holds several values. Normalising case before `distinct` makes the de-duplication case-insensitive.
