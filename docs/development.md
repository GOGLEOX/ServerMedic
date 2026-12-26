# Development

You need a Java 17 JDK. ForgeGradle downloads anything else it needs.

- `./gradlew build` compiles, runs the tests and puts the server jar in `build/libs`
- `./gradlew runServer` starts a server in `run/server`. Accept the EULA there first
- `./gradlew runClient` starts a client

The jar in `build/dev-libs` only works in a development setup. Minecraft, Forge and mod versions are set in `gradle.properties`.

Most of the code doesn't touch Minecraft, so it can be tested without starting a game. The parts that do are the entry point `ServerMedic`, the commands, and the classes that read the world.
