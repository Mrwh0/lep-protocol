# LEP protocol

LocalPleb's escrow wire formats, reference implementation and compatibility
vectors. This is a disconnected Bitcoin **regtest** prototype. No mainnet
funds. An order can start in a private conversation; no product is required.

## Implementer references

- [Complete exchange](docs/protocol/escrow-round.md)
- [LEP-01: order coordination](docs/protocol/LEP-01.md)
- [LEP-02: cooperative settlement](docs/protocol/LEP-02.md)
- [LEP-03: reviewed disputes](docs/protocol/LEP-03.md)
- [OpenAPI reference](docs/protocol/openapi-v3.yaml) and [examples](docs/protocol/examples)
- [Private ratings pilot](docs/protocol/private-ratings.md)

## Build

Use JDK 21 and the Gradle wrapper. No Android SDK, client checkout, relay,
database, operator identity or `.env` is required.

```sh
./gradlew localRelease
sha256sum --check --strict release.sha256
./gradlew publishToMavenLocal
```

The standalone mediator consumes the pinned local JVM artifact:

```kotlin
implementation("org.localpleb:lep-protocol-jvm:0.1.0-regtest.2")
```

The LocalPleb client builds these sources as its `:lep` Gradle module using
the client's Android and Apple toolchains. `localRelease` runs the JVM tests
and produces the JVM JAR and a reproducible source ZIP including the license.
The client vendors that ZIP under `lep/` and checks its SHA-256 before use.
`src/commonMain` contains the
protocol, `src/nonWebMain` implements Android, JVM and Apple operations and
`src/wasmJsMain` contains the browser bindings. Only the JVM artifact is
published. Do not add that JAR to the client as well as the source module.

For changes to wire behavior, run the client and mediator vectors before
upgrading. Bump `protocol.version`, the client `lep/build.gradle.kts` pin
and the mediator dependency and digest together. Use the exact output files
for the selected version, not stale builds from the same directory. The
development checkout is mutable; version matching is not a substitute for
reviewing the changes before release.

`publishToMavenLocal` writes to this machine only. No public registry or
network settlement service is configured. Never use fixture keys for funds.

CI runs the reference vectors on JDK 21 and checks both outputs against
`release.sha256`. For a new version build from a clean checkout, review both
artifacts and update the manifest with their exact versioned paths. Pin the
reviewed Git tree in the mediator workflow. CI artifacts are not public releases.
