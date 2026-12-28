# LEP-02: cooperative release (regtest prototype)

For seller-last v6 use the [compact exchange](compact-orders.md#cooperative-exchange)
and [three-signer settlement rules](seller-last-settlement.md).
The historical two-signer exchanges below do not authorize a v6 release.

Payment comes only from an external Bitcoin wallet. The counterparty's partial
is a real authorization of one exact transaction, not just a status.
LEP-01 slash text never signs. In local regtest v3, **Sign & release**
signs the payout and explicitly authorizes its broadcast. Legacy release
requests remain intent only. See the [complete round](escrow-round.md).

For regtest agent orders, reconstruct the counterparty payout or initiator refund
from the saved authenticated order as described in [LEP-01](LEP-01.md).
Do not accept a different destination supplied by the coordinator.

Before a local signing action, each client queries the read-only loopback
adapter in the LocalPleb client repository (`scripts/serve_wasm.py`). The adapter checks disconnected regtest,
uses `gettxout` including mempool spends and rejects a changing chain tip.
The client checks the funding txid, index, exact script and amount, inclusion
height, minimum confirmations and CSV maturity for claims. An unavailable
source blocks signing before nonce consumption. This is independent of the
mediator response, not independent consensus: both may use the same node.
Never expose wallet RPC credentials to Wasm or Android. See the client runbook for setup.
Any change invalidates prior approval. Require durable, single-use signing
sessions safe under interruption and replay. Never send secret nonces or
private keys to the coordinator. Report broadcast and confirmation separately.

## Implemented

### V3: public nonce at initiation

The initiator generates a fresh seed and calls the platform MuSig2 library
with the order signing key and no message digest. Persist the protected
seed before sending `escrow.init`; never publish the intermediate draft.
The final rumor ID remains the order ID. To avoid a circular dependency,
v3 derives keys using a separate reference: tagged hash
`LocalPleb/AgentEscrow/v3` over the 32 session bytes followed by the UTF-8
canonical init JSON through `DisputeBlocks` (without the three new fields).
Keep the authenticated initiation for recovery: the final ID alone is not
the key reference. V1 and v2 retain their original derivations.

The mediator pins the first confirmed revision and includes the unsigned
payout plan in that confirmation. `TxId` identifies the deposit and
`SettlementTxId` the proposed payout. Both traders can reconstruct the plan.
The initiator sends nothing after external funding until a deliberate action.
The counterparty signs only after verifying the mediator reference, exact
plan and initiator nonce. The mediator verifies the contribution against
the original initiation, including after restart. Do not regenerate a new
offer on expiry, lost funding or a replacement outpoint. Recovery requires
a new session; the automated replacement flow is not implemented.

### Shared settlement rules

For a confirmed local agent order priced in exact sats, the operator can
construct a PSBT containing a version 2 transaction with one funding input and one
counterparty P2TR output. Sequence is `0xfffffffd`, locktime zero, sighash DEFAULT.
The fee is 222 sats (111 vB at 2 sat/vB). No change, operator fee or extra
output. Reject outputs below 330 sats. No proposal for legacy fixtures,
example prices or unavailable inputs.

The loopback-only diagnostic `GET /v1/regtest/{id}/{amount}/release-preview`
returns the unsigned plan for the stored funded, fulfilled or release-requested
outpoint. It does not change state, send messages or reserve a nonce.
Confirmation, counterparty `/fulfilled` and initiator `/release` each advance the order revision.
Only for legacy agent orders (including `localpleb-escrow-init-v1`), the encrypted
`escrow.update` is followed by a distinct `escrow.proposal` message with
`Action`, `Revision`, `FundingTxId`, `Vout`, `InputSat`, `FeeSat`, `PayoutSat`,
`Destination`, `TxId`, `UnsignedTx` (hex) and base64 `PSBT`. Decode `UnsignedTx`
with `decoderawtransaction` and compare it to the PSBT's unsigned transaction.
The transaction ID is prospective, not a receipt.
Legacy status recovery also returns the proposal in those three phases to the requester.
A preview alone never generates a nonce or signs.

## Signing messages

The following field names apply to `escrow.init` orders. Existing agent
orders keep `Buyer`, `Seller`, `BuyerNonce` and `SellerSat` on the wire.
These correspond to `Initiator`, `Counterparty`, `InitiatorNonce` and
`PayoutSat`. Never rename the original derivation labels (`buyer`, `seller`,
`operator`, `seller-payout`, `buyer-refund`) or reorder the keys. A change
there would produce different addresses. The CSV names are role-based;
`--funder-wallet` selects an existing local wallet alias, not a protocol
role. The wallet's npub must match the authenticated initiator.

Use the order's three NIP-17 recipients in initiator, counterparty, operator order,
the original order `e` tag, `localpleb-regtest-chat` marker and, for listed
orders only, the listing subject. Direct v3 has no listing or `ListingId`;
the canonical initiation without that field determines the key reference.
All copies contain the same literal JSON. Both clients rebuild
the proposal (bitcoin-kmp on native, scure on Wasm) and compare the exact
bytes, amount, fee, payout, txid and PSBT. The operator also rechecks its
chain observation. Do not infer the sender from the JSON.

1. **Historical external funding (v2 only)**: pay the contract QR from an external wallet.
   With chat unlocked and inbox replay complete, the originating installation
   checks the mediator confirmation and derives the unsigned settlement locally.
   It persists fresh secret nonce material before publishing one visible
   `Type: escrow.fund`. There is no automatic payment, signature, standalone
   proposal or nonce button. Fields: `FundingTxId`, `Vout`, `InputSat`, `UnsignedTx`,
   `OrderId`, `Revision`, `SessionId` (random 32-byte hex), `ExpiresAt`
   (Unix seconds, 24-hour coordination window), `TxId`, `Destination`,
   `PayoutSat`, `FeeSat`, `PSBT` and `PublicNonce` (66-byte hex). No `Commands`.
   A public nonce is not a signature. Only a mediator `ready` update referencing
   this exact offer and session enables signing. `Validation.PartialSignatures`
   is zero; nonce verification checks point encoding, not possession of a secret.
   `FundingTxId` identifies the confirmed deposit; `TxId` identifies the proposed
   payout. The PSBT is for the payout only. For older orders the explicit
   **Share public nonce** tool sends `escrow.nonce` without the four funding fields.
2. **Sign & fulfill** after delivery: the counterparty approves that exact payout,
   generates and consumes an independent nonce immediately, and publishes
   `Type: escrow.fulfilled` with the same terms. `InitiatorNonce` echoes the
   initiator's nonce, `PublicNonce` is now the counterparty's, `PartialSignature` is
   a detached 32-byte BIP-327 signature, and `Commands` is absent. The PSBT
   remains unsigned; these are not BIP-373 PSBT fields. Retries use the
   same rumor, not another signing attempt.
3. The operator persists the initiator wrap reference, requires the matching
   authenticated counterparty and live revision, verifies the partial against
   the tweaked aggregate key, then reports `fulfilled`, referencing that signed
   contribution with `PartialSignatures: 1` and `CounterpartySignature: verified`.
   Neither this update nor the partial is a completed spend. The initiator must
   check delivery independently. Expiry limits protocol acceptance, not
   cryptographic validity of signatures already shared.

## V3 release and settlement

Only the initiator may release from `FULFILLED`. The client matches the
mediator's authenticated `Reference` to the counterparty rumor, reconstructs
the original confirmed proposal (one revision earlier) and verifies the
partial before consuming the local seed. It aggregates the partials and
verifies the BIP-340 signature against the tweaked escrow output key.
`escrow.release` includes `OrderId`, `Revision`, `SessionId`, `Reference`,
`TxId` and `SignedTx`. A retry uses the encrypted saved rumor, not a new
signature. Any holder of this final transaction can broadcast it.

The local mediator checks the authorization, live funding coin, exact
transaction and single DEFAULT witness. It persists the encrypted release
before checking mempool acceptance and submitting that transaction to the
disconnected node. On restart it checks for the same payout first. The
mediator reports `escrow.broadcast` at zero confirmations and
`escrow.completed` once mined. `SettlementTxId` and `SettlementConfirmations`
refer to the payout; `TxId` and `Confirmations` describe the original deposit.
The mediator never mines blocks or signs on a trader's behalf.

To exercise the entire path with a separate, disposable regtest node, build
the wallet-enabled Core binaries in `build/escrow-wallet-core/bin` and run
`LOCALPLEB_CORE_TEST=1 ./gradlew :serverApp:test --tests '*KeyPathRegtestTest'`.

## V3 cooperative refund

From `ready` the counterparty chooses one signing action. For a refund,
rebuild the spend from the same verified input and fee, replacing the sole
output with the order-derived initiator refund script. `escrow.refund` has
the same contribution fields as `escrow.fulfilled`, but uses `RefundSat`
instead of `PayoutSat`. Its partial must verify against the refund sighash.
Neither an unsigned slash command nor an old request is a valid contribution.

The first valid contribution commits the mediator to a single outcome.
`refund_ready` references the exact signed rumor and includes the verified
refund plan. `escrow.refund.accept` uses the signed release fields but is
valid only in that phase. Both outcomes consume the **same** single-use
initiator journal entry. Never switch outcomes after signing. A confirmed
refund is `escrow.refunded`, not `escrow.completed`. This path is distinct
from delayed script-path [dispute recovery](LEP-03.md).

## Local nonce journal

V2 also stores an encrypted self-wrap keyed by account, order, revision and
settlement digest. Concurrent tabs reuse the first committed wrap. Send the
mediator and counterparty copies before the initiator's self-copy; replay
without that copy retries the same rumor. Only the originating installation
records the local auto-send marker. A relay receipt is not mediator acceptance.
Expired or lost sessions require recovery, not automatic replacement.
V3 clients retire the initiator's stored seed at the authenticated deadline
when the account is active, or on replay. Unfunded expired orders lose
their QR. Check Status and your external wallet first: a local snapshot can
be stale. An explicit new Buy with the same participants creates a fresh
invitation only for an expired awaiting-funding order with no pending sends.
It does not revoke a Bitcoin address or reassign an existing deposit. For
funded orders use `/dispute` and the reviewed path in [LEP-03](LEP-03.md).

Treat a random nonce-generation seed exactly like the secret nonce. It
cannot be recovered from the identity or order ID. Only the initiator stores
it. The v3 binding includes the account, network and authenticated init ID,
which commits to the session, expiry and public nonce. Only v2 knows the
settlement digest at nonce creation. No secret is stored in chat.
Android uses a no-backup file with a separate Android Keystore AES-GCM
key per entry. Consumption deletes the key before returning the seed.
Wasm uses non-extractable Web Crypto keys and strict IndexedDB read/write
transactions, deleting key and ciphertext before decryption. Loss after
consumption burns the attempt. Never restore a journal from backup.

Regtest limitations: a whole-profile restore can roll back browser keys
and storage together. Cross-device ownership, expiry cleanup, interruption
between burning the nonce and saving the signed wrap, and independent chain verification remain
open. A lost nonce needs a fresh session and a fresh counterparty contribution.
