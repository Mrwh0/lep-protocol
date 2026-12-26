# LEP-04: seller-last v6 two-trader recovery

Compatibility profile for `0.1.0-regtest.24`, Regtest and Testnet3 only.
This describes the seller-last `OrderRequest` format, not the separate
`PreauthorizedEscrow` prototype or historical v5 transaction templates.
The profile specifies client coordination around the existing Bitcoin
contract. It adds no server, trusted recovery party or on-chain path.

**The initiator and counterparty must both sign.** Time alone never gives
either trader a refund or payout. If the mediator disappears before an
award and one trader refuses to cooperate, the other cannot recover alone
without an already valid authorization. Explain this before funding.

## Choose the correct path

| Situation | Action |
| --- | --- |
| Normal cooperative payout | Use the original [three-party signing procedure](escrow-v6-client.md). |
| Agreed refund or reviewed award | Use the [mediated path](seller-last-refunds.md) at 144 confirmations. Only the named recipient completes the claim. |
| Open dispute, no award, both traders agree | Review the original deposit and use this procedure after both delays below. A dispute does not freeze a Bitcoin output. |
| Prior signed spend, pending submission, conflicting histories or missing local signing record | Stop. Reconcile the original records and chain before considering any new authorization. |
| One trader absent, no usable award or prior spend | Wait. Silence, `/evidence`, a backup and a relay acknowledgement are not consent. |

An award is not a confirmed settlement. If the mediator goes offline
**after** issuing one, preserve the decision and the recipient's exact
signed claim. A complete, verified claim can be submitted without another
mediator signature. Do not start a competing recovery. A pre-signed
timeout refund is not part of v6: Bitcoin cannot distinguish a missing
seller from one holding an unsubmitted payout.

## Preconditions and clocks

1. Select the network explicitly and verify its genesis. Require the same
   network, identities and original order throughout. Never select a chain
   by address prefix. Testnet4 also uses `tb1`.
2. Use the authenticated initiation and confirmed receipt, or validate
   the owner's backup below. In a synced room, use the trusted mediator's
   current update. For a dispute, require the mediator nonce from the
   original contract and reject conflicts, errors, outstanding commands,
   a resolution or a settlement. Check both traders' records for prior
   signatures. An unspent output alone cannot rule out a signed spend.
3. Retire the cooperative session without signing. The client waits until
   `now >= init.created_at + 86400`, in Unix seconds. This is client
   policy, not a Bitcoin lock. Do not restore consumed MuSig2 material.
4. Independently check the unspent `txid:vout`, value, script and original
   funding height `H` on the selected chain. Require a stable tip `T`,
   `confirmations = T - H + 1 >= 1008`, and at least the depth recorded
   on the receipt. The first eligible inclusion height is `H + 1008`.
   The 144 and 1,008 block delays both start at funding; they do not add.
5. Recheck the current state and live output before accepting, after local
   unlock before signing, and before assembly and submission. Stop on
   reorg, changed height, unexpected spend, changed agreement or new award.
   Never fund a replacement to recover the first deposit.

## Restore and reconstruct

Each trader keeps their own original identity, the independently recorded
order ID and their private `lep-seller-last-recovery-1` JSON. The identity
derivation used by a particular wallet is not a wire field. Neither trader
needs the other's backup, keys or words.

The export is compact UTF-8 JSON, `{"record":...,"signature":"..."}`.
Use the exact serialization in the [examples](../../src/jvmTest/resources/seller-last-recovery-v6.json).
The ordered record fields are `format`, `owner`, `init`, `mediator`,
`funding`, `contract`. The `init` rumor omits `sig` and relay metadata.
Verify the owner's BIP-340 signature on the BIP-340 tagged hash with tag
`LEP/SellerLastRecovery/v1` and message the compact `record` bytes. Require
the local trader's x-only key as owner, reconstruct the record, and compare
the complete canonical JSON. Reject oversized input (131,072 characters
maximum), unknown formats, extra fields or a substituted owner or order.
The export is a local attestation, not a second participant's signature.

For the original v6 contract:

1. Verify the NIP-01 ID of the kind-14 `init` against the independent
   order ID. Validate the canonical terms, participant roles and signed
   listing when present. Require `Tree: seller-last-v6`. Preserve the
   [agreed fee policy](seller-last-refunds.md); never upgrade old terms.
2. Reconstruct `terms` from `init.content` without `SessionId`, `ExpiresAt`
   or `PublicNonce`, preserving the remaining field order, four-space JSON
   indentation and no trailing newline. Compute `keyReference` as the
   tagged hash of `hexDecode(SessionId) || UTF8(terms)` using the tag below.
   The session here is the **original invitation**, not a recovery session.

   | Chain | Domain | Reference tag |
   | --- | --- | --- |
   | Regtest | `regtest` | `LocalPleb/AgentEscrow/v3` |
   | Testnet3 | `bitcoin:testnet3:<genesis>` | `LocalPleb/<domain>/LocalPleb/AgentEscrow/v3` |

   Substitute the lowercase [Testnet3 genesis](testnet3.md) literally.
   Testnet3 terms include `Genesis`; historical Regtest terms omit it.
   Both exports include `contract.genesis`.
3. In initiator, counterparty, mediator order, lift each x-only identity
   to even Y and add the public tweak `t*G`. Here `t` is the big-endian
   tagged hash `LocalPleb/AgentEscrow/v1` of
   `UTF8(domain) || 0x00 || keyReferenceBytes || UTF8(role)`. Reject zero
   or out-of-range tweaks, invalid points and duplicate roles. The input
   labels are exactly `buyer`, `seller`, `operator`. Keep compressed
   parity for BIP-327 key aggregation in this order. Use x-only child
   keys in the scripts. Derive destinations separately from the identity
   keys with `buyer-refund`, `seller-payout`, `operator-fee`, respectively,
   followed by the BIP-341 key-only Taproot tweak.
4. Use BIP-341 leaf version `0xc0` and the tree
   `((buyer+operator, seller+operator), buyer+seller)`. Each leaf is
   `<blocks> CSV DROP <first x-only key> CHECKSIGVERIFY <second x-only key> CHECKSIG`
   with minimally encoded script numbers, 144 for the operator leaves and
   1008 for the trader leaf. Use sorted TapBranch hashes. Check the internal
   key, Merkle root, tweaked output script, address, scripts, control blocks,
   destinations and amount against the export. Check any available room
   receipt against the same txid, index and height; its depth may differ.

## Bitcoin transaction

Version 2, locktime 0, one input spending the original output, empty
scriptSig, sequence 1008. Use the exact funding amount and script in the
BIP-341 script-path digest, `SIGHASH_DEFAULT`, no annex or code separator.
Use standard Bitcoin display order for `txid` fields. The proposed digest
is lowercase hex of the signing hash bytes, not a displayed transaction ID.

For gross `G` in satoshis, the service amount is zero on a refund. For a
payout it is `floor(G / 100)` if that is at least 330, otherwise zero.
Mining is 326 sats with one output or 412 with two. Output zero pays
`G - mining - service` to the initiator on refund or counterparty on
payout. Append the mediator output only for nonzero service. Reject dust.
These are the reviewed templates, not a covenant enforced by the script.

## Private agreement messages

Keep dispute evidence and commands in the original three-party room.
For this agreement, send an authenticated NIP-17 encrypted copy to each
trader, not the mediator. No new room or relay is required. Manual exchange
transfers the same recipient-specific encrypted envelopes, not plaintext
rumors. Verify the kind-1059 wrap and kind-13 seal, recipient, matching
seal and rumor author, and recomputed inner event ID. Never authorize a
spend from pasted text, a signature field alone or the examples below.

All four inner rumors are unsigned kind 14. Use the ordered tags
`["p",initiator]`, `["p",counterparty]`, `["e",orderId]`, then
`["localpleb-recovery","v1"]` for the first two messages or
`["localpleb-traders","v5"]` for the signatures. The `v5` signature
label is intentional, even on a v6 order. Labels are case-sensitive.
References always use **inner** rumor IDs, never seal or wrap IDs:
`SHA256(UTF8(compactJSON([0,pubkey,created_at,14,tags,content])))`.

Use compact JSON content with the keys in this exact order, no additions,
integer amounts and timestamps, and lowercase hex. Rebuild and compare
the complete expected rumor, not just extracted fields.

1. **Initiator proposal:** `Type` = `escrow.recovery.propose`, `Network`,
   `OrderId`, `SessionId`, `ExpiresAt`, `Outcome`, `FundingTxId`, `Vout`,
   `Height`, `InputSat`, `FeeSat`, optionally `MediatorFeeSat` and
   `MediatorAddress` together, `OutputSat`, `Destination`, `SettlementTxId`,
   `Sighash`. Use `regtest` or `testnet3`, `refund` or `payout`, a fresh
   random 32-byte session distinct from the invitation, and `ExpiresAt`
   equal to proposal `created_at + 3600`. Omit both optional fields for
   zero service. `FeeSat` is mining only. Rebuild the spend locally.
2. **Counterparty acceptance:** `Type` = `escrow.recovery.accept`,
   `OrderId`, `SessionId`, `Reference` = proposal ID. Acceptance does not
   sign Bitcoin or permit automatic signing.
3. **One signature per trader, either order:** `Type` = `escrow.traders.v5`,
   `Network`, `OrderId`, `Reference` = acceptance ID, `Outcome`, `txid`,
   `Signature`. Use lowercase `txid` here. Each signature is 64 BIP-340
   bytes encoded as hex. Verify against that trader's input child key and
   the independently computed digest. Do not use MuSig2 nonces. The seal
   authenticates the agreement reference; the Bitcoin signature authorizes
   the spend, not the message timestamps.

Require `deadline <= proposal.created_at <= acceptance.created_at <=`
`signature.created_at <= now < ExpiresAt` as each dependency becomes
available. Do not use randomized outer timestamps for this check. Reject
conflicting or expired transcripts. Never treat expiry as revocation.

## Assembly and interruption

The witness stack, first item to last, is the **counterparty signature,
initiator signature, 73-byte trader script, 65-byte control block**.
Do not append a sighash byte. Verify both signatures and inspect the
complete transaction and txid before explicit broadcast by one trader.
No mediator process is involved. A trader-only settlement is not a rating.

Persist reviewed terms, exact outgoing envelopes and each signing decision
per network, owner and order. Reserve one settlement path atomically before
signing; do not authorize a conflicting release, claim or recovery.
On restart, retry delivery only with the saved copies. Stop on a self-echo
without a matching local action. Record the expected txid before submission.
After a lost reply, query the chain and mempool rather than broadcasting
again. These controls do not coordinate disconnected devices or revoke
signatures produced elsewhere. No review, import or replay submits funds.

## Compatibility checks

The [signed examples](../../src/jvmTest/resources/seller-last-recovery-v6.json)
were generated with disposable identities and the seller-last client
agreement encoder at `a83e43d`. Each contains an initiator backup as an
exact JSON string, a synthetic coin, four inner rumors and final bytes.
They omit transport encryption and all private material. Use the fixture
timestamps, not the current clock. These are **not blockchain transactions
to submit**. No real funding output exists.

| Case | Gross | Trader | Service | Mining |
| --- | ---: | ---: | ---: | ---: |
| Regtest refund | 100,000 | 99,674 | 0 | 326 |
| Testnet3 payout | 100,000 | 98,588 | 1,000 | 412 |

```sh
./gradlew jvmTest --tests '*RecoveryWireVectorTest*' --tests '*SellerLastVectorTest*'
```

The first test reconstructs the agreement without a client dependency,
checks references and signatures and reproduces the final transaction.
The [unsigned vector](../../src/jvmTest/resources/seller-last-v6.json)
also covers the cooperative and mediated alternatives. The library's
`SellerLastRecovery` and `TraderFallback` do not implement a chat,
agreement journal, chain observer or automatic broadcaster.
