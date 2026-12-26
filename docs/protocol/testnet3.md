# Testnet3: the same v6 escrow on another chain

The [three-party workflow](escrow-v6.md) is unchanged. Testnet3 is selected
before making the first nonce. Never convert an existing order.

```kotlin
val draft = OrderRequest.create(initiator, mediator, listing, agent = true)
val order = journal.initiate(draft.draftFor(BitcoinNetwork.TESTNET3), asyncV6 = true)
```

1. Check the authenticated `escrow.init`: `Network` is `testnet3` and
   `Genesis` is `000000000933ea01ad0ee984209779baaec3ced90fa3f408719526f8d77f4943`.
   Require canonical v6 terms and the mediated refund policy. The invitation
   and network-bound terms determine the key reference. Subsequent messages
   refer to the exact order ID. Reject another chain before accepting an order.
2. Check the mediator's network and genesis against the selected chain.
   Rebuild the keys, script tree, address and all payment outputs. Testnet4
   also uses `tb1`; a matching address prefix is not a network check.
3. Confirm the exact unspent deposit before signing. The reference app and
   bot each query `https://blockstream.info/testnet/api`, check block zero,
   the funding block hash and a stable tip. This is a shared trust assumption,
   not two independent confirmations. Only public data and a fully signed
   transaction for broadcast belong at the API. No secrets or chat messages.
4. Sign the original transaction only. The funding fee is separate from
   the committed settlement fees. A timeout is not proof of failure. Check
   the original txid and resend only the same bytes if still eligible.

The cooperative payout uses MuSig2. Agreed and disputed mediated refunds
require initiator and mediator after 144 confirmations. A disputed payout
requires counterparty and mediator after 144. Without the mediator, both
traders can [agree on a refund or payout](LEP-04.md) after the original
signing window and 1,008 confirmations.
Block intervals on Testnet3 vary substantially; wall-clock times are estimates.

Pin the trusted mediator for each network. The same identity may serve both;
keep signing journals, wallet indexes, chain observations and backups separate.
Regtest retains its historical wire bytes. Testnet4 and mainnet escrow stay
disabled. The app uses one private conversation regardless of chain.
