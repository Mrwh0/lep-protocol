package com.localpleb.shared.nostr.nip17

import com.localpleb.shared.crypto.generateRandomKeyPair
import com.localpleb.shared.crypto.importPublicKeyFromXOnlyHex
import com.localpleb.shared.crypto.nip44.Nip44v2
import com.localpleb.shared.crypto.secp.PrivateKey
import com.localpleb.shared.crypto.signHashSchnorr
import com.localpleb.shared.crypto.util.XOnlyHexKey
import com.localpleb.shared.crypto.util.sha256
import com.localpleb.shared.crypto.util.toHex
import com.localpleb.shared.nostr.EventFactory
import com.localpleb.shared.nostr.util.EventTemplate
import com.localpleb.shared.nostr.models.NostrEnvelope
import com.localpleb.shared.nostr.util.randomTimeUpTo2DaysInThePast
import com.localpleb.shared.nostr.verify
import kotlinx.serialization.json.Json

/**
 * NIP-17 gift-wrap helpers: rumor (kind 14, unsigned) -> encrypted per
 * participant -> seal (kind 13, signed by the sender) -> encrypted ->
 * gift wrap (kind 1059, signed by a fresh throwaway key).
 */
fun createEncryptedRumorKind14(
    senderPriv: PrivateKey,
    participants: List<XOnlyHexKey>,
    content: String,
    subject: String,
): List<String> {
    val rumorKind14 = EventFactory.createUnsignedEvent(
        pubkeyHex = senderPriv.xOnlyPublicKey().value.toHex(),
        kind = 14,
        content = content,
        tagsBuilder = {
            participants.forEach { p(it) }
            subject(subject)
        }
    )
    val rumorJson = Json.encodeToString(NostrEnvelope.serializer(), rumorKind14.copy(sig = null))
    val nip44v2 = Nip44v2()
    return participants.map { participantHex ->
        val receiverPub = importPublicKeyFromXOnlyHex(participantHex)
        val nip44Key = nip44v2.computeConversationKey(senderPriv, receiverPub)
        nip44v2.encryptPayload(rumorJson, nip44Key)
    }
}

fun createASingleEncryptedSealKind13andGiftWrapKind1059(
    senderPriv: PrivateKey,
    encryptedRumorPayload: String,
    participant: XOnlyHexKey,
): String {
    val seal = encryptedSeal(senderPriv, encryptedRumorPayload)
    val (key, _) = generateRandomKeyPair()
    return try {
        val event = EventFactory.createSignedEvent(key.xOnlyPublicKey().value.toHex(),
            giftTemplate(key, seal, participant)) { signHashSchnorr(it, key) }
        Json.encodeToString(NostrEnvelope.serializer(), event)
    } finally {
        key.value.fill(0)
    }
}

private fun encryptedSeal(senderPriv: PrivateKey, encryptedRumorPayload: String): String {
    val sealKind13 = EventFactory.createSignedEvent(
        pubkeyHex = senderPriv.xOnlyPublicKey().value.toHex(),
        template = EventTemplate.create(
            kind = 13,
            content = encryptedRumorPayload,
            createdAt = randomTimeUpTo2DaysInThePast(),
            tagsBuilder = { },
        ),
        signer = { eventIdToSign -> signHashSchnorr(eventIdToSign, senderPriv) }
    )
    return Json.encodeToString(NostrEnvelope.serializer(), sealKind13)
}

private fun giftTemplate(randomPriv: PrivateKey, sealJson: String, participant: String): EventTemplate {
    val nip44v2 = Nip44v2()
    val receiverPub = importPublicKeyFromXOnlyHex(participant)
    val nip44Key = nip44v2.computeConversationKey(randomPriv, receiverPub)
    val encryptedSealPayload = nip44v2.encryptPayload(sealJson, nip44Key)

    return EventTemplate.create(GIFT_WRAP, encryptedSealPayload, randomTimeUpTo2DaysInThePast()) { p(participant) }
}

/** Complete sender-key work before suspending for optional outer-envelope proof. */
class SealedChat internal constructor(private val seal: String, private val recipient: String) {
    suspend fun wrap(proof: suspend (String, EventTemplate) -> EventTemplate): NostrEnvelope {
        val (key, _) = generateRandomKeyPair()
        return try {
            val author = key.xOnlyPublicKey().value.toHex()
            val original = giftTemplate(key, seal, recipient)
            val mined = proof(author, original)
            require(mined.copy(tags = original.tags) == original && mined.tags.dropLast(1) == original.tags)
            require(mined.tags.last().firstOrNull() == "nonce")
            EventFactory.createSignedEvent(author, mined) { signHashSchnorr(it, key) }
        } finally {
            key.value.fill(0)
        }
    }
}

fun createNip17Events(
    senderPriv: PrivateKey,
    participants: List<XOnlyHexKey>,
    content: String,
    subject: String
): List<String> {
    val members = (participants + senderPriv.xOnlyPublicKey().value.toHex()).distinct()
    val rumorEncryptedPayload = createEncryptedRumorKind14(
        senderPriv = senderPriv,
        participants = members,
        content = content,
        subject = subject
    )
    return members.mapIndexed { idx, participant ->
        createASingleEncryptedSealKind13andGiftWrapKind1059(
            senderPriv = senderPriv,
            encryptedRumorPayload = rumorEncryptedPayload[idx],
            participant = participant
        )
    }
}

const val GIFT_WRAP = 1059
const val CHAT_MESSAGE = 14
private const val SEAL = 13

private fun encryptRumor(key: PrivateKey, rumor: NostrEnvelope, recipient: String): String {
    require(rumor.pubkey == key.xOnlyPublicKey().value.toHex() && rumor.kind == CHAT_MESSAGE)
    val cipher = Nip44v2()
    return cipher.encryptPayload(
        Json.encodeToString(NostrEnvelope.serializer(), rumor.copy(sig = null)),
        cipher.computeConversationKey(key, importPublicKeyFromXOnlyHex(recipient))
    )
}

fun sealChat(key: PrivateKey, rumor: NostrEnvelope, recipient: String) =
    SealedChat(encryptedSeal(key, encryptRumor(key, rumor, recipient)), recipient)

fun wrapMessage(key: PrivateKey, rumor: NostrEnvelope, recipient: String): NostrEnvelope {
    val encrypted = encryptRumor(key, rumor, recipient)
    return Json.decodeFromString(
        NostrEnvelope.serializer(), createASingleEncryptedSealKind13andGiftWrapKind1059(key, encrypted, recipient)
    )
}

/** Unwrap a kind 1059 gift wrap -> the inner kind 13 seal. */
fun handleKind1059Event(
    envelope: NostrEnvelope,
    recipientPriv: PrivateKey,
    nip44v2: Nip44v2 = Nip44v2()
): NostrEnvelope {
    require(envelope.kind == GIFT_WRAP && envelope.verify())
    val recipient = recipientPriv.xOnlyPublicKey().value.toHex()
    require(envelope.tags.singleOrNull { it.firstOrNull() == "p" }?.getOrNull(1) == recipient)
    val senderPub = importPublicKeyFromXOnlyHex(envelope.pubkey)
    val nip44Key = nip44v2.computeConversationKey(recipientPriv, senderPub)
    val decryptedInfo = nip44v2.decrypt(envelope.content, nip44Key)
    val decryptedContent = nip44v2.unpad(decryptedInfo.ciphertext)
    return Json.decodeFromString(NostrEnvelope.serializer(), decryptedContent)
}

/**
 * Unwrap a kind 13 seal -> the inner kind 14 rumor. Returns null if the seal's
 * pubkey doesn't match the rumor's pubkey (NIP-17 anti-impersonation check).
 */
fun handleKind13Event(
    kind13Envelope: NostrEnvelope,
    recipientPriv: PrivateKey,
    nip44v2: Nip44v2 = Nip44v2()
): NostrEnvelope? {
    if (kind13Envelope.kind != SEAL || kind13Envelope.tags.isNotEmpty() || !kind13Envelope.verify()) return null
    val kind13SenderPub = importPublicKeyFromXOnlyHex(kind13Envelope.pubkey)
    val nip44Key = nip44v2.computeConversationKey(recipientPriv, kind13SenderPub)
    val decryptedInfo = nip44v2.decrypt(kind13Envelope.content, nip44Key)
    val decryptedContent = nip44v2.unpad(decryptedInfo.ciphertext)
    val rumor = Json.decodeFromString(NostrEnvelope.serializer(), decryptedContent)
    val template = EventTemplate(rumor.kind, rumor.tags, rumor.content, rumor.createdAt)
    val id = sha256(template.toCanonicalJson(rumor.pubkey).encodeToByteArray()).toHex()
    val recipient = recipientPriv.xOnlyPublicKey().value.toHex()
    return rumor.takeIf {
        it.kind == CHAT_MESSAGE && it.sig.isNullOrEmpty() && it.id == id && it.pubkey == kind13Envelope.pubkey &&
            (it.pubkey == recipient || it.tags.any { tag -> tag.firstOrNull() == "p" && tag.getOrNull(1) == recipient })
    }
}

/** Full NIP-17 unwrap: gift wrap (1059) -> seal (13) -> rumor (14). */
fun handleKind1059EventFull(
    kind1059Envelope: NostrEnvelope,
    recipientPriv: PrivateKey
): NostrEnvelope? {
    val kind13Envelope = handleKind1059Event(kind1059Envelope, recipientPriv)
    return handleKind13Event(kind13Envelope, recipientPriv)
}
