# Cooperative vs. disputed escrow reputation (local pilot)

**Opt-in local regtest only.** The operator configures a separate rating identity and pilot order list.
Without both an issuer identity and an explicit pilot order list the bot must
not publish. Without a pinned issuer the app makes no reputation requests.
No CSV import, historical backfill by default or public reputation distribution.

## Policy

Measure escrow outcomes, not service quality. No reviews, votes, stars,
delivery speed, response time or satisfaction surveys. A confirmed refund
without a dispute is just as positive as a normal release. A disputed
operation gives no positive credit. Once settlement is confirmed, count
one negative for the losing trader and exclude the winner's operation.
Who opened the dispute is irrelevant. Losing is not proof of fraud.

**Product card target: `98% / 765 trades`.** The original Android card
hardcoded both values and a two-minute clock. Restore only the percentage
and count when real data exists. Omit the clock: backdated NIP-17 envelopes
cannot measure response time. No stars, new badges or placeholder scores.

## What the numbers mean

- `P` = confirmed, undisputed payouts plus confirmed, undisputed refunds.
- `N` = confirmed settlements of formal disputes this trader lost.
- `Trades` on the card means scored escrow operations, `P + N`, not sales.
  Exclude pending cases and disputes won from both counts and the denominator.
- Score = `100 * P / (P + N)`. Hide when the denominator is zero. Round
  half up to a whole percentage, reserving 100% for zero losses.
  Example: 750 positive operations and 15 disputes lost = `98% / 765 trades`.
  This describes recorded outcomes, not the probability a trader is safe.

LocalPleb can run both services. They do different jobs:

| Party | Should know | Should not receive |
| --- | --- | --- |
| Trader | Their own case and how it was counted | Other orders or case files |
| Mediator | Participants, settlement, existing evidence and adjudication | New service-quality reports |
| Marketplace and public relays | Rated key, issuer, policy and aggregate counts | Counterparties, order IDs, individual outcomes or evidence |

These are access boundaries, not anonymity from the operator. A common
administrator could correlate both services. Use a dedicated reputation
signing identity, not an escrow spending key. Configure trusted issuers
explicitly per market and network. A signature proves who made a statement,
not whether the statement is true.

## Why not publish one NIP-32 label per order?

The useful idea from the original proposal is an issuer that checks escrow
eligibility, rather than trusting screenshots or self-reported trades.
But a public kind `1985` with two `p` tags, an `a` tag and a timestamp would
publish a trading relationship. Removing names from the comment would not
fix that. Hashing a known order ID would still allow correlation.

[NIP-32](https://github.com/nostr-protocol/nips/blob/master/32.md) defines
labels, not a private review system or a standard score. Its `L` and `l`
tags can describe a label but do not encrypt the targets. LocalPleb uses
[NIP-15](https://github.com/nostr-protocol/nips/blob/master/15.md) products
(`30018`) and stalls (`30017`), not the `30402` classified listing in the
example. **Publish none of those references in a rating.** Kind `1985`
is a regular event, not an addressable profile snapshot.

## Eligibility and outcomes

Use the authenticated [LEP-01](LEP-01.md) initiation rumor ID as the
order ID. Neither a listing ID nor an ordinary two-person Buy thread is
proof of a trade. Bind the two original traders, mediator, network,
funding output and verified settlement. One funding transaction can fund
several orders: distinguish outputs by transaction ID **and output index**.

| Escrow history | Initiator | Counterparty |
| --- | --- | --- |
| Unfunded, pending, broadcast only or ordinary chat | Excluded | Excluded |
| Confirmed release without dispute | Positive | Positive |
| Confirmed refund without dispute | Positive | Positive |
| Dispute open or award not yet confirmed on-chain | Pending | Pending |
| Confirmed mediated payout to Counterparty | Negative | Excluded |
| Confirmed disputed refund to Initiator | Excluded | Negative |

For [seller-last refunds](seller-last-refunds.md), both outcomes use the
same leaf. Only an authenticated counterparty consent matched to the
decision and confirmed spend qualifies as an agreed refund. Do not infer
a dispute from the witness or fee. Exclude retired async key-path refunds
and independent trader recovery.

Require a verified spend of the bound funding output on the active chain.
Use the settlement policy's confirmation threshold, not a relay `OK` or a
mediator decision alone. Suspend eligibility and remove contributions if
the settlement is reorganized out. Recheck before reinstating; never count
an order twice. Use one contribution per network, issuer, order and trader.

## How to identify a dispute

Check whether the mediator accepted a dispute at any point, not just the
final `REFUNDED` or `COMPLETED` status. A payout after mediation cannot
turn a disputed operation into a positive. If history is missing, exclude it.

Use the authenticated [LEP-03](LEP-03.md) transition to `DISPUTED`.
A typed `/dispute`, rejected request or replay alone cannot affect a score.
Match the authenticated award to the confirmed spend. A refund awards the
Initiator; a payout awards the Counterparty. If the winner cannot be established,
exclude both rather than guessing. No separate fraud finding, feedback message
or review button is required. Never delay settlement for scoring.

## NIP-85 snapshot

Use [NIP-85](https://github.com/nostr-protocol/nips/blob/master/85.md)
kind `30382` (trusted assertion about a user). The issuer signs once.
The `d` tag is the rated trader's hex public key. `rank` is the integer
positive percentage under this issuer's algorithm. The `localpleb_*`
tags are proposed extensions, not standard NIP-85 fields. Use a separate
service key per algorithm and network. Example unsigned event template:

```json
{
  "kind": 30382,
  "tags": [
    ["d", "<rated trader pubkey hex>"],
    ["rank", "98"],
    ["localpleb_policy", "cooperation-v1"],
    ["localpleb_positive", "750"],
    ["localpleb_negative", "15"],
    ["localpleb_trades", "765"]
  ],
  "content": ""
}
```

- When the last contribution is reversed, replace the assertion with zero
  counts and **omit** `rank`. The client hides it instead of showing 0%.
  Zero positives and one negative, in contrast, is a real rank of 0.
- The pilot rebuilds from verified LEP settlements after a successful
  Core refresh, never from the CSV's final status alone. Only validated
  mediated claims have an award. The signed claim's refund flag selects
  the winner. Local pilot order selection is a test fixture, not a fair
  production sampling policy. Never trust its issuer on a public network.
- Every minute the local issuer checks its loopback assertions, retries a
  pending signed event and replaces changed scores. Refresh unchanged
  assertions after 15 days. The client hides assertions after 30 days.
  The pilot's 32-order limit gives at most 64 subjects, so one bounded
  issuer page suffices. Use a fresh dedicated issuer per pilot.

## Future public distribution (not enabled)

- Send the **same signed event** (same ID and signature) to every configured
  public reputation relay, not just LocalPleb's. Retry only missing relay
  acknowledgments. Do not use private inbox lists for distribution. Local
  regtest must never send anything to public relays.
- Query kind `30382` with trusted `authors` and a batch of `#d` keys from
  the graph-owned feed. Verify issuer, signature, ID, policy, subject,
  nonnegative integer counts and recomputed rank before display. Deduplicate
  by event ID. For the same issuer and subject keep the newest valid
  `created_at`, breaking ties by lowest lexical event ID. Never add snapshots
  from different relays. Never merge issuers or substitute seller claims.
- Publish cumulative counts in scheduled batches, not immediately after
  settlement. Hide the row without a trusted, current snapshot.
- Public counts reveal market participation and may allow inference by
  comparing snapshots, especially when traders collude. Batching reduces,
  but does not eliminate, that risk. Nostr replacement does not guarantee
  erasure. Explain this before participation. Never include order IDs,
  listing references, amounts, review text, dispute outcomes or peer keys.
  The negative count is public even if omitted: it can be inferred from
  the other counts. Individual cases remain private.

## Abuse, storage and recovery

- A mediator signature filters unauthorized issuers, not Sybil accounts.
  Paid self-trades between different keys, coordinated refunds, selective
  participation, key resets and a dishonest issuer remain possible. Quarantine
  suspicious clusters for review, not automatic punishment.
- Isolate regtest from any real market. Never count fixtures, old orders
  without consent or records from another issuer. Losing a key does not
  transfer reputation. Suspend a compromised issuer until explicitly retrusted.
- Do not write private case details to the current plaintext CSV, application logs,
  analytics, public events or crash reports. Before implementation, agree on
  encrypted storage, authorized readers, backups, retention and withdrawal.
  Keep enough private state to correct aggregates after reorgs or appeals.
  A retained receipt, public snapshot or encrypted relay copy cannot be
  promised erased.
- Fail closed if duplicate protection, chain status or safe storage is
  unavailable. The rating service failing must not interrupt escrow.

## Review cases and decisions

| Example | Expected result under the draft |
| --- | --- |
| Mango, confirmed undisputed payout | Positive for both |
| Pineapple, refund requested only | Ineligible until a confirmed settlement |
| Pineapple, confirmed undisputed refund | Positive for both |
| Watermelon, confirmed mediated refund | Initiator unchanged; one negative for the Counterparty |
| Same listing, different buyer | Separate orders; no prior case disclosed |
| Replayed wrap, wrong author, old snapshot, chain reorg | No duplicate or stale contribution |

Before public deployment decide on minimum cohort sizes, anti-wash-trading
rules, revocation and how to report issuer outages. A failed chain lookup
cannot produce a new verified snapshot; previous public copies can remain.
