package com.tellenn.artifacts.clients

import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.tellenn.artifacts.utils.TimeUtils
import com.tellenn.artifacts.config.CharacterConfig
import com.tellenn.artifacts.exceptions.*
import com.tellenn.artifacts.services.ClientErrorService
import com.tellenn.artifacts.services.ws.MessageService
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.util.concurrent.TimeUnit
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.io.InterruptedIOException
import java.lang.Thread.sleep
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

@Component
abstract class BaseArtifactsClient(deps: BaseClientDependencies) {

    private val log = LoggerFactory.getLogger(BaseArtifactsClient::class.java)
    private val clientErrorService: ClientErrorService = deps.clientErrorService
    private val messageService: MessageService = deps.messageService
    private val timeUtils: TimeUtils = deps.timeUtils
    private val clientMetrics: ClientMetrics = deps.clientMetrics
    val url: String = deps.url
    private val key: String = deps.key

    private val client = buildArtifactsHttpClient()

    val objectMapper = jacksonObjectMapper().apply {
        registerModule(JavaTimeModule())
    }

    companion object {
        private val cooldowns = ConcurrentHashMap<String, Instant>()
    }

    private fun handleCharacter(responseBody: String) {
        try {
            val response = objectMapper.readValue<Map<String, Any>>(responseBody)
            val data = response["data"] as? Map<*, *> ?: return
            val character = data["character"] as? Map<*, *> ?: return
            if (character.isEmpty()) return
            messageService.sendCharacterMessage(character.toString())
        } catch (e: Exception) {
            log.warn("Failed to parse character information: ${e.message}")
        }
    }

    private fun handleCooldown(responseBody: String) {
        try {
            val characterNames = CharacterConfig.getPredefinedCharacters().joinToString("|") { it.name }
            val matchResult = characterNames.toRegex().find(responseBody) ?: return

            val cooldownFromRegex = """\s*"cooldown_expiration"\s*:\s*"([^"]+)"""".toRegex()
                .find(responseBody)?.groupValues?.get(1) ?: return

            matchResult.groupValues.forEach { cooldowns[it] = Instant.parse(cooldownFromRegex) }
        } catch (e: Exception) {
            log.error("Failed to parse cooldown information: ${e.message}")
        }
    }

    private fun handle499Cooldown(responseBody: String) {
        val delayMillis = cooldownDelayMillis(responseBody)
        log.debug("Character in cooldown: $delayMillis ms remaining. Sleeping thread...")
        try {
            sleep(delayMillis)
        } catch (e: InterruptedException) {
            // Ne jamais avaler l'interruption : sans ce drapeau, le job croyait la pause terminée et
            // REJOUAIT l'action alors qu'une mission venait de demander l'arrêt du personnage.
            Thread.currentThread().interrupt()
            throw e
        }
        log.debug("Thread resumed after cooldown.")
    }

    fun waitForCooldown(characterName: String) {
        val expiration = cooldowns[characterName] ?: return
        val now = timeUtils.now()
        if (now.isBefore(expiration)) {
            val sleepMillis = java.time.Duration.between(now, expiration).toMillis()
            if (sleepMillis > 0) {
                log.debug("Pre-emptive cooldown for $characterName: sleeping $sleepMillis ms")
                sleep(sleepMillis)
            }
        }
    }

    private fun checkRateLimit(response: Response, period: String, retryFn: () -> Response): Response? {
        if (response.headers["x-ratelimit-remaining-$period"] != "0") return null
        response.headers["x-ratelimit-reset-$period"]?.toLongOrNull()?.let { resetTimestamp ->
            val sleepSeconds = resetTimestamp - System.currentTimeMillis() / 1000
            if (sleepSeconds > 0) {
                log.error("$period rate limit reached for ${javaClass.simpleName}, sleeping for $sleepSeconds seconds")
                sleep(sleepSeconds * 1000)
            }
        }
        response.close()
        return retryFn()
    }

    internal fun mapResponseCodeToException(code: Int, message: String): ArtifactsApiException {
        return when (code) {
            // General
            ErrorCodes.INVALID_PAYLOAD -> InvalidPayloadException(message)
            ErrorCodes.TOO_MANY_REQUESTS -> TooManyRequestsException(message)
            ErrorCodes.NOT_FOUND -> NotFoundException(message)
            ErrorCodes.FATAL_ERROR -> FatalErrorException(message)

            // Email token error codes
            ErrorCodes.INVALID_EMAIL_RESET_TOKEN -> InvalidEmailResetTokenException(message)
            ErrorCodes.EXPIRED_EMAIL_RESET_TOKEN -> ExpiredEmailResetTokenException(message)
            ErrorCodes.USED_EMAIL_RESET_TOKEN -> UsedEmailResetTokenException(message)

            // Account Error Codes
            ErrorCodes.TOKEN_INVALID -> TokenInvalidException(message)
            ErrorCodes.TOKEN_EXPIRED -> TokenExpiredException(message)
            ErrorCodes.TOKEN_MISSING -> TokenMissingException(message)
            ErrorCodes.TOKEN_GENERATION_FAIL -> TokenGenerationFailException(message)
            ErrorCodes.USERNAME_ALREADY_USED -> UsernameAlreadyUsedException(message)
            ErrorCodes.EMAIL_ALREADY_USED -> EmailAlreadyUsedException(message)
            ErrorCodes.SAME_PASSWORD -> SamePasswordException(message)
            ErrorCodes.CURRENT_PASSWORD_INVALID -> CurrentPasswordInvalidException(message)
            ErrorCodes.ACCOUNT_NOT_MEMBER -> AccountNotMemberException(message)
            ErrorCodes.ACCOUNT_SKIN_NOT_OWNED -> AccountSkinNotOwnedException(message)

            // Character Error Codes
            ErrorCodes.CHARACTER_NOT_ENOUGH_HP -> CharacterNotEnoughHpException(message)
            ErrorCodes.CHARACTER_MAXIMUM_UTILITES_EQUIPED -> CharacterMaximumUtilitiesEquippedException(message)
            ErrorCodes.CHARACTER_ITEM_ALREADY_EQUIPED -> CharacterItemAlreadyEquippedException(message)
            ErrorCodes.CHARACTER_LOCKED -> CharacterLockedException(message)
            ErrorCodes.CHARACTER_NOT_THIS_TASK -> CharacterNotThisTaskException(message)
            ErrorCodes.CHARACTER_TOO_MANY_ITEMS_TASK -> CharacterTooManyItemsTaskException(message)
            ErrorCodes.CHARACTER_NO_TASK -> CharacterNoTaskException(message)
            ErrorCodes.CHARACTER_TASK_NOT_COMPLETED -> CharacterTaskNotCompletedException(message)
            ErrorCodes.CHARACTER_ALREADY_TASK -> CharacterAlreadyTaskException(message)
            ErrorCodes.CHARACTER_ALREADY_MAP -> CharacterAlreadyMapException(message)
            ErrorCodes.CHARACTER_SLOT_EQUIPMENT_ERROR -> CharacterSlotEquipmentErrorException(message)
            ErrorCodes.CHARACTER_GOLD_INSUFFICIENT -> CharacterGoldInsufficientException(message)
            ErrorCodes.CHARACTER_NOT_SKILL_LEVEL_REQUIRED -> CharacterNotSkillLevelRequiredException(message)
            ErrorCodes.CHARACTER_NAME_ALREADY_USED -> CharacterNameAlreadyUsedException(message)
            ErrorCodes.MAX_CHARACTERS_REACHED -> MaxCharactersReachedException(message)
            ErrorCodes.CHARACTER_CONDITION_NOT_MET -> CharacterConditionNotMetException(message)
            ErrorCodes.CHARACTER_INVENTORY_FULL -> CharacterInventoryFullException(message)
            ErrorCodes.CHARACTER_NOT_FOUND -> CharacterNotFoundException(message)
            ErrorCodes.CHARACTER_IN_COOLDOWN -> CharacterInCooldownException(message)
            // Item Error Codes
            ErrorCodes.ITEM_INSUFFICIENT_QUANTITY -> ItemInsufficientQuantityException(message)
            ErrorCodes.ITEM_INVALID_EQUIPMENT -> ItemInvalidEquipmentException(message)
            ErrorCodes.ITEM_RECYCLING_INVALID_ITEM -> ItemRecyclingInvalidItemException(message)
            ErrorCodes.ITEM_INVALID_CONSUMABLE -> ItemInvalidConsumableException(message)
            ErrorCodes.MISSING_ITEM -> MissingItemException(message)

            // Grand Exchange Error Codes
            ErrorCodes.GE_MAX_QUANTITY -> GEMaxQuantityException(message)
            ErrorCodes.GE_NOT_IN_STOCK -> GENotInStockException(message)
            ErrorCodes.GE_NOT_THE_PRICE -> GENotThePriceException(message)
            ErrorCodes.GE_TRANSACTION_IN_PROGRESS -> GETransactionInProgressException(message)
            ErrorCodes.GE_NO_ORDERS -> GENoOrdersException(message)
            ErrorCodes.GE_MAX_ORDERS -> GEMaxOrdersException(message)
            ErrorCodes.GE_TOO_MANY_ITEMS -> GETooManyItemsException(message)
            ErrorCodes.GE_SAME_ACCOUNT -> GESameAccountException(message)
            ErrorCodes.GE_INVALID_ITEM -> GEInvalidItemException(message)
            ErrorCodes.GE_NOT_YOUR_ORDER -> GENotYourOrderException(message)

            // Bank Error Codes
            ErrorCodes.BANK_INSUFFICIENT_GOLD -> BankInsufficientGoldException(message)
            ErrorCodes.BANK_TRANSACTION_IN_PROGRESS -> BankTransactionInProgressException(message)
            ErrorCodes.BANK_FULL -> BankFullException(message)

            // Maps Error Codes
            ErrorCodes.MAP_NOT_FOUND -> MapNotFoundException(message)
            ErrorCodes.MAP_CONTENT_NOT_FOUND -> MapContentNotFoundException(message)

            // NPC Error Codes
            ErrorCodes.NPC_NOT_FOR_SALE -> NPCNotForSaleException(message)
            ErrorCodes.NPC_NOT_FOR_BUY -> NPCNotForBuyException(message)

            else -> ArtifactsApiException(code, message)
        }
    }

    fun sendGetRequest(
        path: String,
        retried: Boolean = false,
        rateLimitAttempt: Int = 0,
        cooldownAttempt: Int = 0
    ): Response {
        val request = Request.Builder()
            .url(url + path)
            .header("Authorization", "Bearer $key")
            .build()
        val clientType = javaClass.simpleName

        try {
            val response = clientMetrics.executeTimed(clientType, "GET", path) {
                client.newCall(request).execute()
            }
            // On propage l'état des re-tentatives : sinon chaque reprise après attente d'un quota
            // repartait avec un budget 429 et un état 502 neufs (boucle potentiellement infinie).
            checkRateLimit(response, "hour") { sendGetRequest(path, retried, rateLimitAttempt, cooldownAttempt) }?.let { return it }
            checkRateLimit(response, "minute") { sendGetRequest(path, retried, rateLimitAttempt, cooldownAttempt) }?.let { return it }
            checkRateLimit(response, "second") { sendGetRequest(path, retried, rateLimitAttempt, cooldownAttempt) }?.let { return it }

            if (!response.isSuccessful) {
                val responseBodyString = response.body?.string() ?: ""
                if (response.code == ErrorCodes.CHARACTER_IN_COOLDOWN) {
                    val nextAttempt = nextCooldownAttempt(cooldownAttempt) ?: logAndThrowError(
                        response, clientType, path, "GET", path, null, responseBodyString
                    )
                    handle499Cooldown(responseBodyString)
                    log.debug("Thread resumed after cooldown. Retrying request...")
                    return sendGetRequest(path, retried, rateLimitAttempt, nextAttempt)
                }
                if (response.code == 502 && !retried) {
                    response.close()
                    log.warn("502 Bad Gateway on GET $path, retrying once...")
                    return sendGetRequest(path, retried = true, rateLimitAttempt = rateLimitAttempt, cooldownAttempt = cooldownAttempt)
                }
                if (response.code == ErrorCodes.TOO_MANY_REQUESTS && rateLimitAttempt < RATE_LIMIT_MAX_RETRIES) {
                    response.close()
                    val backoff = rateLimitRetryDelayMillis(rateLimitAttempt)
                    log.warn("429 rate limit on GET {}, backing off {} ms (retry {}/{})",
                        path, backoff, rateLimitAttempt + 1, RATE_LIMIT_MAX_RETRIES)
                    sleep(backoff)
                    return sendGetRequest(path, retried, rateLimitAttempt + 1, cooldownAttempt)
                }
                logAndThrowError(response, clientType, path, "GET", path, null, responseBodyString)
            }

            val responseBodyString = response.body?.string() ?: ""
            handleCooldown(responseBodyString)
            handleCharacter(responseBodyString)

            val mediaType = "application/json; charset=utf-8".toMediaType()
            val responseBody = responseBodyString.toByteArray().toResponseBody(mediaType)
            return response.newBuilder().body(responseBody).build()
        } catch (e: Exception) {
            // Une exception qui n'est pas une réponse HTTP (I/O, timeout, parsing) est relancée TELLE
            // QUELLE : la mapper en 999 perdait son type et sa stacktrace, et le `throw e` du dessous
            // était de toute façon inatteignable puisque logAndThrowError lève.
            if (e is ArtifactsApiException || e is InterruptedIOException) throw e
            if (e is InterruptedException) {
                Thread.currentThread().interrupt()
                throw e
            }
            logRequestFailure(e, clientType, path, "GET")
            throw e
        }
    }

    fun sendPostRequest(
        path: String,
        body: String,
        retried: Boolean = false,
        rateLimitAttempt: Int = 0,
        cooldownAttempt: Int = 0
    ): Response {
        val mediaType = "application/json; charset=utf-8".toMediaType()
        val requestBody = body.trimIndent().toRequestBody(mediaType)
        val request = Request.Builder()
            .url(url + path)
            .post(requestBody)
            .header("Authorization", "Bearer $key")
            .build()
        val clientType = javaClass.simpleName

        try {
            val response = clientMetrics.executeTimed(clientType, "POST", path) {
                client.newCall(request).execute()
            }
            checkRateLimit(response, "hour") { sendPostRequest(path, body, retried, rateLimitAttempt, cooldownAttempt) }?.let { return it }
            checkRateLimit(response, "minute") { sendPostRequest(path, body, retried, rateLimitAttempt, cooldownAttempt) }?.let { return it }
            checkRateLimit(response, "second") { sendPostRequest(path, body, retried, rateLimitAttempt, cooldownAttempt) }?.let { return it }

            if (!response.isSuccessful) {
                val responseBodyString = response.body?.string() ?: ""
                if (response.code == ErrorCodes.CHARACTER_IN_COOLDOWN) {
                    val nextAttempt = nextCooldownAttempt(cooldownAttempt) ?: logAndThrowError(
                        response, clientType, path, "POST", body, null, responseBodyString
                    )
                    handle499Cooldown(responseBodyString)
                    log.debug("Thread resumed after cooldown. Retrying request...")
                    return sendPostRequest(path, body, retried, rateLimitAttempt, nextAttempt)
                }
                if (response.code == 502 && !retried) {
                    response.close()
                    log.warn("502 Bad Gateway on POST $path, retrying once...")
                    return sendPostRequest(path, body, retried = true, rateLimitAttempt = rateLimitAttempt, cooldownAttempt = cooldownAttempt)
                }
                if (response.code == ErrorCodes.TOO_MANY_REQUESTS && rateLimitAttempt < RATE_LIMIT_MAX_RETRIES) {
                    response.close()
                    val backoff = rateLimitRetryDelayMillis(rateLimitAttempt)
                    log.warn("429 rate limit on POST {}, backing off {} ms (retry {}/{})",
                        path, backoff, rateLimitAttempt + 1, RATE_LIMIT_MAX_RETRIES)
                    sleep(backoff)
                    return sendPostRequest(path, body, retried, rateLimitAttempt + 1, cooldownAttempt)
                }
                logAndThrowError(response, clientType, path, "POST", body, null, responseBodyString)
            }

            val responseBodyString = response.body?.string() ?: ""
            handleCooldown(responseBodyString)
            handleCharacter(responseBodyString)
            log.debug("Réponse POST: $responseBodyString")

            val responseBody = responseBodyString.toByteArray().toResponseBody(mediaType)
            return response.newBuilder().body(responseBody).build()
        } catch (e: Exception) {
            if (e is ArtifactsApiException || e is InterruptedIOException) throw e
            if (e is InterruptedException) {
                Thread.currentThread().interrupt()
                throw e
            }
            logRequestFailure(e, clientType, path, "POST")
            throw e
        }
    }

    /**
     * Journalise un échec survenu hors réponse HTTP. Aucun appel réseau ici : l'ancien chemin
     * d'erreur re-demandait `GET /characters/{name}` pour enrichir le contexte, ce qui récursait
     * jusqu'au StackOverflowError quand l'API était justement injoignable. Le contexte personnage
     * est donc omis (le nom reste présent dans le endpoint loggé).
     */
    private fun logRequestFailure(e: Exception, clientType: String, path: String, requestMethod: String) {
        log.error("$clientType $requestMethod $path failed: ${e::class.simpleName}: ${e.message}", e)
    }

    private fun logAndThrowError(
        response: Response,
        clientType: String,
        path: String,
        requestMethod: String,
        requestParams: String,
        requestBody: Nothing?,
        responseBodyString: String
    ): Nothing {
        val error = mapResponseCodeToException(
            response.code,
            "Request failed with status code ${response.code}"
        )
        log.error("We have an issue with the request at $path", error)
        clientErrorService.logError(
            clientType = clientType,
            endpoint = path,
            requestMethod = requestMethod,
            requestParams = requestParams,
            requestBody = requestBody,
            responseBody = responseBodyString,
            errorCode = response.code,
            errorMessage = "Request failed with status code ${response.code}",
            character = null,
            stackTrace = error.stackTraceToString()
        )
        throw error
    }
}

/**
 * Le retry silencieux d'OkHttp est désactivé : sur une connexion poolée cassée (reset quotidien de
 * l'API à minuit UTC), il rejouait des POST non idempotents déjà traités côté serveur, d'où des
 * cascades 492/490/478 « action déjà effectuée ». Mieux vaut laisser l'échec réseau remonter :
 * le thread du personnage redémarre et repart d'un état serveur frais.
 */
internal fun buildArtifactsHttpClient(): OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(30, TimeUnit.SECONDS)
    .readTimeout(30, TimeUnit.SECONDS)
    .writeTimeout(30, TimeUnit.SECONDS)
    .retryOnConnectionFailure(false)
    .build()

/** Nombre de re-tentatives sur un 429 avant de renoncer et de laisser remonter l'exception. */
internal const val RATE_LIMIT_MAX_RETRIES = 5
private const val RATE_LIMIT_BACKOFF_BASE_MS = 1_000L
private const val RATE_LIMIT_BACKOFF_MAX_MS = 5_000L

/**
 * Nombre de re-tentatives sur un 499 (`CHARACTER_IN_COOLDOWN`). Sans borne, un personnage bloqué
 * côté serveur (ou un corps d'erreur sans délai exploitable) faisait rejouer la requête en boucle
 * serrée jusqu'au StackOverflowError.
 */
internal const val COOLDOWN_MAX_RETRIES = 3

/** Plancher de l'attente sur un 499 : jamais de re-tentative immédiate, même sans délai parsable. */
internal const val COOLDOWN_MIN_DELAY_MS = 1_000L

/**
 * Attente (ms) avant de re-tenter une requête rejetée en 499. L'API répond par exemple
 * « 12.5 seconds remaining » ; un corps illisible (ou un délai nul) retombe sur
 * [COOLDOWN_MIN_DELAY_MS] plutôt que de ne rien attendre.
 */
internal fun cooldownDelayMillis(responseBody: String): Long {
    val seconds = """(\d+\.\d+|\d+) seconds remaining""".toRegex()
        .find(responseBody)?.groupValues?.get(1)?.toDoubleOrNull()
    val parsedMillis = seconds?.let { (it * 1000).toLong() }
    return parsedMillis?.coerceAtLeast(COOLDOWN_MIN_DELAY_MS) ?: COOLDOWN_MIN_DELAY_MS
}

/**
 * Numéro de la prochaine re-tentative 499, ou `null` quand le budget est épuisé (l'appelant doit
 * alors abandonner en levant l'exception typée). Même modèle que [RATE_LIMIT_MAX_RETRIES].
 */
internal fun nextCooldownAttempt(currentAttempt: Int): Int? =
    (currentAttempt + 1).takeIf { currentAttempt < COOLDOWN_MAX_RETRIES }

/**
 * Attente (ms) avant de re-tenter une requête rejetée en 429. Certains endpoints (dont
 * /simulation/fight) imposent « 1 req / s » et renvoient un 429 dur sans pré-avertir via l'en-tête
 * `x-ratelimit-remaining-second` : le back-off proactif ne les couvre pas. On attend donc au moins une
 * fenêtre pleine d'une seconde, avec une croissance linéaire pour absorber la contention entre les
 * threads de personnages, plafonnée pour ne jamais figer le thread. Un [attempt] négatif = premier essai.
 */
internal fun rateLimitRetryDelayMillis(attempt: Int): Long {
    val bounded = attempt.coerceAtLeast(0)
    return (RATE_LIMIT_BACKOFF_BASE_MS * (bounded + 1)).coerceAtMost(RATE_LIMIT_BACKOFF_MAX_MS)
}