package com.tellenn.artifacts.config

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * Politique d'exposition HTTP/WebSocket de l'API locale.
 *
 * [token] vide (défaut) conserve le comportement historique : toutes les routes restent ouvertes,
 * mais un `WARN` au démarrage liste les endpoints mutants exposés. Non vide : les routes mutantes
 * et `/actuator` exigent l'en-tête [TOKEN_HEADER], comparé en temps constant.
 *
 * [allowedOrigins] est l'unique liste d'origines autorisées, partagée par CORS et par le handshake
 * STOMP (`/ws`). Ne jamais réintroduire un `*` : le front de production doit y figurer.
 */
@ConfigurationProperties(prefix = "artifacts.api.security")
data class ApiSecurityProperties(
    /** Token attendu dans l'en-tête [TOKEN_HEADER]. Vide = pas d'authentification. */
    val token: String = "",
    /** Origines autorisées pour CORS et pour le endpoint STOMP `/ws`. */
    val allowedOrigins: List<String> = DEFAULT_ALLOWED_ORIGINS,
) {
    /** `true` dès qu'un token non blanc est configuré. */
    fun requiresToken(): Boolean = token.isNotBlank()

    companion object {
        const val TOKEN_HEADER: String = "X-Api-Token"

        val DEFAULT_ALLOWED_ORIGINS: List<String> = listOf(
            "http://localhost:4200",
            "http://localhost:8080",
            "http://localhost:8081",
            "https://ui-artifacts.tellenn.com",
        )
    }
}
