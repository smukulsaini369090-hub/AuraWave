package com.aurawave.shared.youtube.playback

import com.metrolist.innertubex.InnerTubeLogger
import com.metrolist.innertubex.extraction.potoken.WebViewPoTokenService
import com.aurawave.shared.network.HttpFailureLog
import com.aurawave.shared.network.sharedHttpTransportHandlesFailures
import com.aurawave.shared.network.sharedOkHttpClient
import com.aurawave.shared.youtube.logging.AuraWaveInnerTubeLogger
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp

/** Runs BotGuard in the `:potoken` process with the app's HTTP client and logs. */
class AuraWavePoTokenService : WebViewPoTokenService() {
    override val logger: InnerTubeLogger get() = AuraWaveInnerTubeLogger

    override fun createHttpClient(): HttpClient =
        HttpClient(OkHttp) {
            engine { preconfigured = sharedOkHttpClient }
            install(HttpFailureLog) { transportHandledByEngine = sharedHttpTransportHandlesFailures }
        }
}
