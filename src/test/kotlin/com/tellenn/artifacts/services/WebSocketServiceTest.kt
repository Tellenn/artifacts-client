package com.tellenn.artifacts.services

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.tellenn.artifacts.AppConfig
import com.tellenn.artifacts.clients.AccountClient
import com.tellenn.artifacts.clients.responses.ArtifactsResponseBody
import com.tellenn.artifacts.config.CharacterConfig.Companion.getPredefinedCharacters
import com.tellenn.artifacts.models.ArtifactsCharacter
import com.tellenn.artifacts.services.battlesim.BattleSimulatorService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.*
import okhttp3.WebSocket
import java.io.IOException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

class WebSocketServiceTest {

    private lateinit var merchantService: MerchantService
    private lateinit var accountClient: AccountClient
    private lateinit var bankService: BankService
    private lateinit var movementService: MovementService
    private lateinit var gatheringService: GatheringService
    private lateinit var threadService: ThreadService
    private lateinit var battleService: BattleService
    private lateinit var battleSimulatorService: BattleSimulatorService
    private lateinit var monsterService: MonsterService
    private lateinit var characterService: CharacterService
    private lateinit var mapService: MapService
    private lateinit var eventMetrics: EventMetrics
    private lateinit var equipmentService: EquipmentService
    private lateinit var webSocketService: WebSocketService

    @BeforeEach
    fun setUp() {
        merchantService = mock(MerchantService::class.java)
        accountClient = mock(AccountClient::class.java)
        bankService = mock(BankService::class.java)
        movementService = mock(MovementService::class.java)
        gatheringService = mock(GatheringService::class.java)
        threadService = mock(ThreadService::class.java)
        battleService = mock(BattleService::class.java)
        battleSimulatorService = mock(BattleSimulatorService::class.java)
        monsterService = mock(MonsterService::class.java)
        characterService = mock(CharacterService::class.java)
        mapService = mock(MapService::class.java)
        eventMetrics = mock(EventMetrics::class.java)
        equipmentService = mock(EquipmentService::class.java)
        webSocketService = WebSocketService(
            merchantService, accountClient, bankService, movementService,
            gatheringService, threadService, battleService, battleSimulatorService,
            monsterService, characterService, mapService, eventMetrics, equipmentService
        )
    }

    @Test
    fun `records a game event tagged by type and code`() {
        val root = jacksonObjectMapper()
            .readTree("""{"type":"event_spawn","data":{"code":"strange_apparition"}}""")

        webSocketService.recordIncomingEvent("event_spawn", root)

        verify(eventMetrics).recordEvent("event_spawn", "strange_apparition")
    }

    @Test
    fun `does not record Grand Exchange sales or purchases`() {
        val root = jacksonObjectMapper()
            .readTree("""{"type":"grandexchange_sell","data":{"code":"copper_ore"}}""")

        webSocketService.recordIncomingEvent("grandexchange_sell", root)

        verifyNoInteractions(eventMetrics)
    }

    @Test
    fun `records a dash placeholder when the event payload has no code`() {
        val root = jacksonObjectMapper().readTree("""{"type":"event_removed","data":{}}""")

        webSocketService.recordIncomingEvent("event_removed", root)

        verify(eventMetrics).recordEvent("event_removed", "-")
    }

    @Test
    fun `fightEventMonster stops after three consecutive failures instead of looping forever`() {
        val character = stubFightRound()
        // Every round ends without a full inventory -> the fight could not be sustained
        `when`(characterService.isInventoryFull(character)).thenReturn(false)

        webSocketService.fightEventMonster("Cloud", 91, "corrupted_ogre")

        verify(battleService, times(3)).battleUntilInvIsFull(character, "corrupted_ogre")
    }

    @Test
    fun `fightEventMonster keeps fighting while it can clear the monster and only stops on a failure streak`() {
        val character = stubFightRound()
        // Two cleared rounds reset the counter, then a streak of three failures stops it
        `when`(characterService.isInventoryFull(character))
            .thenReturn(true, true, false, false, false)

        webSocketService.fightEventMonster("Cloud", 91, "corrupted_ogre")

        verify(battleService, times(5)).battleUntilInvIsFull(character, "corrupted_ogre")
    }

    @Test
    fun `fightEventMonster stops without fighting once the target monster left the cell`() {
        val character = stubFightRound()
        // Event ended: the cell no longer holds our target (gone, or replaced by another mob)
        `when`(mapService.isMonsterPresentAt(91, "corrupted_ogre")).thenReturn(false)

        webSocketService.fightEventMonster("Cloud", 91, "corrupted_ogre")

        verify(battleService, never()).battleUntilInvIsFull(character, "corrupted_ogre")
    }

    // ── apparitionGathererFor ──────────────────────────────────────────────

    private val minerName = getPredefinedCharacters().first { it.job == "miner" }.name
    private val woodworkerName = getPredefinedCharacters().first { it.job == "woodworker" }.name
    private val crafterName = getPredefinedCharacters().first { it.job == "crafter" }.name

    @Test
    fun `strange_apparition always sends the miner when its mining level is high enough`() {
        AppConfig.maxLevel = 40
        stubGatherer(minerName, miningLevel = 35)
        // Même crafter non max : le mineur y va quand même (priorité au-dessus du crafter).
        stubCrafter(weapon = 10, gear = 10, jewelry = 10)

        assertEquals(minerName, webSocketService.apparitionGathererFor("strange_apparition"))
    }

    @Test
    fun `strange_apparition sends nobody when the miner is under the gather level`() {
        AppConfig.maxLevel = 40
        stubGatherer(minerName, miningLevel = 34)

        assertNull(webSocketService.apparitionGathererFor("strange_apparition"))
    }

    @Test
    fun `magic_apparition sends the woodworker only once the crafter is max level`() {
        AppConfig.maxLevel = 40
        stubGatherer(woodworkerName, woodcuttingLevel = 40)
        stubCrafter(weapon = 40, gear = 40, jewelry = 40)

        assertEquals(woodworkerName, webSocketService.apparitionGathererFor("magic_apparition"))
    }

    @Test
    fun `magic_apparition sends nobody while the crafter is not max level`() {
        AppConfig.maxLevel = 40
        stubGatherer(woodworkerName, woodcuttingLevel = 40)
        stubCrafter(weapon = 40, gear = 39, jewelry = 40)

        assertNull(webSocketService.apparitionGathererFor("magic_apparition"))
    }

    @Test
    fun `magic_apparition sends nobody when the woodworker is under the gather level`() {
        AppConfig.maxLevel = 40
        stubGatherer(woodworkerName, woodcuttingLevel = 34)

        assertNull(webSocketService.apparitionGathererFor("magic_apparition"))
    }

    @Test
    fun `an unrelated resource event dispatches nobody`() {
        assertNull(webSocketService.apparitionGathererFor("iron_rocks"))
    }

    // ── reconnection ───────────────────────────────────────────────────────

    @Test
    fun `a failed handshake frees the connecting flag so a reconnection is actually scheduled`() {
        // given : un handshake est en vol, `connect()` a donc laissé isConnecting à true.
        val scheduler = mock(ScheduledExecutorService::class.java)
        webSocketService.reconnectScheduler = scheduler
        webSocketService.isConnecting.set(true)

        // when
        webSocketService.createWebSocketListener()
            .onFailure(mock(WebSocket::class.java), IOException("handshake failed"), null)

        // then : sans libération du flag, le CAS de scheduleReconnect échouait
        // (« Reconnection already in progress ») et le socket restait mort jusqu'au redémarrage.
        verify(scheduler).schedule(any(Runnable::class.java), eq(1000L), eq(TimeUnit.MILLISECONDS))
    }

    @Test
    fun `an abnormal closure frees the connecting flag and schedules a reconnection`() {
        // given
        val scheduler = mock(ScheduledExecutorService::class.java)
        webSocketService.reconnectScheduler = scheduler
        webSocketService.isConnecting.set(true)

        // when
        webSocketService.createWebSocketListener()
            .onClosed(mock(WebSocket::class.java), 1006, "abnormal closure")

        // then
        verify(scheduler).schedule(any(Runnable::class.java), eq(1000L), eq(TimeUnit.MILLISECONDS))
    }

    @Test
    fun `the connecting flag is released once the reconnection attempts are exhausted`() {
        // given
        val scheduler = mock(ScheduledExecutorService::class.java)
        webSocketService.reconnectScheduler = scheduler

        // when : six échecs d'affilée, soit une tentative de plus que le plafond.
        repeat(6) {
            webSocketService.isConnecting.set(true)
            webSocketService.handleConnectionLost()
        }

        // then : cinq tentatives planifiées, la sixième abandonne mais libère le flag pour
        // qu'un `connect()` manuel ne reste pas bloqué sur « already in progress ».
        verify(scheduler, times(5)).schedule(any(Runnable::class.java), anyLong(), eq(TimeUnit.MILLISECONDS))
        assertFalse(webSocketService.isConnecting.get())
    }

    private fun stubGatherer(name: String, miningLevel: Int = 0, woodcuttingLevel: Int = 0) {
        val character = mock(ArtifactsCharacter::class.java)
        `when`(character.miningLevel).thenReturn(miningLevel)
        `when`(character.woodcuttingLevel).thenReturn(woodcuttingLevel)
        `when`(accountClient.getCharacter(name)).thenReturn(ArtifactsResponseBody(character))
    }

    private fun stubCrafter(weapon: Int, gear: Int, jewelry: Int) {
        val crafter = mock(ArtifactsCharacter::class.java)
        `when`(crafter.weaponcraftingLevel).thenReturn(weapon)
        `when`(crafter.gearcraftingLevel).thenReturn(gear)
        `when`(crafter.jewelrycraftingLevel).thenReturn(jewelry)
        `when`(accountClient.getCharacter(crafterName)).thenReturn(ArtifactsResponseBody(crafter))
    }

    private fun stubFightRound(): ArtifactsCharacter {
        val character = mock(ArtifactsCharacter::class.java)
        `when`(accountClient.getCharacter("Cloud")).thenReturn(ArtifactsResponseBody(character))
        `when`(movementService.moveToBank(character)).thenReturn(character)
        `when`(bankService.emptyInventory(character)).thenReturn(character)
        `when`(movementService.moveCharacterToCell(91, character)).thenReturn(character)
        `when`(battleService.battleUntilInvIsFull(character, "corrupted_ogre")).thenReturn(character)
        // By default the target monster is still present; the "event ended" test overrides this.
        `when`(mapService.isMonsterPresentAt(91, "corrupted_ogre")).thenReturn(true)
        return character
    }
}
