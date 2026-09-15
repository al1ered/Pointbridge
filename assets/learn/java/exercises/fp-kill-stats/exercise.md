---
title: Kill statistics with streams
lesson: fp-streams
minutes: 15
needs: boolean-logic, collections-basics, comparators, lambda-basics, maps, primitive-types, program-structure, static-methods, streams
---
@@prompt
`Kill.java` (given) is `record Kill(String player, String weapon, double distance)`. In `Main.java` write:

- `static long longShots(List<Kill> kills, double minDistance)` — how many kills were at `minDistance` or further.
- `static Map<String, Long> killsByWeapon(List<Kill> kills)` — kill count per weapon.
- `static String topPlayer(List<Kill> kills)` — the player with the most kills; on a tie, the name that comes first alphabetically; `""` for no kills.

You'll need `collect`, `count`, `filter` and `min` (see *Collectors*, *Common steps* and *Building comparators* in *Comparable and Comparator*).
@@checks
long shots: kills at or beyond the distance are counted
per weapon: each weapon's kills are counted
top player: the player with the most kills wins
ties and empty: ties pick the alphabetically first name and no kills give an empty string
@@hint
`longShots` is `filter` + `count()`. `killsByWeapon` is `Collectors.groupingBy(Kill::weapon, Collectors.counting())`.
@@hint
For `topPlayer`, count per player into a map, then pick the entry with the highest count, breaking ties by name.
@@hint
`kills.stream().filter(k -> k.distance() >= minDistance).count()`, `kills.stream().collect(Collectors.groupingBy(Kill::weapon, Collectors.counting()))`, and for `topPlayer` stream the counts' `entrySet()` and pick with `max` on the count, then the smallest name.
@@explanation
Grouping and counting turn the list into per-key totals in one collector. Choosing the top player is then a max over map entries with a comparator that prefers higher counts and, on ties, earlier names.
