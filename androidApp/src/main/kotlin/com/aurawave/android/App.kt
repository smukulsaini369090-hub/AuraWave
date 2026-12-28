/*
 * AuraWave Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.aurawave.android

import android.app.Application
import android.app.UiModeManager
import android.app.WallpaperManager
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.database.sqlite.SQLiteFullException
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.quicksettings.TileService
import android.util.Log
import android.webkit.WebView
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.room3.useReaderConnection
import coil3.ImageLoader
import coil3.SingletonImageLoader
import com.aurawave.android.backup.BackupRestoreManager
import com.aurawave.android.carlights.CarLights
import com.aurawave.android.deviceconnect.AndroidDeviceConnect
import com.aurawave.android.di.appModule
import com.aurawave.android.locale.AppLocale
import com.aurawave.android.onboarding.LegacyInstallMigration
import com.aurawave.android.onboarding.OnboardingManager
import com.aurawave.android.onboarding.shouldApplyTvContinuePlaybackDefault
import com.aurawave.android.playback.AudioCacheManager
import com.aurawave.android.playback.DownloadService
import com.aurawave.android.playback.MusicService
import com.aurawave.android.playback.PlayerConnection
import com.aurawave.android.playback.SongDownloadManager
import com.aurawave.android.playback.SoundProof
import com.aurawave.android.playlistimport.AndroidPlaylistImportNotifier
import com.aurawave.android.quicksettings.MusicRecognizerTileService
import com.aurawave.android.recognition.MusicRecognitionService
import com.aurawave.android.scrobble.LastFmSessionNotification
import com.aurawave.android.ui.GlobalPlaybackNetworkMonitor
import com.aurawave.android.update.AppUpdateManager
import com.aurawave.android.utils.CrashHandler
import com.aurawave.android.utils.IconUtils
import com.aurawave.android.utils.SentryManager
import com.aurawave.android.utils.createAppImageLoader
import com.aurawave.android.utils.isAndroidCrashReportingAvailable
import com.aurawave.android.utils.isAndroidTv
import com.aurawave.android.widget.ExpressiveWidgetReceiver
import com.aurawave.android.widget.AuraWaveWidgetManager
import com.aurawave.android.widget.MusicWidgetReceiver
import com.aurawave.android.widget.PlaylistWidgetReceiver
import com.aurawave.android.widget.RecognizerWidgetReceiver
import com.aurawave.android.widget.RecognizerWidgets
import com.aurawave.android.widget.TurntableWidgetReceiver
import com.aurawave.android.widget.WidgetThemeConfig
import com.aurawave.shared.api.lastfm.LastFM
import com.aurawave.shared.api.lastfm.LastFmGalleryBrowser
import com.aurawave.shared.auth.AuthManager
import com.aurawave.shared.db.MusicDatabase
import com.aurawave.shared.db.checkAndroidDatabaseVersion
import com.aurawave.shared.discord.DiscordRpcManager
import com.aurawave.shared.discord.DiscordTokenStore
import com.aurawave.shared.discord.observeDiscordInitialization
import com.aurawave.shared.equalizer.EqualizerProfiles
import com.aurawave.shared.listentogether.network.isAllowedListenTogetherServerUrl
import com.aurawave.shared.network.cancelCallsInOfflineMode
import com.aurawave.shared.playlist.PendingPlaylistAdds
import com.aurawave.shared.scrobble.ScrobbleSessions
import com.aurawave.shared.settings.BlockedContent
import com.aurawave.shared.settings.ResumeOnOpenMode
import com.aurawave.shared.settings.Settings
import com.aurawave.shared.state.GlobalYouTube
import com.aurawave.shared.state.SongLikeState
import com.aurawave.shared.state.SongMetadataState
import com.aurawave.shared.state.coreModule
import com.aurawave.shared.youtube.di.sharedModule
import com.aurawave.shared.youtube.playback.AndroidContextProvider
import com.aurawave.shared.youtube.playback.PlaybackEventLevel
import com.aurawave.shared.youtube.playback.PlaybackEventLog
import com.aurawave.shared.youtube.playback.PlaybackNetworkStateStore
import com.aurawave.shared.youtube.strategy.ClientHealthTracker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import okhttp3.OkHttp
import org.jetbrains.compose.resources.ExperimentalResourceApi
import org.jetbrains.compose.resources.setResourceReaderAndroidContext
import org.koin.android.ext.android.get
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.startKoin
import timber.log.Timber
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import com.aurawave.shared.BuildConfig as SharedBuildConfig

class App :
    Application(),
    SingletonImageLoader.Factory {
    internal val startup = AppStartup()
    internal lateinit var recovery: StartupRecovery
        private set
    internal var infrastructureReady = false
        private set
    internal var restoringBackup = false
        private set

    val playbackNetworkMonitor by lazy { GlobalPlaybackNetworkMonitor(this) }

    lateinit var onboardingManager: OnboardingManager
        private set
    lateinit var legacyInstallMigration: LegacyInstallMigration
        private set

    var hadLegacyInstallationAtStartup: Boolean = false
        private set

    companion object {
        private const val TAG = "App"
        private const val COLD_BIND_TIMEOUT_MS = 1_500L
        lateinit var instance: App
            private set

        private var startupUpdateCheckClaimed = false

        @Synchronized
        fun claimStartupUpdateCheck(): Boolean {
            if (startupUpdateCheckClaimed) return false
            startupUpdateCheckClaimed = true
            return true
        }
    }

    override fun attachBaseContext(base: Context) {
        val process = currentProcessName()
        if (process != "${base.packageName}:crash") CrashHandler.install(base)
        if (process == "${base.packageName}:crash") {
            super.attachBaseContext(base)
            return
        }
        if (currentProcessName() == "${base.packageName}:potoken") {
            super.attachBaseContext(base)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) WebView.setDataDirectorySuffix("potoken")
        } else if (process == base.packageName) {
            recovery =
                StartupRecovery(CrashHandler.store(base).pendingReportId()) {
                    infrastructureReady = false
                    // Saving a crash report also needs disk space.
                    if (it is SQLiteFullException) {
                        StartupRecovery.Failure.StorageFull
                    } else {
                        StartupRecovery.Failure.Report(CrashHandler.record(base, it))
                    }
                }
            var context = base
            recovery.run { context = AppLocale.wrap(base) }
            super.attachBaseContext(context)
        } else {
            super.attachBaseContext(AppLocale.wrap(base))
        }
    }

    @OptIn(ExperimentalResourceApi::class)
    override fun onCreate() {
        super.onCreate()
        Timber.plant(AppFailureTree())
        instance = this
        AndroidContextProvider.applicationContext = applicationContext
        val processName = currentProcessName()
        if (processName == packageName) {
            recovery.run { initializeMainProcess() }
            return
        }
        setResourceReaderAndroidContext(applicationContext)
        if (processName == "$packageName:potoken" || processName == "$packageName:crash") {
            OkHttp.initialize(this)
        }
        if (processName == "$packageName:potoken" && BuildConfig.DEBUG) Timber.plant(Timber.DebugTree())
    }

    private lateinit var preparation: Deferred<Unit>
    private var appStart = 0L

    @OptIn(ExperimentalResourceApi::class)
    private fun initializeMainProcess() {
        setResourceReaderAndroidContext(applicationContext)
        appStart = SystemClock.elapsedRealtime()
        val hasPendingRestore = BackupRestoreManager.hasPendingRestore(this)
        restoringBackup = hasPendingRestore
        preparation =
            CoroutineScope(Dispatchers.IO).async {
                Settings.shared.hasCanvasToggle = true
                if (hasPendingRestore) {
                    BackupRestoreManager.applyPendingRestore(this@App)
                    Settings.shared.androidLastStorageAudit = 0L
                    Settings.shared.androidLastTrackedPlaylistSync = 0L
                }
                PlaybackNetworkStateStore.setOfflineMode(Settings.shared.offlineMode)
                prepareSettings()
            }
        CoroutineScope(Dispatchers.Main.immediate).launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                startup.initialize(
                    restore = { preparation.await() },
                    start = {
                        finishInfrastructure()
                        get<CoroutineScope>().launch(Dispatchers.IO) { cancelCallsInOfflineMode() }
                        withContext(Dispatchers.IO) {
                            playbackNetworkMonitor.start()
                            AppUpdateManager.ensureNotificationChannel(this@App)
                            AndroidPlaylistImportNotifier.ensureChannel(this@App)
                            // Open Room under startup recovery before background observers race to configure the journal.
                            if (onboardingManager.isComplete) get<MusicDatabase>().useReaderConnection { }
                            Snapshot.withMutableSnapshot {
                                migrateLegacyEqualizerProfiles()
                                EqualizerProfiles.ensureDefaultProfile()
                                // A new default writes JSON after the initial profile lookup. Warm the playback cache too.
                                EqualizerProfiles.configuration
                            }
                            Snapshot.withMutableSnapshot { SongLikeState.initialize() }
                            AuthManager().restorePersistedSession()
                        }
                        if (onboardingManager.isComplete) startDatabaseDependentServices()
                    },
                )
                restoringBackup = false
                if (hasPendingRestore) refreshWidgetsAfterRestore()
            } catch (error: Throwable) {
                recovery.capture(error)
            }
        }
    }

    private var wallpaperColorsListener: WallpaperManager.OnColorsChangedListener? = null
    private var widgetThemeObservationStarted = false

    private fun refreshWidgetsAfterRestore() {
        val manager = AppWidgetManager.getInstance(this) ?: return
        listOf(
            MusicWidgetReceiver::class.java,
            ExpressiveWidgetReceiver::class.java,
            PlaylistWidgetReceiver::class.java,
            TurntableWidgetReceiver::class.java,
            RecognizerWidgetReceiver::class.java,
        ).forEach { receiver ->
            val component = ComponentName(this, receiver)
            val ids = manager.getAppWidgetIds(component)
            if (ids.isNotEmpty()) {
                sendBroadcast(
                    Intent(
                        AppWidgetManager.ACTION_APPWIDGET_UPDATE,
                    ).setComponent(component).putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids),
                )
            }
        }
    }

    private fun observeWidgetThemeChanges() {
        if (widgetThemeObservationStarted) return
        widgetThemeObservationStarted = true
        get<CoroutineScope>().launch {
            snapshotFlow { WidgetThemeConfig.fromSettings() }
                .distinctUntilChanged()
                .collectLatest {
                    refreshInstalledWidgetsTheme()
                }
        }
        // Both registrations wait on system services that can be slow while the app starts.
        get<CoroutineScope>().launch(Dispatchers.IO) { registerSystemThemeListeners() }
    }

    private fun registerSystemThemeListeners() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            getSystemService(UiModeManager::class.java)?.addContrastChangeListener(mainExecutor) {
                get<CoroutineScope>().launch { refreshInstalledWidgetsTheme() }
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1 && wallpaperColorsListener == null) {
            runCatching {
                val listener =
                    WallpaperManager.OnColorsChangedListener { _, _ ->
                        if (Settings.shared.materialYouEnabled) {
                            get<CoroutineScope>().launch { refreshInstalledWidgetsTheme() }
                        }
                    }
                WallpaperManager.getInstance(this).addOnColorsChangedListener(listener, Handler(Looper.getMainLooper()))
                wallpaperColorsListener = listener
            }.onFailure { error ->
                Timber.tag(TAG).w(error, "Could not observe wallpaper color changes for widgets")
            }
        }
    }

    private suspend fun refreshInstalledWidgetsTheme() {
        runCatching {
            get<AuraWaveWidgetManager>().refreshWidgetsTheme()
        }.onFailure { error ->
            if (error is CancellationException) throw error
            Timber.tag(TAG).w(error, "Failed to refresh widgets after theme change")
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!infrastructureReady) return
        get<CoroutineScope>().launch { refreshInstalledWidgetsTheme() }
    }

    private fun prepareSettings() {
        // Startup and Room's first connection must see the same recovered database.
        val legacyInstallation by lazy {
            legacyInstallMigration = LegacyInstallMigration(this)
            checkAndroidDatabaseVersion(this)
            legacyInstallMigration.hasLegacyInstallation()
        }
        migrateCleartextIntegrations()
        // Consent must be migrated before Sentry reads it in finishInfrastructure.
        migrateTelemetryConsent()
        // The delegates cache the decrypted values used by playback and account observers.
        with(Settings.shared) {
            innerTubeCookie
            innerTubeAuthUser
            visitorData
            dataSyncId
            delegatedSessionId
            delegatedSessionDataSyncId
            accountName
            accountEmail
            accountChannelHandle
            accountThumbnail
            listenTogetherDesktopSession
        }

        val koinStart = SystemClock.elapsedRealtime()
        startKoin {
            androidContext(this@App)
            modules(coreModule, sharedModule, appModule { legacyInstallation })
        }
        Timber.tag(TAG).d("Koin init complete elapsed=%dms", SystemClock.elapsedRealtime() - koinStart)
        get<ClientHealthTracker>()
        hadLegacyInstallationAtStartup = legacyInstallation
        onboardingManager = OnboardingManager(this, hadLegacyInstallationAtStartup)
        if (hadLegacyInstallationAtStartup) {
            Settings.shared.migrateLegacyV13AccountSettings()
            // A cold MusicService bind may already have loaded the accounts before the migration ran.
            ScrobbleSessions.restorePersistedAccounts()
        }
        LastFmSessionNotification.register(this)
    }

    // Android Auto needs a session before onBind returns. A stalled Keystore must not hold Main indefinitely.
    internal fun ensureBoundServiceInfrastructure(): Boolean {
        if (!infrastructureReady && !restoringBackup) {
            recovery.run {
                val ready = runBlocking { withTimeoutOrNull(COLD_BIND_TIMEOUT_MS) { preparation.await() } }
                if (ready != null) finishInfrastructure()
            }
        }
        return infrastructureReady
    }

    private fun finishInfrastructure() {
        if (infrastructureReady) return
        check(!recovery.isRecovering)
        LastFM.initialize(SharedBuildConfig.LASTFM_API_KEY, SharedBuildConfig.LASTFM_SECRET)
        LastFM.renderedPageLoader = LastFmGalleryBrowser::load
        AppLocale.sync(this)
        applyTvContinuePlaybackDefault()
        setPlaybackServicesEnabled(onboardingManager.isComplete)
        if (onboardingManager.isComplete) SentryManager.initialize(this)

        if (BuildConfig.DEBUG) {
            Timber.plant(Timber.DebugTree())
        }

        CarLights.start(
            context = this,
            applicationScope = get<CoroutineScope>(),
            playerConnection = { get<PlayerConnection>() },
            imageLoader = { get<ImageLoader>() },
        )

        get<CoroutineScope>().launch(Dispatchers.Main.immediate) {
            ProcessLifecycleOwner
                .get()
                .lifecycle.currentStateFlow
                .map { it.isAtLeast(Lifecycle.State.STARTED) }
                .distinctUntilChanged()
                .collect(DiscordRpcManager::setForeground)
        }
        get<CoroutineScope>().launch(Dispatchers.Main.immediate) {
            // Session restore creates GlobalYouTube and its HTTP client on IO.
            startup.await()
            observeDiscordInitialization {
                DiscordTokenStore.init(this@App)
                DiscordRpcManager.init(GlobalYouTube.client)
            }
        }

        get<CoroutineScope>().launch {
            IconUtils.syncWithPreference(this@App)
        }

        get<CoroutineScope>().launch {
            BlockedContent.refreshAiSlopBlocklist()
        }
        get<CoroutineScope>().launch(Dispatchers.IO) {
            // SoundProof waits for connectivity, so it needs the first network snapshot.
            playbackNetworkMonitor.start()
            SoundProof.observe(cacheDir)
        }

        val nm = NotificationManagerCompat.from(this)
        nm.createNotificationChannel(
            NotificationChannelCompat
                .Builder(SongDownloadManager.CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
                .setName(getString(R.string.downloads))
                .build(),
        )
        nm.createNotificationChannel(
            NotificationChannelCompat
                .Builder(SongDownloadManager.COMPLETION_CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_DEFAULT)
                .setName(getString(R.string.completed_downloads))
                .build(),
        )

        infrastructureReady = true
        Timber.tag(TAG).d("App onCreate complete elapsed=%dms", SystemClock.elapsedRealtime() - appStart)
    }

    private fun migrateLegacyEqualizerProfiles() {
        if (Settings.shared.equalizerProfilesJson.isNotEmpty()) return
        val legacy = getSharedPreferences("nanosonic_eq_profiles", MODE_PRIVATE)
        EqualizerProfiles.migrateLegacy(legacy.getString("eq_profiles", null), legacy.getString("active_profile_id", null))
    }

    private fun migrateCleartextIntegrations() {
        if (!isAllowedListenTogetherServerUrl(Settings.shared.listenTogetherServerUrl)) {
            Settings.shared.listenTogetherServerUrl = Settings.DEFAULT_LISTEN_TOGETHER_SERVER_URL
        }
        Settings.shared.listenTogetherCustomServers =
            Settings.shared.listenTogetherCustomServers
                .lineSequence()
                .filter(::isAllowedListenTogetherServerUrl)
                .joinToString("\n")
    }

    private fun migrateTelemetryConsent() {
        if (!isAndroidCrashReportingAvailable()) return
        val preferences = getSharedPreferences("metrolist_security_migrations", MODE_PRIVATE)
        if (!preferences.getBoolean("telemetry_consent_v1", false)) {
            Settings.shared.sentryEnabled = false
            preferences.edit { putBoolean("telemetry_consent_v1", true) }
        }
    }

    private fun applyTvContinuePlaybackDefault() {
        val preferences = getSharedPreferences("metrolist_onboarding", MODE_PRIVATE)
        val applied = preferences.getBoolean("tv_continue_playback_default_v1", false)
        if (
            shouldApplyTvContinuePlaybackDefault(
                isTv = { isAndroidTv() },
                hasLegacyInstallation = hadLegacyInstallationAtStartup,
                onboardingComplete = onboardingManager.isComplete,
                migrationApplied = applied,
            )
        ) {
            Settings.shared.resumeOnOpenMode = ResumeOnOpenMode.ASK
            preferences.edit { putBoolean("tv_continue_playback_default_v1", true) }
        }
    }

    fun completeOnboarding(sendCrashReports: Boolean) {
        if (isAndroidCrashReportingAvailable()) Settings.shared.sentryEnabled = sendCrashReports
        onboardingManager.complete()
        setPlaybackServicesEnabled(true)
        SentryManager.initialize(this)
        startDatabaseDependentServices()
    }

    private fun setPlaybackServicesEnabled(enabled: Boolean) {
        val state =
            if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        listOf(MusicService::class.java, DownloadService::class.java).forEach { service ->
            packageManager.setComponentEnabledSetting(
                ComponentName(this, service),
                state,
                PackageManager.DONT_KILL_APP,
            )
        }
    }

    internal fun restoreDeviceConnectIfEnabled() {
        val canUseLocalNetwork = AndroidDeviceConnect.canUseLocalNetwork(this)
        get<CoroutineScope>().launch {
            AndroidDeviceConnect.manager.restoreIfEnabled(applicationContext, canUseLocalNetwork)
        }
    }

    private fun startDatabaseDependentServices() {
        get<CoroutineScope>().launch(Dispatchers.IO) {
            SongLikeState.recoverDatabaseLikes(get<MusicDatabase>())
        }
        get<CoroutineScope>().launch(Dispatchers.IO) { SentryManager.reportPlaybackClientStats() }
        get<CoroutineScope>().launch {
            MusicRecognitionService.status.collect {
                try {
                    TileService.requestListeningState(this@App, ComponentName(this@App, MusicRecognizerTileService::class.java))
                } catch (_: IllegalArgumentException) {
                    // Android rejects tile refreshes from a profile that is not the current user.
                } catch (error: SecurityException) {
                    Timber.tag(TAG).w(error, "Quick Settings tile refresh denied for this app or profile")
                }
            }
        }
        get<CoroutineScope>().launch {
            MusicRecognitionService.status.collectLatest {
                RecognizerWidgets.update(this@App)
            }
        }
        observeWidgetThemeChanges()
        SongMetadataState.bind(get<MusicDatabase>(), get<CoroutineScope>())
        PendingPlaylistAdds.bind(get<MusicDatabase>(), get<CoroutineScope>())
        get<SongDownloadManager>().observeTrackedPlaylists(get<CoroutineScope>())
        get<CoroutineScope>().launch {
            PlaybackNetworkStateStore.state
                .map { it.connected }
                .distinctUntilChanged()
                .collectLatest { connected ->
                    if (connected) get<AudioCacheManager>().repairDownloadedArtwork()
                }
        }
        get<CoroutineScope>().launch {
            val settings = Settings.shared
            val location = Json.encodeToString(listOf(settings.audioCacheLocation, settings.downloadLocation, settings.customDownloadPath))
            val now = System.currentTimeMillis()
            if (get<AudioCacheManager>().needsLegacyAudioImport() ||
                startupMaintenanceDue(settings.androidLastStorageAudit, now, STORAGE_AUDIT_INTERVAL_MS) ||
                settings.androidStorageAuditLocation != location
            ) {
                runStartupStorageAudit(
                    audit = { get<AudioCacheManager>().reconcileStorage() },
                    onSuccess = {
                        settings.androidStorageAuditLocation = location
                        settings.androidLastStorageAudit = now
                    },
                    onFailure = { Timber.tag(TAG).w(it, "Startup storage audit failed; retrying on next startup") },
                )
            }
        }
        get<CoroutineScope>().launch {
            val now = System.currentTimeMillis()
            if (Settings.shared.autoDownloadPlaylistAdditions && PlaybackNetworkStateStore.current.connected &&
                startupMaintenanceDue(Settings.shared.androidLastTrackedPlaylistSync, now, TRACKED_PLAYLIST_SYNC_INTERVAL_MS)
            ) {
                if (get<SongDownloadManager>().syncTrackedPlaylists()) Settings.shared.androidLastTrackedPlaylistSync = now
            }
        }
        get<CoroutineScope>().launch {
            SongLikeState.newLikes.collect { song ->
                if (Settings.shared.autoDownloadOnLike) get<SongDownloadManager>().download(song)
            }
        }
        get<CoroutineScope>().launch(Dispatchers.IO) {
            if (get<SongDownloadManager>().hasRunnableDownloads()) DownloadService.start(this@App)
        }
    }

    override fun newImageLoader(context: Context): ImageLoader = createAppImageLoader(context)
}

private class AppFailureTree : Timber.Tree() {
    override fun isLoggable(
        tag: String?,
        priority: Int,
    ): Boolean = priority == Log.WARN || priority == Log.ERROR

    override fun log(
        priority: Int,
        tag: String?,
        message: String,
        t: Throwable?,
    ) {
        val level =
            when (priority) {
                Log.ERROR -> PlaybackEventLevel.ERROR
                Log.WARN -> PlaybackEventLevel.WARN
                else -> return
            }
        if (message.startsWith("[YtLogger] ")) return
        val messageWithoutThrowable =
            t?.let { throwable ->
                val stackTrace =
                    StringWriter(256)
                        .also { writer ->
                            throwable.printStackTrace(PrintWriter(writer, false))
                        }.toString()
                message.removeSuffix("\n$stackTrace").removeSuffix(stackTrace).removeSuffix("\n")
            } ?: message
        PlaybackEventLog.captureApplicationFailure(level, tag ?: "Android", messageWithoutThrowable, t)
    }
}

private fun currentProcessName(): String =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        Application.getProcessName()
    } else {
        File("/proc/self/cmdline").readText().substringBefore('\u0000')
    }
