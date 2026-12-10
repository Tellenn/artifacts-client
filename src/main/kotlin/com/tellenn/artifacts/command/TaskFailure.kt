package com.tellenn.artifacts.command

import com.tellenn.artifacts.api.GameApiException

/** The API's cause when a manual task failed with one, the exception's otherwise. */
fun causeOf(failure: Throwable): String = when (failure) {
	is GameApiException -> buildString {
		append("HTTP ").append(failure.statusCode)
		failure.error?.let { append(" (").append(it.code).append("): ").append(it.message) }
	}
	else -> failure.message ?: failure.javaClass.simpleName
}
