# Bitcoin escrow: MuSig2 + Tapscript

The **initiator** funds the escrow. The **counterparty** delivers the goods or service. The **mediator** checks the payment and helps resolve disputes. Nobody can spend alone.

## How a purchase works

```mermaid
sequenceDiagram
    participant I as Initiator
    participant M as Mediator
    participant C as Counterparty
    I->>M: 1. Start order + public nonce
    M->>I: 2. Escrow address + public nonce
    Note over I,C: Initiator funds the Taproot address
    M->>C: 3. Funding confirmed
    C->>I: 4. Deliver goods or service
    C->>M: 5. Send public nonce + partial signature
    M->>I: 6. Verify and add partial signature
    I->>M: 7. Release payment with the final signature
    Note over I,C: Mediator broadcasts the payout to the counterparty
```

All three use one private chat. The counterparty can stay offline until funding is confirmed. **MuSig2** combines their three partial signatures into one Bitcoin signature, with no timelock.

## What if the purchase doesn't go as planned?

The same Taproot deposit has three **Tapscript** backup paths:

| Outcome | Who signs | Wait from funding |
|---|---|---|
| Refund the initiator | Initiator + mediator | 144 blocks (~1 day) |
| Pay the counterparty after a dispute | Counterparty + mediator | 144 blocks (~1 day) |
| Recover without the mediator | Initiator + counterparty | 1,008 blocks (~1 week) |

For an agreed refund, the counterparty consents in chat. Otherwise, the mediator reviews the dispute. Both refunds use the first backup path, not MuSig2.

[For implementers: nonces, retries and recovery](escrow-v6-client.md)

[Wire format and signed transcripts: cooperative payout and both dispute awards](seller-last-settlement.md)
