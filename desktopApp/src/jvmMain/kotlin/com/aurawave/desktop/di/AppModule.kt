/**
 * AuraWave Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.aurawave.desktop.di

import com.aurawave.desktop.state.playback.PlayerState
import com.aurawave.desktop.storage.DownloadManager
import com.aurawave.desktop.storage.SongCacheManager
import com.aurawave.desktop.storage.desktopSongOfflineAvailability
import com.aurawave.desktop.utils.ComposeTrayManager
import com.aurawave.desktop.youtube.DesktopPageBoundTokenRuntime
import com.metrolist.innertubex.extraction.TokenProvider
import com.aurawave.shared.db.MusicDatabase
import com.aurawave.shared.db.OfflineSongAvailability
import com.aurawave.shared.db.daos.DatabaseDao
import com.aurawave.shared.db.getDatabaseBuilder
import com.aurawave.shared.utils.OsUtil
import com.aurawave.shared.youtube.playback.DesktopTokenProvider
import com.aurawave.shared.youtube.playback.LocalAudioSource
import org.koin.dsl.module

val composeStateModule =
    module {
        single<MusicDatabase> { getDatabaseBuilder().build() }
        single<LocalAudioSource> {
            LocalAudioSource { id, song ->
                DownloadManager.getLocalPlaybackResource(id, song) ?: SongCacheManager.getCachedPlaybackResource(id, song)
            }
        }
        single<DatabaseDao> { get<MusicDatabase>().dao() }
        single<OfflineSongAvailability> { desktopSongOfflineAvailability(get()) }
        single {
            // Outside Windows the token WebView lives in the main window, which composes nothing while a --minimized
            // launch keeps it hidden, so playback goes without PO tokens until the window is first shown.
            DesktopPageBoundTokenRuntime(isHostAvailable = { OsUtil.isWindows || !ComposeTrayManager.isHiddenAtStart })
        }
        single<TokenProvider> {
            DesktopTokenProvider(get<DesktopPageBoundTokenRuntime>()) {
                val queue = PlayerState.queue.snapshots.value
                queue.displayedItems
                    .asSequence()
                    .drop(queue.currentIndex + 1)
                    .take(2)
                    .map { it.id }
                    .toList()
            }
        }
    }
