---
title: Count each word
lesson: collections-maps
minutes: 5
needs: collections-basics, for-each, lambda-basics, maps, new-objects, program-structure, static-methods
---
@@prompt
Finish `static Map<String, Integer> countWords(List<String> words)` in `Main.java`: a map from each word to how many times it appears. `merge` or `getOrDefault` makes this short (see *The methods that save you code*).
You'll need merge, computeIfAbsent and iterating maps and `merge` (see *The methods that save you code*).
@@checks
counts words: each word maps to its number of appearances
empty list: no words gives an empty map
@@hint
Start with an empty `HashMap` and add one for each word.
@@hint
`counts.merge(word, 1, Integer::sum)` adds 1, starting from 1 for a new word.
@@hint
`for (String word : words) counts.merge(word, 1, Integer::sum); return counts;`
@@explanation
`merge(key, 1, Integer::sum)` puts `1` for a new key and otherwise combines the old count with `1`. `counts.put(word, counts.getOrDefault(word, 0) + 1)` does the same in a longer way.
