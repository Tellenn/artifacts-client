package com.tellenn.artifacts.clients

import com.tellenn.artifacts.exceptions.ArtifactsApiException
import com.tellenn.artifacts.exceptions.CharacterInCooldownException
import com.tellenn.artifacts.exceptions.CharacterInventoryFullException
import com.tellenn.artifacts.exceptions.ErrorCodes
import com.tellenn.artifacts.exceptions.TooManyRequestsException
import com.tellenn.artifacts.services.ClientErrorService
import com.tellenn.artifacts.services.ws.MessageService
import com.tellenn.artifacts.utils.TimeUtils
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock

/**
 * Couvre le chemin d'erreur de [BaseArtifactsClient] sans réseau : parsing du délai d'un 499,
 * plancher anti-boucle serrée, budget borné des re-tentatives, et non-régression du mapping
 * code HTTP → exception typée (le mapping doit rester intact malgré la suppression du contexte
 * personnage dans le log d'erreur).
 */
class BaseArtifactsClientErrorPathTest {

    private fun client(): BaseArtifactsClient {
        val deps = BaseClientDependencies(
            clientErrorService = mock(ClientErrorService::class.java),
            messageService = mock(MessageService::class.java),
            timeUtils = TimeUtils(),
            clientMetrics = ClientMetrics(SimpleMeterRegistry()),
            url = "https://api.test",
            key = "test-key",
        )
        return object : BaseArtifactsClient(deps) {}
    }

    @Test
    fun `le 499 parse le delai en millisecondes depuis le corps d'erreur`() {
        // L'API répond « 12.5 seconds remaining » : on doit attendre 12,5 s avant de rejouer.
        assertEquals(12_500L, cooldownDelayMillis("""{"error": "12.5 seconds remaining"}"""))
        assertEquals(3_000L, cooldownDelayMillis("""{"error": "3 seconds remaining"}"""))
    }

    @Test
    fun `un corps 499 illisible retombe sur le plancher au lieu de rejouer immediatement`() {
        // Avant, un corps non parsable ne dormait pas du tout : la requête repartait en boucle serrée.
        assertEquals(COOLDOWN_MIN_DELAY_MS, cooldownDelayMillis("An action is already in progress"))
        assertEquals(COOLDOWN_MIN_DELAY_MS, cooldownDelayMillis(""))
    }

    @Test
    fun `un delai 499 inferieur au plancher est remonte au plancher`() {
        // Un délai sub-seconde équivaut à une boucle serrée sur un endpoint déjà bloqué.
        assertEquals(COOLDOWN_MIN_DELAY_MS, cooldownDelayMillis("0.2 seconds remaining"))
        assertEquals(COOLDOWN_MIN_DELAY_MS, cooldownDelayMillis("0 seconds remaining"))
    }

    @Test
    fun `les re-tentatives 499 sont bornees puis abandonnees`() {
        // 3 re-tentatives maximum : au-delà, nextCooldownAttempt rend null et l'appelant lève
        // l'exception typée au lieu de récurser jusqu'au StackOverflowError.
        val attendus = (1..COOLDOWN_MAX_RETRIES).toList() + listOf<Int?>(null)
        assertEquals(attendus, (0..COOLDOWN_MAX_RETRIES).map { nextCooldownAttempt(it) })
        assertNull(nextCooldownAttempt(COOLDOWN_MAX_RETRIES))
        assertNull(nextCooldownAttempt(COOLDOWN_MAX_RETRIES + 1))
    }

    @Test
    fun `le mapping des codes HTTP vers les exceptions typees est inchange`() {
        // Non-régression : le chemin d'erreur ne doit plus fabriquer de faux code 999.
        val baseClient = client()
        assertInstanceOf(
            CharacterInCooldownException::class.java,
            baseClient.mapResponseCodeToException(ErrorCodes.CHARACTER_IN_COOLDOWN, "cooldown")
        )
        assertInstanceOf(
            CharacterInventoryFullException::class.java,
            baseClient.mapResponseCodeToException(ErrorCodes.CHARACTER_INVENTORY_FULL, "inventory full")
        )
        assertInstanceOf(
            TooManyRequestsException::class.java,
            baseClient.mapResponseCodeToException(ErrorCodes.TOO_MANY_REQUESTS, "rate limited")
        )
        val inconnu = baseClient.mapResponseCodeToException(418, "teapot")
        assertInstanceOf(ArtifactsApiException::class.java, inconnu)
        assertEquals(418, inconnu.code)
    }
}
