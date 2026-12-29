# LEP protocol

**Regtest.31:** Listed seller-last drafts now expose the buyer's `orderId`
before initiation, just like direct drafts. The wire format is unchanged.
Pass the draft to `journal.initiate(draft, asyncV6 = true)` and publish
only the resulting request. Parsing a historical request preserves its
original event-based identity.

**Regtest.30:** [One random order ID per purchase](docs/protocol/compact-orders.md#order-identity).
The order ID is known during negotiation. The `escrow.init` event ID
authenticates the later request and never replaces the order ID. Upgrade
all participants before starting new orders. Historical requests retain
their original identifiers and signing commitments.

**Regtest.29:** [Admission refusals](docs/protocol/compact-orders.md#admission-refusals)
bind `escrow.update` / `declined` to one initiation. No contract or
payment instruction is issued. A repeat purchase uses a fresh invitation.

**Regtest.28:** [Compact transport](docs/protocol/compact-orders.md) is the
default for all seller-last v6 orders, on Regtest and Testnet3. Wire version
7 changes encoding only. Use `journal.initiate(draft, asyncV6 = true)`.

**Regtest.24:** [Testnet3 seller-last orders](docs/protocol/testnet3.md)
are opt-in. The artifact name retains the experimental Regtest series.

**Regtest.23:** [Seller-last client guide](docs/protocol/escrow-v6-client.md).
`SellerLastRecovery` adds portable, owner-authenticated backups and unsigned
fallback plans. It does not change the regtest.22 order or fee terms.
`NonceJournal.initiate(draft, asyncV6 = true)` opts into
seller-last `OrderRequest` messages for disconnected Regtest. The default
remains v5. Use `prepareMediator` before issuing the contract, then
`authorizeFulfillment` only after checking a live confirmed deposit against
the contract and the approved order. The mediator is required after funding.
Wasm uses BIP-327 deterministic signing for the last nonce contributor;
the native signer uses fresh randomness in that same single action.
The async key path is payout-only. Use the initiator + mediator dispute
leaf for [agreed and disputed refunds](docs/protocol/seller-last-refunds.md)
after 144 confirmations. Both include the committed mediator fee above dust.
The 1,008-block leaf
is an independent emergency mechanism. Do not reinterpret historical orders
or signatures as v6.
`TraderFallback` verifies individual signatures and can bind their
NIP-17 messages to an acceptance ID. It does not broadcast.

`SETTLEMENT_HELD` is a status-only update for an unspent deposit when an
already signed settlement is paused. It grants no signing or payment action.
An earlier signature can still be honored on another chain branch. Trader
notices carry both public witness signatures; the observer reports inclusion.
The retired interactive recovery API is excluded from both release artifacts.
The historical MuSig2 key path still needs its original one-time nonce journal.

The **v6 prototype** `PreauthorizedEscrow` is separate from `OrderRequest`.
Before setup, call `verifyContract` on locally approved terms and an authenticated
mediator confirmation. It reconstructs all keys, leaves, paths and destinations
and returns the local result. `readSetup` verifies a witness-free funding
skeleton; `V6Inbox` performs bounded private loopback discovery.
It uses ordered 3-of-3 MuSig2, 144-block dispute leaves and 1008-block trader
recovery. `Preauthorization` accepts locally reviewed terms and a pinned
funding commitment. Only pass verified NIP-17 inner rumors. Exchange public
nonce messages, never signing handles. Close unused handles on cancellation.
No preauthorization secret nonce is journaled. Loss of an unsigned nonce requires a fresh
attempt with all three signers or an independent script path. Preserve
accepted and abandoned attempt IDs, exact encrypted retries and the approved
outpoint and transaction across restarts in the caller. This API does not
activate a mediator, register a wallet or authorize automatic retries.

```text
Taproot escrow (P2TR)
|-- Key path: initiator + counterparty + mediator (MuSig2)
`-- Script path
    |-- Leaf 1: initiator + mediator (CSV 144)
    |-- Leaf 2: counterparty + mediator (CSV 144)
    `-- Leaf 3: initiator + counterparty (independent signatures, CSV 1008)
```

Regtest.6 adds [v4 payout fee terms](docs/protocol/payout-fees-v4.md) alongside v3.
Regtest.7 exposes `OrderRequest.feeReference()` for encrypted wallet indexes.
It does not change settlement bytes or grant the bot withdrawal authority.

LocalPleb's escrow wire formats, reference implementation and compatibility
vectors. This is a Bitcoin **regtest and Testnet3** prototype. No mainnet
funds. An order can start in a private conversation; no product is required.

## Implementer references

- [LEP-04: seller-last v6 recovery, wire format and signed vectors](docs/protocol/LEP-04.md)
- [Current seller-last v6 exchange](docs/protocol/compact-orders.md#cooperative-exchange)
- [Historical v3 exchange](docs/protocol/escrow-round.md)
- [LEP-01: order coordination](docs/protocol/LEP-01.md)
- [LEP-02: cooperative settlement](docs/protocol/LEP-02.md)
- [LEP-03: reviewed disputes](docs/protocol/LEP-03.md)
- [OpenAPI reference](docs/protocol/openapi-v3.yaml) and [examples](docs/protocol/examples)
- [Public NIP-85 trader ratings from private escrow outcomes](docs/protocol/private-ratings.md)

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
implementation("org.localpleb:lep-protocol-jvm:0.1.0-regtest.31")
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
