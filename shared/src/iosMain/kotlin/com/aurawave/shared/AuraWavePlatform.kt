package com.aurawave.shared

import com.aurawave.shared.api.artwork.AnimatedArtworkService
import com.aurawave.shared.api.lastfm.LastFM
import com.aurawave.shared.auth.AuthManager
import com.aurawave.shared.backup.IosBackupRestoreManager
import com.aurawave.shared.db.MusicDatabase
import com.aurawave.shared.db.daos.DatabaseDao
import com.aurawave.shared.db.getDatabaseBuilder
import com.aurawave.shared.discord.DiscordRpcManager
import com.aurawave.shared.playback.MusicPlayer
import com.aurawave.shared.repository.LyricsRepository
import com.aurawave.shared.scrobble.ScrobbleSessions
import com.aurawave.shared.settings.BlockedContent
import com.aurawave.shared.settings.Settings
import com.aurawave.shared.settings.recoverIosCredentials
import com.aurawave.shared.state.GlobalYouTube
import com.aurawave.shared.state.SongLikeState
import com.aurawave.shared.state.coreModule
import com.aurawave.shared.youtube.di.sharedModule
import com.aurawave.shared.youtube.playback.PlaybackNetworkStateStore
import com.aurawave.shared.youtube.playback.StreamResolver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.koin.core.context.startKoin
import org.koin.dsl.module
import org.koin.mp.KoinPlatform
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.UIKit.UIApplicationDidBecomeActiveNotification
import platform.UIKit.UIApplicationProtectedDataDidBecomeAvailable

object AuraWavePlatform {
    private var isInitialized = false

    fun initialize() {
        if (isInitialized) return
        IosBackupRestoreManager().recoverInterruptedRestore()
        isInitialized = true
        PlaybackNetworkStateStore.setOfflineMode(Settings.shared.offlineMode)
        startKoin {
            modules(
                coreModule,
                sharedModule,
                module {
                    single<MusicDatabase> { getDatabaseBuilder(null).build() }
                    single<DatabaseDao> { get<MusicDatabase>().dao() }
                    single { AnimatedArtworkService(GlobalYouTube.client) }
                    single { MusicPlayer(animatedArtworkService = get()) }
                },
            )
        }

        LastFM.initialize(
            apiKey = BuildConfig.LASTFM_API_KEY,
            secret = BuildConfig.LASTFM_SECRET,
        )
        LastFM.sessionKey = Settings.shared.lastFmSession.ifBlank { null }
        ScrobbleSessions.restorePersistedAccounts()

        AuthManager().restorePersistedSession()
        observeCredentialRecovery()

        val startupScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        startupScope.launch {
            BlockedContent.refreshAiSlopBlocklist()
        }
        startupScope.launch {
            val _ =
                runCatching {
                    KoinPlatform.getKoin().get<StreamResolver>().prewarm()
                }
        }
    }

    private fun observeCredentialRecovery() {
        val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
        listOf(UIApplicationProtectedDataDidBecomeAvailable, UIApplicationDidBecomeActiveNotification).forEach { name ->
            NSNotificationCenter.defaultCenter.addObserverForName(name, null, NSOperationQueue.mainQueue) {
                if (recoverIosCredentials()) {
                    scope.launch {
                        refreshRestoredSettings()
                        AuthManager().restoreSession()
                    }
                }
            }
        }
    }

    suspend fun reopenDatabaseAfterRestore(): MusicDatabase {
        val koin = KoinPlatform.getKoin()
        val database = getDatabaseBuilder(null).build()
        koin.declare(database)
        koin.declare(database.dao())
        koin.declare(MusicPlayer(animatedArtworkService = koin.get()))
        koin.declare(
            LyricsRepository(
                lyricsClient = koin.get(),
                lyricsTranslationClient = koin.get(),
                databaseDao = database.dao(),
                youtubeLyricsApi = koin.get(),
                aiModelCatalog = koin.get(),
            ),
        )
        refreshRestoredSettings()
        return database
    }

    suspend fun refreshRestoredSettings() {
        DiscordRpcManager.reloadAfterRestore(GlobalYouTube.client)
        AuthManager().restorePersistedSession()
        ScrobbleSessions.restorePersistedAccounts()
        SongLikeState.refreshFromSettings()
    }
}
