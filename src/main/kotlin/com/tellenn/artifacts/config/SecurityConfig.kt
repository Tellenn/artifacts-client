package com.tellenn.artifacts.config

import jakarta.servlet.DispatcherType
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.authorization.AuthorizationDecision
import org.springframework.security.authorization.AuthorizationManager
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.core.Authentication
import org.springframework.security.core.AuthenticationException
import org.springframework.security.web.AuthenticationEntryPoint
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.access.AccessDeniedHandler
import org.springframework.security.web.access.intercept.RequestAuthorizationContext
import org.springframework.web.cors.CorsConfiguration
import org.springframework.web.cors.CorsConfigurationSource
import org.springframework.web.cors.UrlBasedCorsConfigurationSource
import java.security.MessageDigest
import java.util.function.Supplier

/**
 * Exposition HTTP de l'API locale.
 *
 * Deux modes, pilotés par `artifacts.api.security.token` :
 * - token vide → toutes les routes historiques restent ouvertes (le front existant n'est pas cassé),
 *   un `WARN` au démarrage rappelle les endpoints mutants exposés ;
 * - token non vide → les routes **mutantes** ([MUTATING_ROUTES] en POST/PUT/PATCH/DELETE) et
 *   `/actuator` exigent l'en-tête `X-Api-Token`, comparé en temps constant. Les lectures GET
 *   restent ouvertes pour ne pas casser le front.
 *
 * Choix d'exposition :
 * - `GET /actuator/health` reste public (sonde de liveness, détails masqués par
 *   `management.endpoint.health.show-details=never`) ;
 * - `/actuator/prometheus` est protégé par le token quand il est configuré, et libre sinon
 *   (Grafana en dépend) ;
 * - `/ws` et les routes sous `/ws` sont libres ici : l'accès est restreint par la liste d'origines de
 *   [WebSocketConfig] ;
 * - toute route non listée est refusée (`denyAll`), donc l'ajout d'un controller doit venir avec
 *   une mise à jour de [READ_ROUTES] ou [MUTATING_ROUTES].
 */
@Configuration
@EnableWebSecurity
class SecurityConfig(private val properties: ApiSecurityProperties) {

    @Bean
    fun securityFilterChain(http: HttpSecurity): SecurityFilterChain {
        if (!properties.requiresToken()) {
            log.warn(
                "artifacts.api.security.token is empty: {} on {} remain OPEN to anyone reaching this port, " +
                    "and /actuator/** is public. Set artifacts.api.security.token " +
                    "(env ARTIFACTS_API_SECURITY_TOKEN) to require the {} header.",
                MUTATING_METHODS.joinToString("/") { it.toString() },
                MUTATING_ROUTES.joinToString(", "),
                ApiSecurityProperties.TOKEN_HEADER,
            )
        }

        val tokenGuard = tokenAuthorizationManager(properties.token)
        http
            .csrf { it.disable() }
            .cors { cors -> cors.configurationSource(corsConfigurationSource()) }
            .httpBasic { it.disable() }
            .formLogin { it.disable() }
            .logout { it.disable() }
            .requestCache { it.disable() }
            .sessionManagement { session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS) }
            .exceptionHandling { handling ->
                handling.authenticationEntryPoint(unauthorizedEntryPoint)
                handling.accessDeniedHandler(unauthorizedAccessDeniedHandler)
            }
            .authorizeHttpRequests { requests ->
                requests.dispatcherTypeMatchers(DispatcherType.ERROR, DispatcherType.ASYNC).permitAll()
                requests.requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                // Handshake STOMP : restreint par origine dans WebSocketConfig.
                requests.requestMatchers("/ws", "/ws/**").permitAll()
                // Sonde de liveness : statut seulement (show-details=never).
                requests.requestMatchers(HttpMethod.GET, "/actuator/health").permitAll()
                requests.requestMatchers("/actuator/**").access(tokenGuard)

                MUTATING_ROUTES.forEach { route ->
                    MUTATING_METHODS.forEach { method ->
                        requests.requestMatchers(method, route).access(tokenGuard)
                    }
                }

                READ_ROUTES.forEach { route ->
                    requests.requestMatchers(HttpMethod.GET, route).permitAll()
                    requests.requestMatchers(HttpMethod.HEAD, route).permitAll()
                }

                requests.anyRequest().denyAll()
            }
        return http.build()
    }

    @Bean
    fun corsConfigurationSource(): CorsConfigurationSource {
        val configuration = CorsConfiguration()
        configuration.allowedOrigins = properties.allowedOrigins
        configuration.allowedMethods = listOf("GET", "POST", "PUT", "DELETE", "OPTIONS", "PATCH", "CONNECT")
        configuration.allowedHeaders = listOf("*")
        configuration.allowCredentials = true
        configuration.maxAge = 3600L // 1 hour

        val source = UrlBasedCorsConfigurationSource()
        source.registerCorsConfiguration("/**", configuration)
        return source
    }

    /**
     * Autorise la requête quand le token configuré est vide, sinon exige l'en-tête
     * [ApiSecurityProperties.TOKEN_HEADER] et le compare en temps constant (`MessageDigest.isEqual`).
     */
    private fun tokenAuthorizationManager(configuredToken: String): AuthorizationManager<RequestAuthorizationContext> {
        val expectedToken = configuredToken.trim()
        if (expectedToken.isEmpty()) {
            return object : AuthorizationManager<RequestAuthorizationContext> {
                override fun check(
                    authentication: Supplier<Authentication>,
                    context: RequestAuthorizationContext,
                ): AuthorizationDecision = AuthorizationDecision(true)
            }
        }

        val expectedBytes = expectedToken.toByteArray(Charsets.UTF_8)
        return object : AuthorizationManager<RequestAuthorizationContext> {
            override fun check(
                authentication: Supplier<Authentication>,
                context: RequestAuthorizationContext,
            ): AuthorizationDecision {
                val provided = context.request.getHeader(ApiSecurityProperties.TOKEN_HEADER)
                    ?.trim()
                    ?.toByteArray(Charsets.UTF_8)
                    ?: return AuthorizationDecision(false)
                return AuthorizationDecision(
                    provided.isNotEmpty() && MessageDigest.isEqual(expectedBytes, provided),
                )
            }
        }
    }

    /** 401 sans corps ni détail (pas de `WWW-Authenticate` : aucune authentification interactive). */
    private val unauthorizedEntryPoint: AuthenticationEntryPoint = object : AuthenticationEntryPoint {
        override fun commence(
            request: HttpServletRequest,
            response: HttpServletResponse,
            authException: AuthenticationException,
        ) {
            response.status = HttpStatus.UNAUTHORIZED.value()
            response.flushBuffer()
        }
    }

    private val unauthorizedAccessDeniedHandler: AccessDeniedHandler = object : AccessDeniedHandler {
        override fun handle(
            request: HttpServletRequest,
            response: HttpServletResponse,
            accessDeniedException: AccessDeniedException,
        ) {
            response.status = HttpStatus.UNAUTHORIZED.value()
            response.flushBuffer()
        }
    }

    private companion object {
        val log = LoggerFactory.getLogger(SecurityConfig::class.java)

        /** Méthodes considérées comme mutantes (elles dépensent de l'or ou du CPU). */
        val MUTATING_METHODS: List<HttpMethod> = listOf(
            HttpMethod.POST,
            HttpMethod.PUT,
            HttpMethod.PATCH,
            HttpMethod.DELETE,
        )

        /**
         * Routes qui exposent des actions : protégées par le token (quand il est configuré).
         * `/characters` et `/bank` sont en lecture seule aujourd'hui (GET uniquement) mais
         * figurent ici pour qu'une future action y soit protégée par défaut.
         */
        val MUTATING_ROUTES: List<String> = listOf(
            "/grand-exchange/**",
            "/merchant/**",
            "/simulate/**",
            "/characters/**",
            "/bank/**",
        )

        /**
         * Routes de lecture, ouvertes en GET (surface publique du front). Liste explicite : un
         * nouveau endpoint de lecture doit y être ajouté, sinon il tombe sur `denyAll`.
         */
        val READ_ROUTES: List<String> = listOf(
            "/characters",
            "/characters/objectives",
            "/items",
            "/bank/items",
            "/bank/details",
            "/gathering-tasks",
            "/merchant/offers",
        )
    }
}
