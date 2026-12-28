# LEP v6 client guide: one order, one signing session

**Bitcoin Regtest and [Testnet3](testnet3.md) · Seller-last workflow** | [Simple contract diagram](escrow-v6.md)

The first two people commit **before** the deposit exists. The last person
joins **after** it confirms. That difference explains the nonce rules.

## Buying again

The listing identifies the offer, not the purchase. Within a NIP-17
participant group, each mediated **Buy** starts a fresh conversation
with a [random order ID](compact-orders.md#order-identity). **Inbox**
resumes a specific purchase. Two active purchases of the same listing
must coexist. Match the order ID, listing revision, ordered roles and
network throughout negotiation and review.

**Create escrow** keeps that order ID. Confirming the terms creates a
separate `init_event_id` for the exact `escrow.init` rumor, not a second
order or conversation. Redelivery preserves both IDs. A new purchase uses
a fresh order ID, nonce and deposit address. Preserve prior transcripts,
including [verified refusals](compact-orders.md#admission-refusals),
unresolved deposits and recovery records.
Do not infer a refund from a refund request, or a settlement from expiry.

Use `draft.orderId` from `OrderRequest.create(..., agent = true)` or
`OrderRequest.direct(...)`. If the conversation already exists, supply its
ID as `orderId` when rebuilding the listing draft. Only publish the result
of `journal.initiate(draft.draftFor(network), asyncV6 = true)`. Never send
or restore `draft.rumor` as an initiation: its template is also used by
historical external requests, which retain their event-based IDs on replay.

## Who knows what, and when?

| Participant | What they know | What they send |
|---|---|---|
| Initiator | Order terms, but no funded outpoint | `escrow.init` with a fresh public nonce |
| Mediator | Order terms and the first nonce, but no final payout sighash | `escrow.contract` with the Taproot address and a fresh public nonce |
| Counterparty | Both earlier nonces, the verified deposit and the exact payout | `escrow.fulfilled` with the last public nonce **and** partial signature |

```mermaid
sequenceDiagram
    participant I as Initiator
    participant M as Mediator
    participant C as Counterparty
    I->>M: 1. Order + public nonce A
    M->>I: 2. escrow.contract / pending: address + public nonce M
    Note over I,M: Initiator checks the address and funds it
    opt Deposit observed in the mempool
        Note over I,C: Mediator sends escrow.update / unconfirmed
    end
    Note over I,C: 3. Mediator sends escrow.update / confirmed
    Note over C: Read the original order and contract
    C->>I: 4. Deliver goods or service
    C->>M: 5. Public nonce B + partial signature B
    M->>I: 6. Verify B and send partial signature M
    I->>M: 7. Verify both, approve release and send signed payout
    Note over M: Verify the final transaction and broadcast
```

The arrows show actions in **one private NIP-17 conversation**, not separate
channels. The initiator also receives the counterparty's contribution. The
counterparty can read the history after funding and respond in one message.
See [funding observations and confirmation policy](LEP-01.md#current-v6-funding).

## What does deterministic mean?

Only the last signer may use [BIP-327 `DeterministicSign`](https://github.com/bitcoin/bips/blob/master/bip-0327.mediawiki).
The Wasm client supplies its secret signing key, the other two public nonces
aggregated together, the ordered keys, the Taproot tweak and the exact payout
sighash. Native clients use fresh randomness in the same action.

**Deterministic does not mean predictable by the other parties.** Neither
earlier signer can produce the last contribution. The mediator's step 2
message is a nonce commitment, not a pre-signed transaction.

## What must a client check?

1. **Before payment**, authenticate the order and contract. Rebuild the
   aggregate key in initiator, counterparty, mediator order. Rebuild all
   three leaves and check the tweaked output against the payment address.
   Pin A and M to the original order. A later update cannot replace either.
2. **Before signing**, check the unspent `txid:vout`, amount and script
   against the selected chain. Rebuild the payout, including both destinations,
   service fee if applicable, mining fee, sequence and locktime. Use the
   locally computed sighash, not a digest supplied by chat.
3. **At fulfillment**, verify A and M before generating B. Bind B to this
   funded order. Verify received partial signatures against the exact nonce
   tuple, keys and payout. The mediator verifies B; the initiator verifies
   B and M before releasing. Verify the final signature before broadcast.
4. **On restart**, never sign during replay. A retry resends the saved
   message, not a new signature. Reserve one-time material durably before
   signing, erase consumed seeds and secret nonces, and retain the used
   marker. If a crash leaves no saved response, stop and review the order.
   A changed transaction or fee is not a retry.

## What if the purchase fails?

| Path | Required signers | From funding |
|---|---|---|
| Refund, agreed or disputed | Initiator + mediator | 144 confirmations |
| Disputed payout | Counterparty + mediator | 144 confirmations |
| Independent recovery | Both traders | 1,008 confirmations |

LEP uses the MuSig2 key path for payout only. For an agreed refund, verify
the counterparty's authenticated consent to the exact refund, not pasted
text. For a disputed refund, require a reviewed decision. The same leaf
serves both cases.

> **Show before funding:** You cannot recover this deposit alone. A refund
> needs the mediator after about a day. Without the mediator, both traders
> must cooperate after about a week. If neither can help, the funds may
> remain locked indefinitely.

## What should survive a lost device?

After confirmation, export the recovery JSON and save the order ID separately.
Keep the file private: it identifies the participants, terms and deposit.

- **Include:** network and genesis, original order, public keys and derivation
  references, outpoint and value, Taproot keys and root, scripts and control
  blocks, destinations and fee policy.
- **Exclude:** private keys, recovery words, wallet seeds and secret nonces.
- **Restore:** unlock the same identity on another device. Verify the
  exporter's signature and independent order ID, rebuild the contract and
  check the live output. Construct only the unsigned paths whose delays have
  elapsed. No original chat or relay is required.

The package is the exporting account's record, not a dispute decision,
another participant's consent or a replacement for a co-signer.

For exact reconstruction, agreement messages, signature order and
[signed recovery examples, see LEP-04](LEP-04.md). An unresolved dispute
does not disable the two-trader leaf. A signed award is a different case:
check for existing authorizations before either trader signs again.
