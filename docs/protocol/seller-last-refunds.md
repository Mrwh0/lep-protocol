# Seller-last refunds on disconnected Regtest (regtest.22)

The [unsigned reference vector](../../src/jvmTest/resources/seller-last-v6.json)
pins the canonical direct order, derived addresses, scripts, control blocks,
transaction bytes, txids and signature hashes. All alternatives spend the
same synthetic outpoint; none can be broadcast. Replay it with
`./gradlew jvmTest --tests '*SellerLastVectorTest*'`.

New async v6 listing and direct orders commit to
`FeePolicy: payout-and-mediated-refund-1pct-p2tr-v2` in `escrow.init`.
The fee policy is part of the canonical order and key derivation. Do not
rewrite existing `payout-1pct-p2tr-v1` orders: their refund fee stays zero.

For gross G, set F to floor(G / 100), or zero if below 330 sats. Commit
`RefundMediatorFeeSat = F`. A mediated refund spends the deposit in one
input with sequence 144. Output 0 pays G - F - mining to the order's
initiator refund address. If F is nonzero, output 1 pays F to the order's
mediator fee address. Mining is 486 sats with both outputs, 400 with one.
The mediator and initiator independently reconstruct the spend. The script
enforces the delay and keys; the signatures commit to the outputs.

## Agreed refund

1. On a verified funded order the counterparty chooses Refund instead of
   Fulfill. `SigningRequest.refundConsent` constructs a kind-14 group rumor
   with the usual member, order, chat and optional listing tags, followed by
   `["localpleb-refund-consent","1"]`. Its canonical JSON type is
   `escrow.refund.consent`. Bind order, revision, funding txid, vout, height,
   refund destination, net, mining fee, optional service output and settlement
   txid. The NIP-17 seal authenticates consent. No Bitcoin nonce or partial
   signature is sent. A slash command or pasted text is not authorization.
2. Accept only the counterparty's authenticated rumor for the current
   unspent deposit and funded revision. Verify with `verifyRefundConsent`.
   Retain its sealed copy before moving to `REFUND_REQUESTED`. Do not
   authorize a competing payout. A replay must not create another decision.
3. At 144 confirmations recheck the live coin and original consent.
   `approveRefund` signs the initiator + mediator leaf. The verified
   `escrow.resolution` references the consent rumor ID in `RefundConsent`.
   A status response must not generate a new signature.
4. Only the initiator can sign and claim. Verify the claim against the
   resolution before broadcast. On confirmation, count one positive for
   each participant, retaining the agreed-refund distinction from a sale.
   Rebuild ratings after a reorg; never count a pending or missing spend.

## Other outcomes

A dispute refund requires evidence and an operator decision instead of
seller consent. It uses the same outputs and script, but a confirmed adverse
ruling counts one negative for the counterparty. The payout dispute leaf
uses the counterparty and mediator instead. The cooperative MuSig2 key
path remains payout-only. The independent trader leaf at 1,008 blocks is
not a mediator decision and gives no rating. All delays run from funding.

For 100,000 sats, a cooperative payout returns 98,692 to the counterparty.
Either mediated leaf pays 98,514 to its recipient. All three pay 1,000 to
the mediator. The default trader recovery templates pay 99,674 for a
refund or 98,588 plus a 1,000 fee for a payout. Two cooperating traders
can replace those templates; the recovery leaf does not enforce a fee.
