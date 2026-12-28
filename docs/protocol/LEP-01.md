# LEP-01: LocalPleb escrow coordination

Experimental LocalPleb protocol, not a published NIP. The Android and Wasm
chat commands (`/status`, `/fulfilled`, `/release`, `/refund`, `/dispute`) are clients
of this protocol. No HTTP API or agent credentials
are needed beyond the participant's Nostr account and signed inbox list.

## Current v6 funding

Use [compact JSON](compact-orders.md) for direct and listed orders on
Regtest and Testnet3. Wire version 7 identifies the encoding, not a new
settlement protocol. The initiator sends `escrow.init` without a status.
Before admission, [a refusal](compact-orders.md#admission-refusals) is a
non-payable `escrow.update` with `status: "declined"` sent only to the
initiator. It ends that request, not all purchases of the product.
For admitted orders the mediator reports observations to both traders in the same conversation:

| `type` | `status` | What the mediator observed |
| --- | --- | --- |
| `escrow.contract` | `pending` | Contract issued, no deposit yet. `receipt` is null. |
| `escrow.update` | `unconfirmed` | Matching unspent output in the mempool. `receipt.confirmations` and `receipt.height` are zero. |
| `escrow.update` | `confirmed` | Matching unspent output in the active chain. `receipt.confirmations` is at least one and `receipt.height` is the inclusion height. |

If the first observation is already mined, send `confirmed` without
inventing a mempool observation. If a reorganization returns the deposit
to the mempool, report `unconfirmed` again at a newer revision.

`receipt.confirmations` is the observed depth. `state.required_confirmations`
is the escrow policy, currently 1. When eligible, the same `confirmed`
reply carries `validation` and `settlement_txid`. Check the proposal and
live coin before signing. There is no separate `ready` funding status or
`escrow.funded` message in regtest.28. See the [full exchange](compact-orders.md#cooperative-exchange).

## Historical wire formats

The following examples describe earlier encodings, not the compact v6 body.
The [v3 OpenAPI 2.0 reference](openapi-v3.yaml) describes the message
bodies and command tags, plus the separate read-only Core adapter used
before local signing. The Wasm server serves `/protocol/v3/openapi.yaml`.
This is a local path, not a public protocol URL; never send a loopback URL
to participants or rewrite authenticated historical invitations.

## Transport and identity

Use NIP-17 kind 14 unsigned rumors inside authenticated kind 13 seals and
kind 1059 NIP-44 gift wraps. Verify both signatures, recipient, author and
canonical rumor ID. Never authorize from a wrapper's ephemeral pubkey,
chat text, a supplied role, or possession of an order ID. Discover each
recipient's signed kind 10050 inbox. Retry the same logical command, not
a fresh request ID. A relay acknowledgement is not an operator response.

## Initiation

The initiator funds BTC and approves release. The counterparty performs
the external obligation and receives the payout. The mediator coordinates.
Either trader can be the listing author. Neither a Buy/Sell label nor the
listing author determines who funds. The role describes the obligation to
fund, not proof of who owned the transaction inputs.

For current v6, follow [order identity](compact-orders.md#order-identity).
The opening client MUST generate a fresh random 32-byte `order_id` for
each purchase, including simultaneous purchases on the same listing.
Keep it through settlement. `init_event_id` identifies the exact later
initiation and belongs in `e` references. Starting a discussion never
creates a contract, authorizes a signature or pays a deposit.

The v3 examples below are historical: only the old formats use the
initiator's first authenticated order rumor ID as `order_id`. Use full
lowercase hex, not `npub`, in tags. The three ordered `p` tags identify
initiator, counterparty and mediator.

### Direct escrow (no listing)

The two traders negotiate in their existing private DM. The funder chooses
**Escrow**, supplies the amount and terms, reviews the three roles and sends
a new NIP-17 order. No prior messages are copied. The mediator sees the new
order, not the private negotiations. The invitation is not evidence that the
counterparty accepted the terms or that any payment occurred.

Use exactly these ordered inner tags:

```json
[["p","<initiator>"],["p","<counterparty>"],["p","<mediator>"],
 ["localpleb-order","regtest-v1:<64 random hex>"],["localpleb-escrow-direct-v3","1"]]
```

Use the canonical `escrow.init` JSON below **without** `ListingId`. `Amount`
is an integer from 730 through 16777216 sats, so even a mediated output can
cover 400 sats of fees plus 330 sats of dust threshold. `Description` holds
the agreed terms (trimmed, nonblank, at most 1000 UTF-16 code units, no NUL).
Reconstruct the exact body, including authenticated role npubs, session,
expiry and public nonce. Reject any extra fields, subjects or product tags.
Use the same LEP-02 key reference over the listing-free body and session.
The draft before nonce insertion is not a wire message.

For this variant omit the listing `subject` everywhere below, including
replies, signatures, help and evidence. The `e` tag still binds the order.
Every new initiation gets a fresh session, even with identical participants
and terms. Retry the saved message, not a new initiation.

### Listed escrow

`subject` is the verified kind 30018 listing
ID. The remaining tags are `["localpleb-order","regtest-v1:<64 random hex>"]`
and `["localpleb-escrow-init-v3","<signed listing JSON>"]`. The distinct
`localpleb-escrow-preview-v1` tag is for non-agent fixture previews only.
The optional signed product field `localpleb_direction` describes the author's
intent. For `SELL_FOR_BTC` and `BUY_BTC`, the responder funds. For `BUY_WITH_BTC`
and `SELL_BTC`, the author funds. Reject an initiation that contradicts this field.
Older listings without the field allow either arrangement. When the author
funds, **Request escrow** sends a private message, not a contract. On their own
verified listing the author enters the responder's npub and chooses **Initiate escrow**.
Neither flow pays automatically. `/init` is not an executable chat command.
The actual first message is JSON (identifiers abbreviated):

```json
{
    "Type": "escrow.init",
    "Protocol": "LEP-01",
    "Network": "regtest",
    "Asset": "BTC",
    "Unit": "sats",
    "Amount": 7500,
    "Initiator": "npub1...",
    "Counterparty": "npub1...",
    "Mediator": "npub1...",
    "ListingId": "be30a7...",
    "Description": "Peach nectar, 330 ml. Hand over one bottle to the buyer.",
    "DisputeBlocks": 144,
    "SessionId": "f486...",
    "ExpiresAt": 1797884518,
    "PublicNonce": "02ab..."
}
```

The seal author must equal the first participant. Require three distinct
keys and an authentic listing signed by either trader. Regenerate and
compare the exact JSON above (including field order and four-space indent)
using the listing description or, if blank, its name. Require a positive
whole-sat SAT/SATS price, never a converted fiat or fallback amount.
V3 uses the 32 random bytes from `localpleb-order` as `SessionId`, the
rumor timestamp plus 86400 seconds as `ExpiresAt`, and the initiator's
66-byte MuSig2 public nonce. The signing window starts at initiation, not
confirmation. Never fund an expired session. See LEP-02 for key recovery.
No self-referential `OrderId` or unpublished reference URL is included.
Pasting JSON or sending prose in normal chat cannot create an order.
Old `localpleb-regtest-agent-product-v1` and `localpleb-product` invitations
retain their original role names, metadata and key derivations on replay.
Existing invitations retain their original rumor ID and wire content.
Display `rumor.content` verbatim, including legacy invitations. Never
substitute a summary or regenerate text from tags in the UI.
Send `/help` as ordinary order chat text with the three `p` tags, `e`
order ID, `subject` listing ID and `["localpleb-regtest-chat","v1"]`.
The operator replies in the same room without changing the order.
Deliver separately to each participant. Existing `localpleb-product` orders
retain their old fixture addresses. An agent must independently verify the
listing, network, terms and contract before relying on an address.

## Commands

Both traders receive the same JSON. Select the list in `Commands` using
the authenticated order role, not a role asserted by the sender. For example,
after confirmation on a signed order:

```json
{
  "Commands": {
    "Initiator": ["/status", "/dispute"],
    "Counterparty": ["/status", "/refund", "/dispute"]
  }
}
```

**V3:** the first eligible confirmed update is already `ready`. It references
the authenticated `escrow.init` and includes the unsigned payout PSBT. No
`escrow.fund`, `escrow.nonce`, separate proposal or second acknowledgment.
The ordinary `/fulfilled` text action is disabled; the mediator offers the
verified signing tool instead. On historical v2 orders the initiating device
automatically sends `escrow.fund` after confirmation of external payment.
Only the authenticated mediator advertises `Commands`. Neither `escrow.fund`
nor `escrow.nonce` nor `escrow.fulfilled` carries instructions. The mediator
checks the funding output, unsigned settlement and nonce before sending a
`ready` update with `/fulfilled` in `Commands.Counterparty`. This signing
acknowledgment retains the funded revision to preserve the PSBT/session
binding. It supersedes `confirmed` at that revision, not the reverse.
`Reference` is the approved rumor ID, not the outer wrap ID. Require the
matching `SessionId`, `ExpiresAt` and independently verified packet before
offering **Sign & fulfill** under the mediator reply. A historical participant
command list never enables a tool. `/status` can recover an unexpired offer
already stored by the mediator without creating another nonce.
Only `localpleb-escrow-init-v1` and older agent orders use a separate
`escrow.proposal` with `/nonce` and an `escrow.nonce` reply. These are tool
identifiers on those specific messages, not permission to sign typed text.
See [LEP-02](LEP-02.md). A plain declaration cannot advance these orders.
Old bot JSON stays literal; use `/status` for a fresh snapshot.

`/fulfilled` is the counterparty's declaration, not evidence of delivery. The initiator
checks the goods or service independently before requesting release.
Older flat arrays stay visible. Intersect them with today's role permissions;
use `/status` to obtain the new role lists for an existing order.
Use a local allowlist, not arbitrary command execution:

| JSON command | Button | Wire `type` |
| --- | --- | --- |
| `/status` | Check status | `escrow.status.request` |
| `/fulfilled` | Fulfilled | `escrow.fulfilled` |
| `/release` | Sign & release (v3 button only) | `escrow.release` (legacy request: `escrow.release.request`) |
| `/refund` | Sign & refund / Accept refund (v3 buttons) | `escrow.refund` / `escrow.refund.accept` |
| `/dispute` | Open dispute | `escrow.dispute.open` |

The visible JSON alone is not authorization. For either trader, bind the
operator's authenticated `e` tag to the original order and use the verified
update tag's `revision` and permitted actions. Ignore unrecognized commands
and historical `/help` entries. Do not enable actions on stale messages.

Send to the original operator, not the counterparty. The chat client
also wraps the same rumor for the author so it survives replay. Its body
is the exact typed command (for example `/release`). On new orders a button
instead sends literal JSON with `Type` (`escrow.status`, `escrow.release`,
`escrow.refund` or `escrow.dispute`), `Command` (the slash form), `OrderId`,
`Revision` and `RequestId`. It must match the command metadata exactly.
Both forms have these ordered tags:

```json
[["p","<operator hex>"],["e","<order_id>"],["localpleb-peer","<other trader hex>"],
 ["localpleb-command","<command JSON>"],["localpleb-escrow","1"]]
```

The peer identifies the order conversation, not another recipient. Check
the peer against the order and require the trimmed body to match the action
in the JSON. Plain slash text alone never authorizes an action.

For JSON-only agents and older clients, use these inner kind 14 tags instead:

```json
[["p","<operator hex>"],["e","<order_id>"],["localpleb-escrow","1"]]
```

The inner `content` is a JSON string encoding one of the following objects:

- [Status](examples/status.json): read the latest state with revision 0,
  or supply the last known revision. Does not create an order.
- [Fulfilled](examples/fulfilled.json): legacy declaration-only orders.
- [Release](examples/release.json): initiator requests payout after verifying delivery.
- [Refund](examples/refund.json): propose returning funds to the initiator.
- [Dispute](examples/dispute.json): open mediation in the same order.

Use a fresh 32-byte random `request_id` for each new request. Both original
traders may request status or open an eligible dispute. The operator cannot originate a
trader request. Status is always available to the traders. For mutations,
send the exact current positive `revision`. Unknown orders and unauthorized
senders receive no order information.

## Operator replies

The operator rechecks the confirmed, unspent output, amount and script
before applying a command. A new outpoint or loss of funding invalidates
prior pending actions. Changes increment the revision, are persisted with
the delivery queue, and go to all three participants. Unchanged status
and rejected requests go only to the requester. Duplicate
`(order_id, author, request_id)` requests have no further effect. If a
reply is missing, send a new status request.

### Historical structured replies

For the [current compact format](compact-orders.md), the final tag is
`["localpleb-escrow-update-v7","1"]`. Only the body contains the update.

The older inner reply has ordered `p` tags as above, `subject`, `e` referencing
the order ID, then `["localpleb-regtest-v1","<update JSON>"]`. The kind 14
`content` is itself a JSON object encoded as text. Show the original content
of every distinct rumor, including older plain-text messages. Never rewrite
a previous reply when a newer revision arrives.

These historical funding messages contain `Type`, `Status` and `Commands` (slash commands).
Each includes `OrderId` and `Revision`. Only the contract includes `Address`, `Asset` (`BTC`), `Unit`
(`sats`), integer `Amount` and `Network` (`regtest`). The authenticated `e`
tag identifies the order on every update. Historical combinations include:

| Type | Status | Additional fields |
| --- | --- | --- |
| `escrow.contract` | `pending` | Order ID and payment terms above |
| `escrow.update` | `unconfirmed` | `TxId`, `Vout`, `Confirmations: 0` |
| `escrow.update` | `ready` | Confirmed deposit fields, `Reference`, `SessionId`, `ExpiresAt`, `Validation`, `SettlementTxId`, `UnsignedTx`, `PSBT`, `Destination`, `InputSat`, `PayoutSat`, `FeeSat` |
| `escrow.update` | `confirmed` | `TxId`, `Vout`, `Confirmations` of at least 1, `MediationUnlockHeight` |

`MediationUnlockHeight` is the earliest block that can include a mediated
spend (funding block height + 144). It is not a deadline for cooperation.
At one confirmation `/dispute` can open mediation; it does not spend funds
or bypass the delay. The cooperative key path does not expire.

The chat keeps the original JSON intact. Above a verified `escrow.contract`
(formerly `escrow.request`, `escrow.payment.request` or `escrow.funding.request`), render a static QR for the verified
address and amount in the same bubble. Later notices never remove it.
The bot reports observed transitions only; it does not invent a
mempool observation if the first observation was already confirmed.

The encrypted update tag remains available for verification, revision
tracking and agent interoperability. The update has:

- `revision`: positive integer; do not apply lower revisions.
- `type`: `escrow.payment.request`, `escrow.funding.detected`, `escrow.funded`, `escrow.funding.missing`,
  `escrow.fulfilled`, `escrow.release.requested`, `escrow.refund.requested` or `escrow.dispute.opened`.
- `payment_uri`: present only while awaiting funding. Reconstruct it from
  the verified address and integer sats, e.g. `bitcoin:<address>?amount=0.00012500`.
  The URI stays in the encrypted metadata.
- `available_commands`: union of the role lists, not a permission grant.
  `state.role_commands: true` identifies the role-specific format.
  Use the
  structured wire commands, not display strings, for automated requests.
  `/help` is a typed shortcut, not an action. Older messages may list it.
  Only offer controls from the latest verified state and permitted actions.
- `quote`: `reference` (order ID), compressed `buyer`, `seller`, `mediator`
  keys, `address`, `amountSat`, `delayBlocks`.
- `receipt`: null or `txid`, `index` (vout), `confirmations`, `height`,
  `testBuyer` (local fixture marker, not proof of identity).
- `funding`: present for a matched payment. Includes `txid`, `vout`,
  `amount_sat`, `confirmations` and `status` (`unconfirmed` or `confirmed`).
  Mempool receipts have height and confirmations zero. Do not ship or
  initiate settlement at zero confirmations. Confirmation of the same
  outpoint increments the revision; later blocks alone do not.
- `state`: `protocol` = `LEP-01`, `network` = `regtest`,
  `required_confirmations` = 1, `status`, `available_actions` (wire command
  strings), `requested_by` (trader hex or null), `request_id` (echo or
  null), `error` (null, `stale_revision` or `action_unavailable`).

| Status | Mutations |
| --- | --- |
| `AWAITING_FUNDING`, `UNCONFIRMED`, `OUTPUT_MISSING` | None |
| `FUNDED` | Counterparty: signed fulfillment or refund. Either: dispute |
| `FULFILLED` | Initiator: release. Either: dispute. Legacy requests may also offer refund. |
| `REFUND_READY` | Initiator: accept verified refund. Either: dispute. |
| `RELEASE_REQUESTED`, `REFUND_REQUESTED` | Dispute. For unsigned v3 refund requests, counterparty `/status` can restore the refund signing action. |
| `DISPUTED` | Either trader may submit `/evidence <statement>` in the group. See [LEP-03](LEP-03.md). |
| `RESOLVED` | Only the awarded trader may sign and claim the mediator-approved script-path spend. |
| `BROADCAST`, `COMPLETED`, `REFUNDED` | None; `/status` reads the latest observed settlement |

Previous updates without these extensions are readable. Send `/status` to obtain a new
snapshot. A status reply is not a signed copy of the original listing:
retain the initiator request for independent verification. This bounded
regtest mailbox is not a permanent archive. Confirmation counts are
snapshots, not a block-by-block subscription.

No typed slash command signs or broadcasts. V3 signing buttons are explicit
authorizations; a signed `escrow.release` allows broadcast without another round.
See [signing](LEP-02.md) and [mediation](LEP-03.md) for the boundaries.
