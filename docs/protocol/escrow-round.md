# One escrow, from initiation to payout

LocalPleb v3, Bitcoin regtest. The **initiator** locks BTC and approves
release. The **counterparty** delivers what was agreed and receives BTC.
The **mediator** checks the evidence and publishes the available actions.
Either trader can be the listing author.

There are three participant messages, plus one payment from an external
wallet. The mediator does not sign the cooperative spend.

| Step | Who | What happens |
| --- | --- | --- |
| 1. Initiate | Initiator | `escrow.init` contains the terms, session ID, expiry and public nonce A. The device saves the secret nonce material encrypted **before** sending. |
| 2. Quote | Mediator | `escrow.contract` gives the verified escrow address, amount and QR code. |
| 3. Pay | External wallet | Signs and broadcasts the **funding transaction**. The mediator reports `unconfirmed` if it sees the deposit in the mempool. |
| 4. Confirm | Mediator | One `escrow.update` with `Status: ready` identifies the confirmed, unspent deposit, references the init message and includes the unsigned **payout PSBT**. There are zero payout signatures. |
| 5. Sign & fulfill | Counterparty | Checks the transaction and delivers. Generates nonce B, signs using both public nonces, and sends `escrow.fulfilled` with public nonce B and one partial signature. |
| 6. Verify | Mediator | Verifies the partial signature and sends `escrow.update` with `Status: fulfilled`, referencing the contribution. This proves a signature, not delivery. |
| 7. Sign & release | Initiator | Checks delivery, payout and counterparty signature. Burns the stored nonce before signing, combines both partials, verifies the final signature and sends `escrow.release` with the signed payout transaction. |
| 8. Settle | Mediator | Verifies the exact spend, broadcasts it and reports `escrow.broadcast`. Only after chain confirmation does it report `escrow.completed`. |

**Regtest status:** all eight steps have been tested with disposable
identities and a disconnected Bitcoin Core node. On a new v3 order,
**Sign & release** authorizes the exact payout and its broadcast. The bot
does not mine blocks. `RELEASE_REQUESTED` on an older order is only intent;
upgrading never spends it. This is not a production wallet.

All protocol messages are visible in encrypted NIP-17 chat. Only mediator
messages advertise `Commands`. There is no separate `escrow.fund`,
`escrow.nonce` or `escrow.proposal` message for v3.

## Cooperative refund instead of delivery

At step 5 the counterparty can choose **Sign & refund** instead of
**Sign & fulfill**. The client constructs a different PSBT paying the
initiator's order refund address and sends `escrow.refund` with a fresh
public nonce and partial signature. The mediator verifies it and replies
`refund_ready`. The initiator chooses **Accept refund** to sign and send
`escrow.refund.accept`. The bot reports `escrow.broadcast`, then
`escrow.refunded` after confirmation. No 144-block wait or mediator
signature is needed. The refund address is not the external funding wallet.

For a v3 order already marked `REFUND_REQUESTED` before the upgrade, the
counterparty can press **Status** to retrieve the refund signing button
while the original session is valid. The old request itself never signs.

## Two transactions, two signing rounds

Example: the external wallet locks **7,500 sats**. Its funding fee is
separate. The proposed spend pays **7,278 sats** to the counterparty and
**222 sats** to miners. Signing the deposit does not sign the payout.

- **MuSig2 round 1:** A travels in step 1. B travels in step 5.
- **MuSig2 round 2:** The counterparty can include its partial in step 5
  because it already has A. The initiator signs last in step 7. Bitcoin
  sees one aggregate Schnorr signature on the Taproot key path.

## Why not derive the nonces like the addresses?

An address should be reproducible. A signing nonce must be single-use.
The public nonce is safe to share; its secret material stays on the device.
Reusing secret nonce material across different signing contexts can expose
the signing key.

The timing matters. At `escrow.init` the initiator does **not** know the
funding outpoint, final payout digest or counterparty nonce. The order ID
also does not exist until the init message is complete. Restoring an identity
and order history cannot tell a device whether another copy already signed.

[BIP-327](https://github.com/bitcoin/bips/blob/master/bip-0327.mediawiki)
defines an optional `DeterministicSign` procedure. It requires the message
and the other signers' aggregate public nonce **before** producing that
signer's nonce and partial signature. The counterparty has those inputs at
step 5; the initiator does not have them at step 1. It is not a drop-in
replacement for the initiator's encrypted journal.

Today the initiator stores a fresh random seed, not a nonce derived from
the identity. Retry the same saved message, not the signing operation.
If the seed is lost, the 24-hour session expires, or the confirmed outpoint
changes, stop. A fresh signing session is needed; automatic recovery is
not implemented. Do not fund the order a second time.

Details: [coordination](LEP-01.md), [signing](LEP-02.md), [disputes](LEP-03.md).

## Recovery and implementation notes

Losing the cooperative seed does not disable the delayed refund path.
See [human mediation](LEP-03.md). After `/dispute`, both traders can send
`/evidence <statement>` in the order chat. At 144 funding confirmations
the mediator may manually award a refund or payout. The awarded trader
must **Sign & claim**. For 7,500 sats the script path returns 7,100 sats
after a 400-sat mining fee. The bot neither selects a winner nor mines.

The Python notes below are a design reference, not executable project
code. Current v3 has no 1% mediator output. The Kotlin client can resend
the exact signed release **after** its encrypted self-wrap is saved. A
crash between nonce consumption and that save cannot safely be retried
with the same nonce. Do not restore an old journal to fill this gap.

Here is the complete Python implementation and architectural spec for Steps 7–8 (escrow.release and mediator broadcast verification) so you can finish the live cooperative release loop in LocalPleb v3.

Step 7: Initiator (escrow.release)

Before signing, the initiator must atomically load and burn (zeroize/delete) the stored secnonce_A from its encrypted local journal so a crash or retry can never sign a different sighash with the same nonce.

Initiator Execution Checklist

1. Verify Inputs:
	• Confirm the payout PSBT matches the agreed contract (amount_sats, counterparty payout address, and 1% mediator fee output if applicable).
	• Verify the counterparty's partial_sig_B against pubnonce_A, pubnonce_B, the aggregated Taproot key Q, and the exact Taproot key-path sighash (SIGHASH_DEFAULT = 0x00).
2. Burn secnonce_A Before Signing:
	• Read secnonce_A into memory, delete/overwrite the encrypted record on disk, and fsync before calling sign().
	• Save the resulting finished escrow.release message so network retries resend the already-signed transaction rather than re-running sign().
3. Aggregate & Finalize:
	• Compute partial_sig_A, combine sig = partial_sig_agg([partial_sig_A, partial_sig_B], agg_nonce), and verify the final 64-byte BIP-340 Schnorr signature against Q and sighash.
	• Attach the 64-byte signature as the single Taproot key-path witness item (witness = [sig]) and serialize the raw transaction hex.

Python Reference (step7_initiator_release.py)

python
import hashlib

def complete_step7_release(
    tx_unsigned,
    sighash: bytes,
    secnonce_a: bytearray,
    pubnonce_a: bytes,
    pubnonce_b: bytes,
    partial_sig_b: bytes,
    keyagg_ctx,
    taptweak_hash: bytes,
    sk_initiator: bytes,
    musig2_lib,
) -> dict:
    # 1. Aggregate public nonces and compute session context
    agg_nonce = musig2_lib.nonce_agg([pubnonce_a, pubnonce_b])
    session_ctx = musig2_lib.SessionContext(
        agg_nonce=agg_nonce,
        pubkeys=keyagg_ctx.ordered_pubkeys,
        tweaks=[taptweak_hash],
        is_xonly=[True],
        msg=sighash,
    )

    # 2. Verify Counterparty's Step 5 partial signature before touching secnonce_A
    if not musig2_lib.partial_sig_verify(
        partial_sig_b, pubnonce_b, keyagg_ctx.counterparty_pk, session_ctx
    ):
        raise ValueError("Invalid counterparty partial signature in escrow.fulfilled")

    # 3. Copy secnonce_A into local buffer and immediately zeroize the caller's buffer
    # (Ensure disk deletion + fsync happened immediately prior to this call)
    local_secnonce = bytes(secnonce_a)
    for i in range(len(secnonce_a)):
        secnonce_a[i] = 0

    # 4. Produce Initiator's partial signature and aggregate into final 64-byte Schnorr sig
    partial_sig_a = musig2_lib.sign(local_secnonce, sk_initiator, session_ctx)
    final_schnorr_sig = musig2_lib.partial_sig_agg(
        [partial_sig_a, partial_sig_b], session_ctx
    )

    # 5. Verify final 64-byte signature against the tweaked Taproot output key Q
    tweaked_xonly_q = musig2_lib.get_xonly_pk(session_ctx)
    if not musig2_lib.schnorr_verify(sighash, tweaked_xonly_q, final_schnorr_sig):
        raise RuntimeError("Aggregated Schnorr signature failed Taproot Q verification")

    # 6. Inject 1-item Taproot key-path witness and serialize raw transaction
    tx_signed = tx_unsigned.clone()
    tx_signed.vin[0].witness = [final_schnorr_sig]
    raw_tx_hex = tx_signed.serialize_with_witness().hex()
    txid = hashlib.sha256(hashlib.sha256(tx_signed.serialize_no_witness()).digest()).digest()[::-1].hex()

    return {
        "type": "escrow.release",
        "txid": txid,
        "raw_tx": raw_tx_hex,
    }
Usa el código con precaución.

Step 8: Mediator Verification & Broadcast (escrow.broadcast -> escrow.completed)

When the mediator receives escrow.release in the NIP-17 chat, it must treat the incoming transaction as untrusted until it verifies that the initiator did not alter the payout outputs before signing.

Mediator Verification Checklist

1. Exact Output & Input Match:
	• Decode raw_tx and verify vin[0].prevout matches the confirmed deposit outpoint from Step 4 (escrow.update with Status: ready).
	• Verify vout matches the Step 4 unsigned PSBT outputs byte-for-byte (exact counterparty payout script/amount and exact 1% mediator fee script/amount).
2. Mempool Acceptance Check (testmempoolaccept):
	• Call Bitcoin Core RPC testmempoolaccept(["<raw_tx_hex>"]) before broadcasting to catch fee-rate, dust, or witness errors cleanly.
3. Broadcast & Two-Stage Status Reporting:
	• Broadcast via sendrawtransaction("<raw_tx_hex>") and immediately publish escrow.broadcast in the NIP-17 room with the txid.
	• Poll getrawtransaction(txid, True) until confirmations >= 1, then publish escrow.completed and close the session.

Python Reference (step8_mediator_settle.py)

python
def verify_and_broadcast_step8(
    raw_tx_hex: str,
    expected_outpoint: tuple[str, int],
    expected_outputs: list[tuple[bytes, int]],
    btc_rpc,
    decode_tx,
) -> dict:
    tx = decode_tx(bytes.fromhex(raw_tx_hex))

    # 1. Confirm it spends the exact confirmed escrow UTXO
    if len(tx.vin) != 1 or (tx.vin[0].txid, tx.vin[0].vout) != expected_outpoint:
        raise ValueError("Transaction does not spend the confirmed escrow deposit outpoint")

    # 2. Confirm outputs match the agreed Step 4 PSBT (protects counterparty + 1% mediator fee)
    actual_outputs = [(out.script_pubkey, out.value_sats) for out in tx.vout]
    if actual_outputs != expected_outputs:
        raise ValueError("Transaction outputs deviate from the agreed payout PSBT")

    # 3. Validate script/signature and policy rules against regtest mempool
    mempool_res = btc_rpc.testmempoolaccept([raw_tx_hex])[0]
    if not mempool_res.get("allowed"):
        raise ValueError(f"Mempool rejected release tx: {mempool_res.get('reject-reason')}")

    # 4. Broadcast to network
    txid = btc_rpc.sendrawtransaction(raw_tx_hex)
    return {
        "type": "escrow.broadcast",
        "txid": txid,
        "status": "broadcast",
    }
Usa el código con precaución.

Edge-Case Rules to Lock In Before Live Testing


Failure Scenario	Required Behavior
Initiator crashes after Step 7 sign() but before sending escrow.release	Because secnonce_A was burned before signing and the signed escrow.release payload was persisted first, restart simply re-emits the saved escrow.release message.
Initiator modifies vout in Step 7 to drop the 1% fee	Mediator's actual_outputs != expected_outputs check rejects it; if the initiator stalls, the counterparty + mediator settle via the Tapscript leaf after the CSV delay.
Deposit reorgs or RBF-replaces outpoint after Step 4	Never reuse secnonce_A on a new outpoint; abort the session (Status: expired/invalidated) and open a fresh escrow.init with a new nonce.

Edge-Case Rules to Lock In Before Live TestingExportar a Hojas de cálculo
Would you like to write the regtest integration test covering Steps 1–8 end-to-end (including an intentional bad-output tamper test in Step 7 and a CSV dispute fallback test)?
