# Seller-last v6: compact JSON (wire 7)

Use `journal.initiate(draft, asyncV6 = true)` for both listing and direct
orders. All three participants need current readers. Testnet3 binds its
genesis hash in the initiation and every contract-state update. No capability allowlist,
fallback or renegotiation. The validated initiation fixes the encoding.

The NIP-17 seal, rumor ID checks, ordered participants, contract and chain
verification remain mandatory. Only the transport changes:

Mediator replies carry `type` and lowercase `status` at the top level.
`escrow.contract` starts as `pending`. `escrow.update` reports `unconfirmed`,
`confirmed`, `fulfilled`, or `disputed`, as applicable. There is no second
status inside `state`. The funding receipt gives the actual confirmation
count. A verified signing proposal may accompany `confirmed`; its presence
does not change the transaction status. Clients must verify it separately.
Signed regtest.26 and regtest.27 history is read as originally sent.

## Admission refusals

Before creating a contract, a mediator can decline the authenticated
`escrow.init`. Regtest.29 uses this exact compact body (substitute the
64-character lowercase hex initiation rumor ID):

```json
{"type":"escrow.update","order_id":"<init rumor id>","status":"declined","reason":"capacity_reached"}
```

The other defined reason is `funding_direction_required`. The mediator
wraps the kind 14 rumor only for the initiator. Its inner tags, in order,
are the three `p` tags in role order, `e` with the initiation rumor ID,
`["localpleb-regtest-chat","v1"]`, and, for listing orders only, `subject`
with the exact listing event ID. There is no order-update tag, revision,
quote, receipt, address, command, or signing session from the mediator.
The referenced initiation binds the network and invitation.

After NIP-17 authentication, use `order.readDecline` rather than `readReply`.
Verify the exact canonical content, ID, author and tags against the parsed
request, including when the reply arrives first. Only the original two
exact Regtest refusal texts with the same bindings are recognized for
historical orders. Never infer refusal from arbitrary text or a timeout.
A refusal cannot override an authenticated contract or funding evidence.
Replay of the same request is not a new purchase. A subsequent purchase
must start a fresh negotiation, never reuse the rejected initiation.

## Cooperative exchange

These are the messages in the `CompactWireTest` payout transcript. Pay
is a Bitcoin transaction, not a chat message. The mediator reports only
[funding states it observes](LEP-01.md#current-v6-funding).

| Author | `type` | `status` | Meaning |
| --- | --- | --- | --- |
| Initiator | `escrow.init` | absent | Requests a contract. |
| Mediator | `escrow.contract` | `pending` | Supplies the address, amount and mediator public nonce. |
| Mediator | `escrow.update` | `unconfirmed` | Observes the deposit in the mempool, before inclusion in a block. |
| Mediator | `escrow.update` | `confirmed` | Verifies the mined deposit and includes the eligible payout proposal. |
| Counterparty | `escrow.fulfilled` | absent | Sends the public nonce and partial signature. |
| Mediator | `escrow.update` | `fulfilled` | Verifies the contribution and adds its partial signature. This does not prove delivery. |
| Initiator | `escrow.release` | absent | Approves release and sends the signed payout. |
| Mediator | `escrow.broadcast` | `broadcast` | Reports the payout with zero settlement confirmations. |
| Mediator | `escrow.completed` | `completed` | Reports the mined payout. |

`receipt.txid` and `receipt.confirmations` describe the deposit.
`payout.txid` and `payout.confirmations` describe the spend. A confirmed
deposit does not mean the counterparty has been paid.

## Wire fields

| Message | Compact representation |
| --- | --- |
| Initiation | Final tag `localpleb-escrow-init-v7` (original signed listing) or `localpleb-escrow-direct-v7` (`1`). Compact snake_case JSON with `amount_sat`, `session_id`, `expires_at`, `pubnonce`. |
| Mediator update | Final tag `["localpleb-escrow-update-v7","1"]`. One canonical JSON body, no second copy of the entire update. The author contributes `pubnonce` and, at fulfillment, `partial_sig`. |
| Seller fulfillment | `pubnonce`, `partial_sig`, `initiator_pubnonce` and `mediator_pubnonce` are scoped by the original order, not array position. `funding_txid` and `vout` identify the deposit; `txid` identifies the payout. |
| Consent | Tag `["localpleb-refund-consent","2"]`. Seller authorizes the exact `funding_txid`, `vout`, height, revision, fees, address and `settlement_txid`. |
| Release or claim | `order_id`, `session_id`, `reference`, `revision`, `txid`, `signed_tx` and `type`. Check the reference and signed spend, not just the routing parser. |

`CompactWire.kt` defines the canonical key spelling. For v7 reconstruct
the initiation terms in writer order as compact UTF-8 JSON without the
final `session_id`, `expires_at` and `pubnonce`, **not** as pretty v6 JSON.
Use those bytes for `initialKeyReference`. This intentionally produces a
distinct commitment. Preserve all v6 bytes and historical derivation labels.
Recovery packages retain their existing format and embed the exact original
init. Independent recovery software must support the embedded version.
Structured commands carry the canonical `type`, `order_id`, `revision`,
`request_id` body once. A typed slash command keeps the literal user text
and carries its structured data in the authenticated tag. Two-trader
recovery messages use the same field naming as the original order.

`readReply` checks the order ID, role, tag set, canonical content and ID,
reconstructs the quote and payment URI from the order, checks the contract
address and amount, and recomputes the payout from the receipt. Only a
matching `settlement_txid` plus the original signing validation can advertise
a signing proposal. Recheck the live deposit before signing. The counterparty still sends
the exact PSBT and unsigned transaction, verified against this plan. An
unavailable contract, mismatched nonce, missing contribution or absent
approval cannot be filled in from ordinary chat. Never sign on replay.

## Reproduce

Run `LOCALPLEB_CORE_TEST=1 BITCOIN_BIN=/path/to/core/bin ./gradlew localRelease`
on a disposable test host. `CompactWireTest` writes two public synthetic
histories under `build/` and reports body, rumor and encrypted event sizes.
`ConsentWireVectorTest` normally reads frozen public data. To generate a
new candidate, set `LEP_GENERATE_REFUND_VECTOR=1` and run `jvmTest --rerun
--tests '*ConsentWireVectorTest'`; review the candidate under `build/`
before replacing the fixture. No private material is exported.

For an independent old-reader check, use an unpacked regtest.24 mediator
distribution with the pinned regtest.24 JAR and no new protocol classes:

```sh
java -cp "build/classes/kotlin/jvm/test:$OLD_MEDIATOR/lib/*" \
  com.localpleb.shared.escrow.PreviousReleaseReader
```
