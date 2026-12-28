package com.localpleb.shared.escrow

import com.localpleb.shared.crypto.encodeNostrBech32
import com.localpleb.shared.crypto.generateRandomKeyPair
import com.localpleb.shared.crypto.secp.PrivateKey
import com.localpleb.shared.crypto.signHashSchnorr
import com.localpleb.shared.nostr.EventFactory
import com.localpleb.shared.nostr.models.ListingDirection
import com.localpleb.shared.nostr.models.ProductContent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EscrowInitTest {
    private val funder = generateRandomKeyPair().first
    private val peer = generateRandomKeyPair().first
    private val mediator = generateRandomKeyPair().first.xOnlyPublicKey().value.toHexString()
    private fun PrivateKey.pub() = xOnlyPublicKey().value.toHexString()
    private fun listing(author: PrivateKey, price: String = "7500.0") = EventFactory.createSignedEvent(
        author.pub(), 30018,
        """{"id":"1","stall_id":"2","name":"Nectar","description":"One bottle","currency":"SAT","price":$price}"""
    ) { signHashSchnorr(it, author) }

    @Test
    fun eitherParticipantCanPublishButOnlyTheInitiatorFunds() {
        for (author in listOf(funder, peer)) {
            val event = listing(author)
            val id = newOrderId()
            val request = OrderRequest.create(funder.pub(), mediator, event, true, peer.pub(), id)
            assertEquals(id, request.orderId)
            assertEquals(id, request.order.reference)
            val init = Json.parseToJsonElement(request.rumor.content).jsonObject
            assertEquals("escrow.init", init.getValue("Type").jsonPrimitive.content)
            assertEquals("7500", init.getValue("Amount").jsonPrimitive.content)
            assertEquals("One bottle", init.getValue("Description").jsonPrimitive.content)
            assertFalse("OrderId" in init)
            assertEquals(encodeNostrBech32("npub", funder.xOnlyPublicKey().value),
                init.getValue("Initiator").jsonPrimitive.content)
            val replay = OrderRequest.parse(request.rumor, mediator)
            assertEquals(listOf(funder.pub(), peer.pub(), mediator), replay.members)
            assertEquals(request.rumor.id, replay.order.reference)
            assertEquals(request.agentAddresses, replay.agentAddresses)
            assertFails { OrderRequest.parse(request.rumor.copy(pubkey = peer.pub()), mediator) }
            for (field in listOf("Amount", "Counterparty", "Mediator", "ListingId", "Description", "Network")) {
                val changed = request.rumor.content.replace("\"$field\"", "\"Wrong\"")
                assertFails { OrderRequest.parse(request.rumor.copy(content = changed), mediator) }
            }
        }
    }

    @Test
    fun signedDirectionPinsTheFunderWithoutEquatingBuyWithFund() {
        for (direction in ListingDirection.entries) {
            val item = ProductContent("1", "s", "Offer", currency = "SAT", price = 7500f, direction = direction)
            val event = EventFactory.createSignedEvent(funder.pub(), 30018, Json.encodeToString(item)) {
                signHashSchnorr(it, funder)
            }
            val authorPays = direction in setOf(ListingDirection.BUY_WITH_BTC, ListingDirection.SELL_BTC)
            val payer = if (authorPays) funder.pub() else peer.pub()
            val recipient = if (authorPays) peer.pub() else funder.pub()
            val request = OrderRequest.create(payer, mediator, event, true, recipient)
            assertEquals(payer, request.initiator)
            assertEquals(recipient, request.counterparty)
            assertFails { OrderRequest.create(recipient, mediator, event, true, payer) }
        }
    }

    @Test
    fun rejectsUnrelatedListingsAndRoundedPrices() {
        val unrelated = listing(generateRandomKeyPair().first)
        assertFails { OrderRequest.create(funder.pub(), mediator, unrelated, true, peer.pub()) }
        assertFails { OrderRequest.create(funder.pub(), mediator, listing(peer, "7500.00001"), true) }
        assertFails { OrderRequest.create(funder.pub(), mediator, listing(peer, "551"), true) }
        assertFails { OrderRequest.create(funder.pub(), mediator, listing(funder), true) }
    }

    @Test
    fun actionBodyMustMatchTheAuthenticatedCommand() {
        val id = "ab".repeat(32)
        val command = EscrowCommand.create(EscrowAction.RELEASE, id, 4)
        val event = command.chatMessage(funder.pub(), mediator, peer.pub(), command.actionJson())
        assertTrue(event.content.contains("escrow.release"))
        assertEquals(command, EscrowCommand.parse(event, mediator))
        assertFails { EscrowCommand.parse(event.copy(content = event.content.replace(id, mediator)), mediator) }
    }
}
