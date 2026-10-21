package com.tellenn.artifacts.utils

import com.tellenn.artifacts.clients.responses.ArtifactsArrayResponseBody
import org.slf4j.Logger
import java.lang.Thread.sleep

object PaginatedSyncUtils {

    private const val SYNC_PAGE_DELAY_MS = 500L
    const val DEFAULT_PAGE_SIZE = 50

    /**
     * Fetches every page of a resource, then replaces the collection in one shot.
     *
     * Nothing is cleared while pages are still being fetched: an interruption or an API
     * failure must never leave a truncated collection that looks synchronized (the server
     * version is only bumped after the call returns normally, cf. MainRuntime).
     */
    fun <T> syncAll(
        logger: Logger,
        label: String,
        pageSize: Int = DEFAULT_PAGE_SIZE,
        clearFn: () -> Unit,
        fetchPage: (page: Int, size: Int) -> ArtifactsArrayResponseBody<T>,
        persistFn: (List<T>) -> Unit,
    ): Int {
        logger.info("Starting $label sync")
        val all = collectAll(logger, label, pageSize, fetchPage)
        clearFn()
        persistFn(all)
        logger.info("$label sync completed. Total: ${all.size}")
        return all.size
    }

    fun <T> collectAll(
        logger: Logger,
        label: String,
        pageSize: Int = DEFAULT_PAGE_SIZE,
        fetchPage: (page: Int, size: Int) -> ArtifactsArrayResponseBody<T>,
    ): List<T> {
        val result = mutableListOf<T>()
        var currentPage = 1
        var totalPages = 1
        do {
            val response = try {
                fetchPage(currentPage, pageSize)
            } catch (e: InterruptedException) {
                // Interruption is not a sync result: restore the flag and abort.
                Thread.currentThread().interrupt()
                logger.error("$label sync interrupted on page $currentPage", e)
                throw e
            } catch (e: Exception) {
                // Rethrow instead of returning a partial list: callers would otherwise
                // persist an incomplete collection and bump the server version.
                logger.error("Failed to fetch $label page $currentPage", e)
                throw e
            }
            totalPages = response.pages
            result.addAll(response.data)
            logger.debug("Fetched ${response.data.size} $label (page $currentPage/$totalPages)")
            try {
                sleep(SYNC_PAGE_DELAY_MS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                logger.error("$label sync interrupted while waiting before page ${currentPage + 1}", e)
                throw e
            }
            currentPage++
        } while (currentPage <= totalPages)
        return result
    }
}
