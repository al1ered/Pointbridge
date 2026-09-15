---
title: A default method
lesson: oop-defaults
minutes: 5
needs: access-modifiers, default-methods, interfaces, string-case, string-concat
---
@@prompt
`Named.java` is an interface with one abstract method, `String name()`. Finish its **default** method `String shout()`: the name in upper case followed by `!`, so a name of `"steve"` shouts `"STEVE!"`. Every class that implements `Named` gets `shout` for free.
You'll need default methods in interfaces and `toUpperCase`.
@@checks
shouts the name: shout() is the upper-case name plus !
@@hint
A default method can call the interface's abstract methods.
@@hint
Call `name()`, then `toUpperCase()`, then add `"!"`.
@@hint
`return name().toUpperCase() + "!";`
@@explanation
`shout` is written once in the interface and works for every implementation, because it only relies on `name()`, which each class provides.
