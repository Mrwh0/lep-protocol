# Seller-last v6: settlement wire profile

For new orders use the [current compact exchange](compact-orders.md#cooperative-exchange).
The examples below preserve the exact historical bytes. In particular,
the fixture's `Status: ready` corresponds to `status: "confirmed"` with
a verified proposal in regtest.28. Do not rewrite signed transcripts.

## Historical regtest.24 vectors

This is the `OrderRequest` flow in `0.1.0-regtest.24`, not the separate
preauthorization experiment. The counterparty may be offline when the
initiator pays. The mediator must still participate **after** funding
for cooperative settlement. There is one three-person NIP-17 room.

The [public transcripts](../../src/jvmTest/resources/seller-last-settlement-v6.json)
contain complete inner rumors, including the exact UTF-8 content strings,
ordered tags, PSBTs, public nonces, public signatures and final Bitcoin
transactions. Each case uses different disposable identities and a
synthetic deposit. Status messages are simulated, **not** evidence of
chain inclusion. Never fund these addresses, relay a fixture or submit
these transactions.

| Case | Chain / order | Gross | Recipient | Service | Mining |
| --- | --- | ---: | ---: | ---: | ---: |
| `cooperative` | Testnet3 listing | 100,000 | counterparty 98,692 | 1,000 | 308 |
| `disputedRefund` | Regtest direct | 100,000 | initiator 98,514 | 1,000 | 486 |
| `disputedPayout` | Testnet3 direct | 7,500 | counterparty 7,100 | 0 | 400 |

## Reading the messages

Refer to the `messages` object of each case by the labels below. Object
keys like `payment` are **fixture labels**, not Nostr event types. In
production verify the kind-1059 wrap, intended recipient and kind-13 seal,
and require the seal author to equal the unsigned kind-14 rumor author.
The examples start **after** decryption. A bare rumor alone is not proof
of authorship. References use the inner ID:

```text
hex(SHA256(UTF8(compactJSON([0,pubkey,created_at,14,tags,content]))))
```

Preserve the exact string in `content`, including LF and four-space
indentation in structured message bodies. Structured tags contain compact
JSON strings. Do not sort JSON keys or replace a nested string with an
object. Amounts are integer sats; timestamps are Unix seconds. IDs and
signature bytes use lowercase hex. The PSBT is standard padded Base64.

`P` below means three `["p",xOnlyIdentityHex]` tags, ordered initiator,
counterparty, mediator. `S` is `["subject",listingId]` for a listing,
omitted for a direct order. `E` is `["e",init.id]`.

| Author / message | Ordered tags |
| --- | --- |
| Initiator `init` | `P`, `S`, `["localpleb-order","regtest-v1:<SessionId>"]`, then the v6 format tag |
| Mediator replies | `P`, `S`, `E`, `["localpleb-regtest-v1",compactOrderUpdate]` |
| Fulfillment, release, evidence, claim | `P`, `E`, `["localpleb-regtest-chat","v1"]`, `S` |

The historical `regtest` tag strings also appear on Testnet3. Do not infer
the chain from a tag, a relay or an address prefix. Pin the selected chain,
its genesis and the approved mediator before parsing the invitation. Apply
the [Testnet3 rules](testnet3.md) when applicable. Rebuild **both** the
structured update tag and visible content. In particular, `type` in the tag
is not always `Type` in the content.

## Order and funding

1. `init`: `escrow.init` ends in `["localpleb-escrow-init-v6",signedListingJSON]`
   or `["localpleb-escrow-direct-v6","1"]`. Validate the kind-30018 listing
   signature, ID, roles, price and currency when present. Bind the exact
   terms, `SessionId` (32 random bytes), `ExpiresAt = created_at + 86400`
   and the initiator's public nonce A. The final `init.id` is the order ID.
2. `payment`: mediator `escrow.contract` (tag type `escrow.payment.request`).
   Check the amount, initiator, counterparty, mediator, quote and address
   against a local reconstruction. Pin `MediatorNonce` M from this original
   message before funding. It is **not** a partial signature. Retain A and M
   separately from the chat transcript. An update cannot replace either.
3. `funded`: mediator `escrow.update`, `Status: ready` (tag `escrow.funded`).
   At the first signing-ready revision R, require `Reference = init.id`,
   the original session and expiry, and the exact settlement plan. Wait for
   an independent observation of the original unspent output. Match network,
   txid, index, script, amount and height to the receipt. Require at least
   one confirmation and `tip - depth + 1 = height`. Recheck at each signing
   and submission. An error, ambiguous history or replacement deposit stops
   signing. Neither `Commands` nor `Validation` is proof of a live coin.

In mediator replies `TxId` is the **funding** transaction. In fulfillment,
release and claim it is the **settlement** transaction. Never match just
the amount or assume `vout = 0`.

## Bitcoin commitments

Rebuild the terms in the original field order without the final `SessionId`,
`ExpiresAt` and `PublicNonce`. Use the exact four-space JSON serialization
without a trailing newline. The key reference is the BIP-340 tagged hash
of the original session bytes followed by those UTF-8 terms. Regtest uses
tag `LocalPleb/AgentEscrow/v3` and domain `regtest`. Testnet3 uses domain
`bitcoin:testnet3:<genesis>` and tag `LocalPleb/<domain>/LocalPleb/AgentEscrow/v3`.

Derive each role child by adding the public tweak to the even-Y lift of
its identity. The tweak is the big-endian tagged hash with tag
`LocalPleb/AgentEscrow/v1` of
`UTF8(domain) || 00 || keyReferenceBytes || UTF8(label)` (one zero byte).
Reject zero, out-of-range scalars, invalid points and duplicate roles.
Use compressed child keys in **buyer, seller, operator** order (these
literal labels correspond to initiator, counterparty, mediator), retaining
parity for BIP-327 KeyAgg. Do not sort. The same order applies to public
nonces and partials, despite the different order of message arrival.

Use the aggregate x-only key as the internal key. Build the BIP-341 tree
`((buyer+operator, seller+operator), buyer+seller)` with sorted branch
hashes and leaf version `0xc0`. Each leaf is `<delay> CSV DROP <first>
CHECKSIGVERIFY <second> CHECKSIG`, with minimal script numbers, 32-byte
x-only child keys and respective delays 144, 144 and 1008. Apply the
Taproot tweak with this root. Derive payment outputs independently from
the original identities with labels `buyer-refund`, `seller-payout` and
`operator-fee`, each followed by a key-only Taproot tweak.

All three examples use version 2, one input, empty scriptSig, locktime 0,
`SIGHASH_DEFAULT`, no annex and no trailing sighash byte. For gross G the
service amount F is `floor(G / 100)`, or **zero** if below 330 sats.
Output 0 pays `G - F - mining` to the selected recipient; append output 1
to the operator only for nonzero F. Reject dust. These rules apply to the
current `payout-and-mediated-refund-1pct-p2tr-v2` policy, not historical
refunds. The signatures bind outputs; the script alone does not.

| Spend | Sequence | Mining, one / two outputs | Witness in stack order |
| --- | --- | --- | --- |
| Cooperative payout | `0xfffffffd` | 222 / 308 | one 64-byte aggregate signature |
| Award | 144 | 400 / 486 | operator signature, recipient signature, 73-byte leaf, 97-byte control block |

The funded payout PSBT is v0. Include the global unsigned transaction,
the input witness UTXO (amount and funding script), the 32-byte Taproot
internal key and empty output maps. Compare the rebuilt bytes, not just a
decoded address. Partial signatures are exchanged outside the PSBT.

## Cooperative release

- **Before funding:** A and M are each two compressed nonce points
  (66 bytes). Each signer creates fresh one-time material and durably
  reserves it for this order before disclosing the public nonce. No final
  funding outpoint exists yet. Never share or export a signing seed.
- **`fulfillment`:** the counterparty checks delivery terms and the live
  funded plan, then sends `escrow.fulfilled` at R. `PublicNonce` is B,
  `InitiatorNonce` is A, `MediatorNonce` is M. Require three distinct,
  valid public nonces and check `PartialSignature` at signer index 1.
  The message includes the exact unsigned transaction, funding reference,
  fees and optional `MediatorOutput`. The seller is last to contribute a
  nonce but first to publish a partial. Only this last contributor may
  use BIP-327 DeterministicSign; fresh one-use randomness also works.
- **`authorized`:** only after validating the seller's partial may the
  mediator consume its nonce and sign. Its `escrow.update` at R+1 has
  `Status: fulfilled`, tag type `escrow.fulfilled`, `Reference` equal to
  the **fulfillment rumor ID** and `MediatorPartialSignature` at index 2.
  Use BIP-327 PartialSigVerify with nonces `[A,B,M]`, the ordered keys,
  the BIP-341 key-path digest and the x-only Taproot tweak with the root.
  Recheck both partials at the initiator, not just the mediator's flags.
- **`signed`:** on explicit approval before expiry the initiator consumes
  A's secret once, signs at index 0 and aggregates the three partials.
  Verify the final BIP-340 signature against the **tweaked output key**.
  Send `escrow.release`, revision R+1, original session, `Reference` equal
  to the **fulfillment** ID, not the authorization ID, and the exact
  `TxId` and `SignedTx`. The initiator's partial is not a separate message.

The key path is payout-only by protocol. [Agreed refunds](seller-last-refunds.md)
use authenticated counterparty consent followed by the 144-block refund
leaf. Never reinterpret fulfillment as consent.

## Reviewed disputes

1. `command`: either trader requests `/dispute` on the current revision.
   The example uses `escrow.dispute` content and the ordered tags
   `["p",mediator]`, `E`, `["localpleb-peer",otherTrader]`,
   `["localpleb-command",compactCommand]`, `["localpleb-escrow","1"]`.
   The command type is `escrow.dispute.open`. Verify the requester,
   order, revision and unique request ID. This is not an award.
2. `disputed`: mediator `escrow.update`, tag type `escrow.dispute.opened`.
   Stop cooperative signing. `evidence` is authenticated trader chat
   beginning `/evidence ` in this order. Opening a dispute does not freeze
   the output or revoke a previously signed payout.
3. `resolution`: after human review and 144 funding confirmations, check
   the unspent output again. Earliest inclusion is funding height + 144.
   `escrow.resolution` binds `Outcome`, `Reason`, `Review`, the rebuilt
   transaction, destination and fees. Verify `MediatorSignature` against
   the operator child and BIP-341 digest for the selected leaf. Do not
   infer a decision from a timeout or a review token alone.
4. `signed`: only the initiator claims `escrow.claim.refund`; only the
   counterparty claims `escrow.claim.payout`. Require the **resolution**
   ID as `Reference`, its revision, original session and exact settlement.
   Verify both leaf signatures, script and control block. No new MuSig2
   nonce or partial is involved.

The fixture review token uses the operator's local convention, not a
Bitcoin consensus rule. Hash the UTF-8 compact JSON with ordered keys
`OrderId`, `Revision` (disputed revision), `RequestedBy`, `FundingTxId`,
`Vout`, `FirstEligibleHeight`, `Outcome`, `Destination`, `AmountSat` (net),
`FeeSat`, then `MediatorFeeSat` and `MediatorAddress` only if payable.
Append the ordered evidence IDs **before** SHA-256, with no delimiter
before the first ID and `, ` between IDs. These examples each use one.

## Delivery and finality

`broadcast` and `confirmed` refer to the signed **release or claim rumor**
ID, not its envelope or the decision. Check `SettlementTxId` and separate
`SettlementConfirmations` from funding depth. A broadcast has zero
settlement confirmations. Confirm the actual transaction on the selected
chain before marking it completed or refunded.

Persist the selected signing path and exact responses before delivery.
On restart never sign from replay. If nonce consumption is ambiguous, stop.
If submission is ambiguous, check the known txid, mempool and chain before
retrying the same bytes. The 24-hour signing deadline is not a Bitcoin
revocation. A reorg can remove confirmation or delay eligibility again.
The independent 1,008-block leaf still needs **both** traders.

## Replay offline

```sh
./gradlew jvmTest --tests '*SettlementWireVectorTest*'
```

Expect three passes, no skips. The [reader](../../src/jvmTest/kotlin/com/localpleb/shared/escrow/SettlementWireVectorTest.kt)
uses captured message times, not today's clock. It checks the inner IDs,
order, funding plan, nonce anchor, public partials or award, final witness
and status references. It also rejects swapped partials, expired signing,
early awards and incorrect claim references. No production keys, wallet,
relay, operator process or Bitcoin node are required.
