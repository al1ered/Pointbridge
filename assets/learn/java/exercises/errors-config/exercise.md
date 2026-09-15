---
title: A checked config exception
lesson: errors-resources
minutes: 12
needs: access-modifiers, boolean-logic, classes-objects, collections-basics, exceptions, final-fields, if-else, inheritance, new-objects, parse-numbers, primitive-types, program-structure, static-methods, string-concat, string-methods, this-keyword, throw-illegal-argument, try-catch-basics, try-with-resources
---
@@prompt
Write the checked exception `ConfigException` in `ConfigException.java`:

- extends `Exception`,
- constructor `ConfigException(String key, String reason, Throwable cause)` with the message `Bad value for <key>: <reason>`,
- `String key()`.

Then write `static int readInt(Map<String, String> config, String key) throws ConfigException` in `Main.java`:

- a missing key throws `ConfigException` with reason `missing` and no cause,
- a value that isn't a whole number throws `ConfigException` with reason `not a number` and the `NumberFormatException` as cause,
- otherwise returns the number (surrounding spaces allowed).

You'll need checked exceptions, throws and finally (see *catch narrowly* in *Checked, unchecked, throw and catch*).
@@checks
reads numbers: valid values are parsed
missing key: a missing key throws ConfigException with the key and no cause
bad number: a bad value throws ConfigException caused by NumberFormatException
message wording [format]: messages read Bad value for <key>: <reason>
checked exception [structure]: ConfigException is a checked exception
@@hint
`super("Bad value for " + key + ": " + reason, cause);` in the constructor, and keep `key` in a final field.
@@hint
`String value = config.get(key); if (value == null) throw new ConfigException(key, "missing", null);`
@@explanation
A checked exception tells every caller of `readInt` that bad config is an expected situation to handle. Carrying the key as data lets a settings screen highlight exactly which entry is wrong.
