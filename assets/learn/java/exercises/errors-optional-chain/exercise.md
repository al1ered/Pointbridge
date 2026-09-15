---
title: A chain of maybe-null getters
lesson: errors-optional
minutes: 12
needs: boolean-logic, lambda-basics, optional, program-structure, static-methods
---
@@prompt
`Client.java` (given) models `Client.connection()` (may be `null`), `Connection.server()` (may be `null`) and `Server.name()` (may be `null` or blank).

Write `static Optional<String> serverName(Client client)` in `Main.java`: the server's name, stripped of surrounding spaces, or empty if the client is `null`, anything along the chain is `null`, or the name is blank. Use `Optional` rather than nested `if`s.

You'll need `Optional.ofNullable` (see *Chains that might break anywhere*).
@@checks
full chain: a complete chain gives the stripped name
missing links: a null client, connection, server or name gives empty
blank names: a blank name gives empty
@@hint
`Optional.ofNullable(client).map(Client::connection).map(Client.Connection::server)...`
@@hint
Finish with `.map(Client.Server::name).map(String::strip).filter(n -> !n.isEmpty())`.
@@explanation
Each `map` returns empty as soon as a getter yields `null`, so the chain handles every missing link in one expression. `filter` drops the blank name at the end.
