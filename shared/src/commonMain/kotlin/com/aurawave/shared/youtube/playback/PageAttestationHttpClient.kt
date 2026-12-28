package com.aurawave.shared.youtube.playback

import com.aurawave.shared.network.HttpFailureLog
import com.aurawave.shared.network.OfflineModeGuard
import com.aurawave.shared.network.sharedHttpTransportHandlesFailures
import io.ktor.client.HttpClient

/** Shares the engine of [client] without its cookies, and pauses with the rest of the extraction after a rate limit. */
internal fun pageAttestationHttpClient(client: HttpClient): HttpClient =
    HttpClient(client.engine) {
        install(OfflineModeGuard)
        install(HttpFailureLog) { transportHandledByEngine = sharedHttpTransportHandlesFailures }
        expectSuccess = false
        followRedirects = false
    }
