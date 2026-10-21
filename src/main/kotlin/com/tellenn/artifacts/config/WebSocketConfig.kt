package com.tellenn.artifacts.config

import org.springframework.context.annotation.Configuration
import org.springframework.messaging.simp.config.MessageBrokerRegistry
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker
import org.springframework.web.socket.config.annotation.StompEndpointRegistry
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer

/**
 * STOMP sur `/ws` (SockJS), broker simple sur `/topic`.
 *
 * Le handshake n'accepte que les origines de [ApiSecurityProperties.allowedOrigins] : le flux
 * `/topic/characters` n'est plus diffusé à n'importe quelle origine.
 */
@Configuration
@EnableWebSocketMessageBroker
class WebSocketConfig(private val properties: ApiSecurityProperties) : WebSocketMessageBrokerConfigurer {

    override fun configureMessageBroker(config: MessageBrokerRegistry) {
        config.enableSimpleBroker("/topic")
        config.setApplicationDestinationPrefixes("/app")
    }

    override fun registerStompEndpoints(registry: StompEndpointRegistry) {
        registry.addEndpoint("/ws")
            .setAllowedOriginPatterns(*properties.allowedOrigins.toTypedArray())
            .withSockJS()
    }
}
