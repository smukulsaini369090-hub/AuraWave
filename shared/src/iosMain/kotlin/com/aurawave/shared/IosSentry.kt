package com.aurawave.shared

import com.aurawave.shared.settings.Settings
import com.aurawave.shared.utils.isCrashReportingAvailable
import com.aurawave.shared.youtube.playback.PlaybackNetworkStateStore

/** Sideloading changes bundle IDs and drops version suffixes, so neither identifies the release. */
fun iosSentryRelease(): String = "com.aurawave.ios@${BuildConfig.APP_VERSION}"

/** Swift cannot see [BuildConfig]. */
fun iosSentryDsn(): String = BuildConfig.SENTRY_DSN

fun iosCrashReportingAvailable(): Boolean = isCrashReportingAvailable()

/** The crash screen opens before [AuraWavePlatform.initialize], so crash reporting has to apply the saved mode itself. */
fun applyOfflineModeToIosCrashReports() = PlaybackNetworkStateStore.setOfflineMode(Settings.shared.offlineMode)

fun iosCrashReportsBlockedByOfflineMode(): Boolean = PlaybackNetworkStateStore.blocked.value
