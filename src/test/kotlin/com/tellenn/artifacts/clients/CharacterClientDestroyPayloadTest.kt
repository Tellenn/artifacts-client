package com.tellenn.artifacts.clients

import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.sun.net.httpserver.HttpServer
import com.tellenn.artifacts.models.ArtifactsCharacter
import com.tellenn.artifacts.services.ClientErrorService
import com.tellenn.artifacts.services.ws.MessageService
import com.tellenn.artifacts.utils.TimeUtils
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicReference

/**
 * Vérifie le payload réellement envoyé par [CharacterClient.destroy] : l'endpoint
 * `/my/{name}/action/delete` attend un objet `SimpleItemSchema`, un tableau déclenche un 422.
 *
 * Le serveur HTTP local remplace l'API (aucun appel réseau externe) et capture le corps de requête.
 */
class CharacterClientDestroyPayloadTest {

    private val mapper = jacksonObjectMapper().apply { registerModule(JavaTimeModule()) }
    private val capturedBody = AtomicReference<String>()
    private val characterName = "Zephyr"

    private lateinit var server: HttpServer

    @BeforeEach
    fun startServer() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/my/$characterName/action/delete") { exchange ->
            capturedBody.set(exchange.requestBody.readBytes().toString(Charsets.UTF_8))
            val payload = deleteResponse()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, payload.size.toLong())
            exchange.responseBody.use { it.write(payload) }
        }
        server.start()
    }

    @AfterEach
    fun stopServer() {
        server.stop(0)
    }

    @Test
    fun `destroy posts a SimpleItem object instead of an array`() {
        val client = CharacterClient(dependencies())

        val response = client.destroy(characterName, "copper_ore", 3)

        val body = mapper.readTree(capturedBody.get())
        assertFalse(body.isArray, "SimpleItemSchema est un objet : un tableau provoque un 422")
        assertEquals("copper_ore", body.path("code").asText())
        assertEquals(3, body.path("quantity").asInt())
        // La réponse `DeleteItemSchema` porte un SimpleItem, pas un ItemDetails.
        assertEquals("copper_ore", response.data.item?.code)
        assertEquals(3, response.data.item?.quantity)
    }

    private fun dependencies(): BaseClientDependencies = BaseClientDependencies(
        clientErrorService = mock(ClientErrorService::class.java),
        messageService = mock(MessageService::class.java),
        timeUtils = TimeUtils(),
        clientMetrics = ClientMetrics(SimpleMeterRegistry()),
        url = "http://127.0.0.1:${server.address.port}",
        key = "test-key",
    )

    private fun deleteResponse(): ByteArray = mapper.writeValueAsBytes(
        mapOf(
            "data" to mapOf(
                "cooldown" to null,
                "character" to character(),
                "item" to mapOf("code" to "copper_ore", "quantity" to 3),
            )
        )
    )

    private fun character(): ArtifactsCharacter = ArtifactsCharacter(
        name = characterName, account = "tellenn", level = 20, gold = 0,
        hp = 100, maxHp = 100, x = 0, y = 0, mapId = 0, layer = "overworld",
        inventory = emptyArray(), cooldown = 0, skin = null, task = null,
        initiative = 0, threat = 0, dmg = 0, wisdom = 0, prospecting = 0,
        criticalStrike = 0, speed = 0, haste = 0, xp = 0, maxXp = 0,
        taskType = null, taskTotal = 0, taskProgress = 0,
        miningXp = 0, miningMaxXp = 0, miningLevel = 0,
        woodcuttingXp = 0, woodcuttingMaxXp = 0, woodcuttingLevel = 0,
        fishingXp = 0, fishingMaxXp = 0, fishingLevel = 0,
        weaponcraftingXp = 0, weaponcraftingMaxXp = 0, weaponcraftingLevel = 0,
        gearcraftingXp = 0, gearcraftingMaxXp = 0, gearcraftingLevel = 0,
        jewelrycraftingXp = 0, jewelrycraftingMaxXp = 0, jewelrycraftingLevel = 0,
        cookingXp = 0, cookingMaxXp = 0, cookingLevel = 0,
        alchemyXp = 0, alchemyMaxXp = 0, alchemyLevel = 0,
        inventoryMaxItems = 100,
        attackFire = 0, attackEarth = 0, attackWater = 0, attackAir = 0,
        dmgFire = 0, dmgEarth = 0, dmgWater = 0, dmgAir = 0,
        resFire = 0, resEarth = 0, resWater = 0, resAir = 0,
        weaponSlot = null, runeSlot = null, shieldSlot = null, helmetSlot = null,
        bodyArmorSlot = null, legArmorSlot = null, bootsSlot = null,
        ring1Slot = null, ring2Slot = null, amuletSlot = null,
        artifact1Slot = null, artifact2Slot = null, artifact3Slot = null,
        utility1Slot = "", utility1SlotQuantity = 0,
        utility2Slot = "", utility2SlotQuantity = 0,
        bagSlot = null, cooldownExpiration = null,
    )
}
