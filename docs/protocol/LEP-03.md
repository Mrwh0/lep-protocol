# LEP-03: human mediation on local Bitcoin regtest

For seller-last v6 see the [award and claim transcripts](seller-last-settlement.md#reviewed-disputes).
They include both a refund with a service output and a payout below its threshold.

LEP-01 implements opening a dispute. The operator records the authenticated
requester, notifies the original participants and blocks further release or
refund requests while disputed. Participants can still use ordinary encrypted
chat. The local v3 implementation adds evidence messages, a human decision
in the mediator terminal and an explicit claim in Android or Wasm.

Opening a dispute does not spend or freeze the Bitcoin output. The two
delayed script paths require the corresponding trader and mediator after
144 blocks. The delay is not an automatic refund or an adjudication deadline.

## How a dispute proceeds

1. Either trader selects **Dispute** on an eligible mediator update. Wait
   for `disputed`. The mediator records who opened it, not who should win.
2. In that order's chat, each trader can send one or more literal messages
   starting with `/evidence `, for example `/evidence Delivery was due
   Monday and I have not received it.` Both traders and the mediator see
   these messages. Never include keys, passwords or private recovery data.
   Ordinary chat remains visible but is not indexed as case evidence.
3. The human mediator checks the signed listing (if any), agreed terms, both
   accounts of delivery and any independently verifiable supporting
   information. Give both participants a chance to reply. If the evidence
   is insufficient, request clarification and leave the case disputed.
   There is no automatic judgement based on silence or time.
4. Once the deposit has 144 confirmations, the human can award **refund**
   to the initiator or **payout** to the counterparty. The bot signs only
   the selected script path. This is a binding authorization, not a poll.
5. Both traders receive `escrow.resolution`. Only the beneficiary sees
   **Sign & claim 7100 sats** for a 7,500-sat order. They verify the reason,
   destination and amount. Clicking signs the transaction and authorizes
   its broadcast. No other trader signature or original device is needed.
6. The bot verifies the exact claim, tests it with Core, broadcasts it and
   sends `escrow.broadcast`. After mining, both see `escrow.refunded` for
   a refund or `escrow.completed` for a payout, with `Path: mediated`.

## Local mediator procedure

Use the **running local bot's terminal**, not a shell, chat or HTTP client.
For a detached GNU Screen session use `screen -r escrow-bot`; detach with
Ctrl-A then D. Run the bot with a private terminal, **without transcript
logging**, because review displays decrypted evidence. No terminal means
no award command. Use the full 64-character order ID.

```text
review <order-id> refund
review <order-id> payout
```

Review does not sign, spend or mine. It prints terms, funding outpoint,
first eligible block height, proposed output, submitted statements and
a review token. Verify that all intended evidence appears. A relay
acknowledgment alone is not proof of receipt. The bot accepts up to 32
evidence rumors per trader, each at most 4,096 characters including the
prefix, subject to the client's message limit. It deduplicates rumor IDs.
Late evidence is not added after an award. At least one statement is
required, but fairness and checking disputed facts remain human duties.

**Choose one** command only after review. Replace the placeholders; the
reason is shared with both traders. Do not paste untrusted statements as
commands. An award cannot be revoked or replaced in this prototype.

```text
award <order-id> refund <review-token> <reason>
award <order-id> payout <review-token> <reason>
```

The token binds the order, revision, requester, outpoint, unlock height,
outcome, destination, amounts and ordered evidence IDs. It prevents stale
decisions, not unauthorized terminal access. Protect the operator account
and terminal. New evidence invalidates the token. The bot rechecks the
confirmed unspent coin and maturity before signing. A decision alone does
not broadcast. If the beneficiary is offline, delivery or signing waits.

## Wire and transaction rules

- Use the existing authenticated three-member NIP-17 group, order event
  reference and, for listed orders only, listing subject. A participant cannot issue an award.
  `/claim` in mediator `Commands` identifies the beneficiary's button;
  typing a word is not a signature. Participants never issue `Commands`.
- `escrow.resolution` includes the reviewed outcome, reason, review digest,
  unsigned transaction, txid, destination, amount, fee and mediator
  signature. The client independently reconstructs the spend and verifies
  the mediator's signature. It does not independently query a full node.
- The transaction is version 2, one input at sequence 144, locktime zero,
  one deterministic P2TR output, 400 sats fixed test mining fee, no change
  or mediator output. Reject dust. Funding at height H first permits
  inclusion in block H+144, i.e. mempool admission at tip H+143.
- The beneficiary sends `escrow.claim.refund` or `escrow.claim.payout`
  containing the order, revision, invitation ID, exact decision rumor ID,
  txid and signed transaction. The four witness items are the mediator
  signature, beneficiary signature, selected script and control block.
  Both signatures use SIGHASH_DEFAULT. Neither uses the MuSig2 journal.
- The operator persists encrypted evidence, decisions and accepted claim
  wraps. A restart rechecks the same signed transaction. A conflicting
  spend, reorg or missing coin requires investigation, not a new award.
  No split awards, appeal process or automatic mining are implemented.

## Recovery without the cooperative nonce

The initiator and mediator can independently reconstruct their script-path
keys from their respective identities and the authenticated v3 initiation.
Keep the full original invitation, not just its ID. Verify the funding
outpoint and contract against the chain. Neither signer needs the lost
MuSig2 seed, the counterparty's signature, or the other signer's private key.
The 24-hour signing expiry and the 144-block relative lock are separate.

The refund leaf enforces the delay and both signatures, **not** the refund
destination. Both signers must check the exact output, amount and fee before
signing. A previously released valid cooperative transaction can still spend
the same coin. A dispute is not proof of entitlement to a refund.

## Reproduce the test

With wallet-enabled Core in `build/escrow-wallet-core/bin`, run:

```sh
LOCALPLEB_CORE_TEST=1 ./gradlew :serverApp:test --tests '*KeyPathRegtestTest'
```

The dispute tests use separate offline nodes and disposable identities.
It opens `/dispute`, discards the cooperative seed, restarts the mediator,
checks both inboxes and rejects late fulfillment. It then recovers the
order from the encrypted invitation. The direct script test checks that
Core rejects the refund one block early,
and rejects missing or wrong signers at maturity. The first eligible
inclusion height is the funding height plus 144.

The test confirms a 7,100-sat refund from 7,500 sats with a 400-sat test
mining fee. It checks a subsequent spend using the restored initiator key
with `testmempoolaccept` only. There is no mediator fee in this fixture.
The reviewed refund and payout tests additionally exercise the operator
console logic, stale review rejection, authenticated participant claims,
restart, tamper rejection, broadcast and confirmed notices for both traders.
