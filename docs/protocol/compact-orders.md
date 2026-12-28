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

## Order identity

Starting with regtest.30, the client opening a mediated purchase MUST
generate a fresh `order_id`: 32 bytes from a cryptographically secure RNG,
encoded as 64 lowercase hex characters. It MUST NOT derive the ID from
the product, timestamp, participants or an earlier purchase. This is a
LEP rule within a NIP-17 group, not a NIP-17 requirement. NIP-15 uses
a customer-generated `id` to correlate checkout messages, not to define
chat rooms. LocalPleb uses `order_id` as the thread key within that group;
there is no additional random chat ID.

1. The first listing message carries `localpleb-trade-chat` with value
   `v2:<network>:<order_id>` after the three ordered `p` tags and listing
   `subject`. The listing title and client message ID follow. Every trader
   reply and welcome before initiation preserves the order context. This
   is negotiation, not an escrow request. For a direct escrow, generate
   the ID when drafting the new order; do not forward the private DM.
2. The funding initiator MUST reuse that ID in `escrow.init` JSON and in
   `["localpleb-order","v2:<order_id>"]` immediately before the final
   initiation tag. Validate both against one another. The canonical kind
   14 rumor ID is `init_event_id`. It commits to terms, roles, timestamp
   and public nonce. It is not a field in its own body or a gift-wrap ID.
3. Group replies use `["e","<init_event_id>"]` followed by the same
   `localpleb-order` tag. Structured order bodies use `order_id`. Command
   JSON carries both IDs and its own `request_id`; the command `e` tag
   references `init_event_id` followed by the same order tag. Trader-only recovery uses that same `e`
   reference and puts `order_id` in the authenticated body. Signing
   `session_id` equals the order ID for the initial seller-last round;
   it does not replace independent recovery session IDs or event references.
4. Verify the NIP-17 author, ordered roles, exact listing revision, chain,
   ID and canonical initiation before acting. A second initiation MUST NOT
   replace an existing order. A retry preserves the original rumor and
   retries only missing encrypted copies. A new purchase, even during a
   dispute or after refusal, MUST use a new ID and fresh signing material.

Legacy `regtest-v1:<session_id>` initiations keep their event-based order
IDs, `session_id` field and original tags. Never migrate signed bytes,
rewrite wallet keys, or treat a failed validation as a legacy request.

## Admission refusals

Before creating a contract, a mediator can decline the authenticated
`escrow.init`. Use this exact compact body:

```json
{"type":"escrow.update","order_id":"<order_id>","status":"declined","reason":"capacity_reached"}
```

The other defined reason is `funding_direction_required`. The mediator
wraps the kind 14 rumor only for the initiator. Its inner tags, in order,
are the three `p` tags in role order, `e` with the initiation rumor ID,
the `localpleb-order` tag for customer-assigned orders,
`["localpleb-regtest-chat","v1"]`, and, for listing orders only, `subject`
with the exact listing event ID. There is no order-update tag, revision,
quote, receipt, address, command, or signing session from the mediator.
The referenced initiation binds the network and order.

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
| Initiation | Final tag `localpleb-escrow-init-v7` (original signed listing) or `localpleb-escrow-direct-v7` (`1`). Compact snake_case JSON with `amount_sat`, `order_id`, `expires_at`, `pubnonce`. |
| Mediator update | Final tag `["localpleb-escrow-update-v7","1"]`. One canonical JSON body, no second copy of the entire update. The author contributes `pubnonce` and, at fulfillment, `partial_sig`. |
| Seller fulfillment | `pubnonce`, `partial_sig`, `initiator_pubnonce` and `mediator_pubnonce` are scoped by the original order, not array position. `funding_txid` and `vout` identify the deposit; `txid` identifies the payout. |
| Consent | Tag `["localpleb-refund-consent","2"]`. Seller authorizes the exact `funding_txid`, `vout`, height, revision, fees, address and `settlement_txid`. |
| Release or claim | `order_id`, `session_id`, `reference`, `revision`, `txid`, `signed_tx` and `type`. Check the reference and signed spend, not just the routing parser. |

`CompactWire.kt` defines the canonical key spelling. For v7 reconstruct
the initiation terms in writer order as compact UTF-8 JSON without the
final `order_id` (historically `session_id`), `expires_at` and `pubnonce`, **not** as pretty v6 JSON.
Use those bytes for `initialKeyReference`. This intentionally produces a
distinct commitment. Preserve all v6 bytes and historical derivation labels.
Recovery packages retain their existing format and embed the exact original
init. Independent recovery software must support the embedded version.
Structured commands carry the canonical `type`, `order_id`, `revision`,
`request_id`, `init_event_id` body once. A typed slash command keeps the literal user text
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
