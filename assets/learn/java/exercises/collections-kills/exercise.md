---
title: Count kills and group them
lesson: collections-maps
minutes: 12
needs: collections-basics, for-each, lambda-basics, maps, new-objects, program-structure, static-methods
---
@@prompt
`Kill.java` (given) is `record Kill(String killer, String weapon)`. In `Main.java` write:

- `static Map<String, Integer> killsByPlayer(List<Kill> kills)` — how many kills each killer has.
- `static Map<String, List<String>> killersByWeapon(List<Kill> kills)` — for each weapon, the killers who used it, in the order the kills happened (a killer can appear more than once).

You'll need `computeIfAbsent` (see *The methods that save you code*).
@@checks
counts per player: each killer's kills are counted
grouping by weapon: each weapon lists its killers in order
empty input: no kills gives empty maps
@@hint
`counts.merge(kill.killer(), 1, Integer::sum)` counts in one call.
@@hint
`groups.computeIfAbsent(kill.weapon(), w -> new ArrayList<>()).add(kill.killer())` groups in one call.
@@explanation
`merge` and `computeIfAbsent` handle the "first time I see this key" case for you, so both maps are one loop and one line each. Any `Map` implementation is fine because maps compare by content.
