package com.tellenn.artifacts.config

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.springframework.boot.test.context.TestComponent
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.mock.web.MockServletContext
import org.springframework.security.web.FilterChainProxy
import org.springframework.security.web.SecurityFilterChain
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.content
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.DefaultMockMvcBuilder
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext
import org.springframework.web.servlet.config.annotation.EnableWebMvc

private const val TEST_TOKEN = "s3cr3t-test-token"
private const val API_TOKEN_HEADER = "X-Api-Token"

/**
 * Teste la chaîne de filtres de [SecurityConfig] en isolation : un contexte web minimal
 * (`@EnableWebMvc` + un controller sonde) au lieu d'un `@SpringBootTest` complet, qui démarrerait
 * les threads de personnages, MongoDB et les appels réseau (cf. `MainRuntime`).
 *
 * Couvre : token vide → mutants ouverts ; token configuré → en-tête requis, lectures GET ouvertes.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SecurityConfigTest {

    private val openMvc: MockMvc by lazy { mockMvc(OpenSecurityConfig::class.java) }

    private val tokenMvc: MockMvc by lazy { mockMvc(TokenSecurityConfig::class.java) }

    @Test
    fun `token vide - un POST mutant reste autorise`() {
        // when / then
        openMvc.perform(post("/grand-exchange/buy"))
            .andExpect(status().isOk)
    }

    @Test
    fun `token vide - un POST de simulation reste autorise`() {
        // when / then
        openMvc.perform(post("/simulate/local/Cloud"))
            .andExpect(status().isOk)
    }

    @Test
    fun `token configure - en-tete correct autorise un POST mutant`() {
        // when / then
        tokenMvc.perform(post("/grand-exchange/buy").header(API_TOKEN_HEADER, TEST_TOKEN))
            .andExpect(status().isOk)
    }

    @Test
    fun `token configure - en-tete absent repond 401 sans corps`() {
        // when / then
        tokenMvc.perform(post("/merchant/buy"))
            .andExpect(status().isUnauthorized)
            .andExpect(content().string(""))
    }

    @Test
    fun `token configure - en-tete faux repond 401`() {
        // when / then
        tokenMvc.perform(post("/merchant/buy").header(API_TOKEN_HEADER, "wrong-token"))
            .andExpect(status().isUnauthorized)
    }

    @Test
    fun `token configure - un GET de lecture reste ouvert`() {
        // when / then
        tokenMvc.perform(get("/items"))
            .andExpect(status().isOk)
    }

    @Test
    fun `token configure - les lectures existantes du front restent ouvertes`() {
        // when / then
        tokenMvc.perform(get("/characters")).andExpect(status().isOk)
        tokenMvc.perform(get("/bank/items")).andExpect(status().isOk)
    }

    private fun mockMvc(configuration: Class<*>): MockMvc {
        val context = AnnotationConfigWebApplicationContext()
        context.setServletContext(MockServletContext())
        context.register(configuration)
        context.refresh()
        val filterChain = FilterChainProxy(context.getBean(SecurityFilterChain::class.java))
        return MockMvcBuilders.webAppContextSetup(context)
            .addFilter<DefaultMockMvcBuilder>(filterChain)
            .build()
    }
}

/** Sondes des routes réellement exposées par `controller/` (pas de logique métier). */
@RestController
@TestComponent // exclu du component-scan : MongoTestBase (@SpringBootTest) partage ce package
class SecurityProbeController {

    @GetMapping("/items")
    fun items(): String = "iron_ore"

    @GetMapping("/characters")
    fun characters(): String = "Cloud"

    @GetMapping("/bank/items")
    fun bankItems(): String = "[]"

    @PostMapping("/grand-exchange/buy")
    fun grandExchangeBuy(): String = "accepted"

    @PostMapping("/merchant/buy")
    fun merchantBuy(): String = "accepted"

    @PostMapping("/simulate/local/Cloud")
    fun simulateLocally(): String = "ok"
}

@EnableWebMvc
@TestConfiguration
@Import(SecurityConfig::class)
class OpenSecurityConfig {

    @Bean
    fun apiSecurityProperties(): ApiSecurityProperties = ApiSecurityProperties(token = "")

    @Bean
    fun securityProbeController(): SecurityProbeController = SecurityProbeController()
}

@EnableWebMvc
@TestConfiguration
@Import(SecurityConfig::class)
class TokenSecurityConfig {

    @Bean
    fun apiSecurityProperties(): ApiSecurityProperties = ApiSecurityProperties(token = TEST_TOKEN)

    @Bean
    fun securityProbeController(): SecurityProbeController = SecurityProbeController()
}
