package com.tellenn.artifacts.report

import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Configuration

/** Wires the report layer's configuration properties. */
@Configuration
@EnableConfigurationProperties(RateLimitConfig::class)
class ReportConfiguration
