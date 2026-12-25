# LEP regtest.6: payout fees (v4 initiation)

Applies only to new disconnected-regtest orders with a service fee. Retain
the v3 key path, leaves, delay, nonce lifecycle and live beneficiary claim.
Previously accepted orders always replay with their original terms.

For gross integer sats `G`, compute `F = G / 100` rounded down. If `F < 330`,
use the original v3 initiation and charge zero. Otherwise use the v4 tag
`localpleb-escrow-init-v4` for listings or `localpleb-escrow-direct-v4` with
value `"1"` for direct orders. Append these fields in order after
`DisputeBlocks`, before `SessionId`, `ExpiresAt` and `PublicNonce`:

```json
{
    "FeePolicy": "payout-1pct-p2tr-v1",
    "MediatorFeeSat": 1000,
    "PayoutMiningSat": 308,
    "ClaimMiningSat": 486,
    "RefundMediatorFeeSat": 0
}
```

The example is for 100,000 sats. Recompute the exact canonical body and
reject unknown or changed terms. Keep the `LocalPleb/AgentEscrow/v3` hash
domain: the added fields are part of the key reference. Using the agreed
mediator's x-only Nostr identity, derive a distinct child using the same
method as `seller-payout`, with purpose `operator-fee`, then apply the
key-only Taproot tweak. Never substitute the dispute key or trust a
destination from a packet. Retain the authenticated order for recovery.

| Spend | vout 0 | vout 1 | Miner |
| --- | --- | --- | ---: |
| Payout, including cooperative recovery | counterparty G - F - 308 | mediator F | 308 |
| Mediated payout | counterparty G - F - 486 | mediator F | 486 |
| Refund, including cooperative recovery | initiator G - 222 | none | 222 |
| Mediated refund | initiator G - 400 | none | 400 |

`FeeSat` is mining only. `PayoutSat` is net. For two outputs add
`MediatorFeeSat` and `MediatorAddress` to the ready update, resolution and
recovery proposal. The serialized release or mediation plan carries
`service: {sats, address}`; a mediated plan also carries `mining: 486`.
Append `MediatorOutput: {sats, address}` to the signed fulfillment.
Omit the service fields for one output. Check every output, order, script,
amount, prevout, digest and transaction against the locally reconstructed
plan before signing. SIGHASH_DEFAULT commits to both outputs but two traders
can jointly sign another spend. The service fee is not a consensus covenant.
