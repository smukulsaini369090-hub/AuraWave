/*
 * AuraWave Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.aurawave.shared.settings

import androidx.compose.runtime.SnapshotMutationPolicy
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import com.aurawave.shared.BuildConfig
import com.aurawave.shared.api.lyrics.AiProviderPreset
import com.aurawave.shared.api.lyrics.AiProviderPresets
import com.aurawave.shared.auth.hasSupportedYouTubeAuthCookie
import com.aurawave.shared.backup.AutoBackupFrequency
import com.aurawave.shared.constants.ActiveLyricsAboveArtworkKey
import com.aurawave.shared.constants.ActiveLyricsTextPositionKey
import com.aurawave.shared.constants.AddToQueueBeforeUpcomingKey
import com.aurawave.shared.constants.AiSlopBlocklistCacheKey
import com.aurawave.shared.constants.AiSlopBlocklistUpdatedAtKey
import com.aurawave.shared.constants.AlbumFilter
import com.aurawave.shared.constants.AlbumFilterKey
import com.aurawave.shared.constants.AndroidActiveFontIdKey
import com.aurawave.shared.constants.AndroidAutoPinnedPlaylistPlaybackModeKey
import com.aurawave.shared.constants.AndroidAutoPinnedPlaylistsJsonKey
import com.aurawave.shared.constants.AndroidAutoSongPlaybackModeKey
import com.aurawave.shared.constants.AndroidAutoTargetPlaylistKey
import com.aurawave.shared.constants.AndroidAutoVoiceSearchNameConflictKey
import com.aurawave.shared.constants.AndroidCustomFontFileKey
import com.aurawave.shared.constants.AndroidCustomFontNameKey
import com.aurawave.shared.constants.AndroidLastStorageAuditKey
import com.aurawave.shared.constants.AndroidLastTrackedPlaylistSyncKey
import com.aurawave.shared.constants.AndroidRefreshRateModeKey
import com.aurawave.shared.constants.AndroidStorageAuditLocationKey
import com.aurawave.shared.constants.AnimatedArtworkCacheSizeKey
import com.aurawave.shared.constants.AnimatedCoverCacheJsonKey
import com.aurawave.shared.constants.AnimatedCoverCacheSizeKey
import com.aurawave.shared.constants.AnimatedCoverResolutionKey
import com.aurawave.shared.constants.AppIconKey
import com.aurawave.shared.constants.AppLanguageKey
import com.aurawave.shared.constants.AppleMusicArtistCacheJsonKey
import com.aurawave.shared.constants.AppleMusicArtistImagesKey
import com.aurawave.shared.constants.AppleMusicArtistVideoResolutionKey
import com.aurawave.shared.constants.AppleMusicArtistVideosKey
import com.aurawave.shared.constants.ArtistFilter
import com.aurawave.shared.constants.ArtistFilterKey
import com.aurawave.shared.constants.ArtistNameAliasesJsonKey
import com.aurawave.shared.constants.AudioBoostDbKey
import com.aurawave.shared.constants.AudioClarityModeKey
import com.aurawave.shared.constants.AudioOffloadFailedBuildKey
import com.aurawave.shared.constants.AudioOutputDeviceKey
import com.aurawave.shared.constants.AudioOutputDeviceNameKey
import com.aurawave.shared.constants.AudioTrackPlaybackParamsKey
import com.aurawave.shared.constants.AudiophileAutopilotEnabledKey
import com.aurawave.shared.constants.LosslessIsrcCacheJsonKey
import com.aurawave.shared.constants.LosslessMirrorUrlsJsonKey
import com.aurawave.shared.constants.LosslessRegistryCacheJsonKey
import com.aurawave.shared.constants.LosslessRegistrySyncedAtMsKey
import com.aurawave.shared.constants.PureDirectModeKey
import com.aurawave.shared.constants.CrystalClarityOverrideKey
import com.aurawave.shared.constants.CrystalIntensityKey
import com.aurawave.shared.constants.DeviceAudioMemoryJsonKey
import com.aurawave.shared.constants.RouteAudioToSoundBrainKey
import com.aurawave.shared.constants.SmartAudioAdvisorJsonKey
import com.aurawave.shared.constants.StudioDspEnabledKey
import com.aurawave.shared.constants.StudioDspPresetKey
import com.aurawave.shared.constants.UltraAutopilotConfiguredKey
import com.aurawave.shared.constants.UserCustomizedSongCacheSizeKey
import com.aurawave.shared.constants.AutoBackupEnabledKey
import com.aurawave.shared.constants.AutoBackupFrequencyKey
import com.aurawave.shared.constants.AutoBackupLastSuccessEpochKey
import com.aurawave.shared.constants.AutoDownloadPlaylistAdditionsKey
import com.aurawave.shared.constants.AutoInstallUpdatesKey
import com.aurawave.shared.constants.AutoPureBlackKey
import com.aurawave.shared.constants.AutomixMobileDataKey
import com.aurawave.shared.constants.BlockAiSlopArtistsKey
import com.aurawave.shared.constants.BlockedArtistsUndoHintShownKey
import com.aurawave.shared.constants.BlockedSongsUndoHintShownKey
import com.aurawave.shared.constants.BlockedUsersUndoHintShownKey
import com.aurawave.shared.constants.CachedCollectionSortDirectionKey
import com.aurawave.shared.constants.CachedCollectionSortKey
import com.aurawave.shared.constants.CachedSongsCustomOrderKey
import com.aurawave.shared.constants.CanvasCacheSizeKey
import com.aurawave.shared.constants.CanvasContentOrderKey
import com.aurawave.shared.constants.CanvasEnabledSourcesKey
import com.aurawave.shared.constants.CarLightsAutoConnectKey
import com.aurawave.shared.constants.CarLightsCentralRoleKey
import com.aurawave.shared.constants.CarLightsDeviceAddressKey
import com.aurawave.shared.constants.CarLightsDeviceNameKey
import com.aurawave.shared.constants.CarLightsDoorsRoleKey
import com.aurawave.shared.constants.CarLightsEnabledKey
import com.aurawave.shared.constants.CarLightsRearRoleKey
import com.aurawave.shared.constants.CarLightsVividKey
import com.aurawave.shared.constants.CastEnabledKey
import com.aurawave.shared.constants.CastVolumeStepKey
import com.aurawave.shared.constants.ClassicRecommendationsKey
import com.aurawave.shared.constants.CollectionCoversKey
import com.aurawave.shared.constants.DatabaseLikesRecoveryVersionKey
import com.aurawave.shared.constants.DefaultOpenTabKey
import com.aurawave.shared.constants.DelegatedSessionDataSyncIdKey
import com.aurawave.shared.constants.DelegatedSessionIdKey
import com.aurawave.shared.constants.DeletedPlaylistIdsJsonKey
import com.aurawave.shared.constants.DensityScaleKey
import com.aurawave.shared.constants.DesktopLyricsPaneWidthKey
import com.aurawave.shared.constants.DesktopQueuePaneWidthKey
import com.aurawave.shared.constants.DesktopRenderBackendKey
import com.aurawave.shared.constants.DesktopStoppedDownloadIdsJsonKey
import com.aurawave.shared.constants.DesktopWindowPlacementKey
import com.aurawave.shared.constants.DesktopWindowPositionKey
import com.aurawave.shared.constants.DeviceConnectDefaultDeviceIdKey
import com.aurawave.shared.constants.DeviceConnectExperimentalEnabledKey
import com.aurawave.shared.constants.DeviceConnectServerPortKey
import com.aurawave.shared.constants.DevtoolsBenchmarkClientsKey
import com.aurawave.shared.constants.DevtoolsPlaybackClientKey
import com.aurawave.shared.constants.DevtoolsUnlockedKey
import com.aurawave.shared.constants.DisableAnimatedArtworkOnMobileDataKey
import com.aurawave.shared.constants.DiscordAlbumTemplateKey
import com.aurawave.shared.constants.DiscordPendingAuthSessionKey
import com.aurawave.shared.constants.DownloadQueueJsonKey
import com.aurawave.shared.constants.DownloadedCollectionSortDirectionKey
import com.aurawave.shared.constants.DownloadedCollectionSortKey
import com.aurawave.shared.constants.EnableHapticFeedbackKey
import com.aurawave.shared.constants.EnableLandscapeScalingKey
import com.aurawave.shared.constants.EqualizerActiveProfileIdKey
import com.aurawave.shared.constants.EqualizerCurrentProfileJsonKey
import com.aurawave.shared.constants.EqualizerEnabledKey
import com.aurawave.shared.constants.EqualizerProfilesJsonKey
import com.aurawave.shared.constants.ExplicitOnlyKey
import com.aurawave.shared.constants.ExpressiveMiniPlayerArtworkPlaybackKey
import com.aurawave.shared.constants.ExpressiveMiniPlayerCookieArtworkKey
import com.aurawave.shared.constants.ExpressiveMiniPlayerShapeMotionKey
import com.aurawave.shared.constants.FloatingNavBarKey
import com.aurawave.shared.constants.FloatingTopBarKey
import com.aurawave.shared.constants.ForceBottomNavBarKey
import com.aurawave.shared.constants.GitHubNTransformConfigUrlKey
import com.aurawave.shared.constants.GlobalLyricsOffsetMsKey
import com.aurawave.shared.constants.GridItemSizeKey
import com.aurawave.shared.constants.HasNewUploadsKey
import com.aurawave.shared.constants.HiddenHomeItemsJsonKey
import com.aurawave.shared.constants.HiddenHomeUndoHintShownKey
import com.aurawave.shared.constants.HiddenLibraryUndoHintShownKey
import com.aurawave.shared.constants.HideNonMusicalVideosKey
import com.aurawave.shared.constants.HidePlaylistRecommendationsKey
import com.aurawave.shared.constants.HideRecentSearchesKey
import com.aurawave.shared.constants.HideShortSongsKey
import com.aurawave.shared.constants.HistoryPlaylistsEnabledKey
import com.aurawave.shared.constants.IosCustomFontFileKey
import com.aurawave.shared.constants.IosCustomFontNameKey
import com.aurawave.shared.constants.IosCustomFontRevisionKey
import com.aurawave.shared.constants.IosOnboardingCompleteKey
import com.aurawave.shared.constants.KeepDownloadedPlaylistsJsonKey
import com.aurawave.shared.constants.KeepPausedOnSongChangeKey
import com.aurawave.shared.constants.KnownUploadIdsJsonKey
import com.aurawave.shared.constants.LastFmArtistCacheJsonKey
import com.aurawave.shared.constants.LastFmPhotoCacheJsonKey
import com.aurawave.shared.constants.LastLibraryRefreshAccountKey
import com.aurawave.shared.constants.LastLibraryRefreshEpochKey
import com.aurawave.shared.constants.LastRemoteLibraryItemKeysJsonKey
import com.aurawave.shared.constants.LibraryGridColumnsKey
import com.aurawave.shared.constants.LibraryManualOrderKey
import com.aurawave.shared.constants.LibraryPinchColumnsKey
import com.aurawave.shared.constants.LibrarySortDirectionKey
import com.aurawave.shared.constants.LibrarySortingByFilterKey
import com.aurawave.shared.constants.LibraryViewsByFilterKey
import com.aurawave.shared.constants.LikedSongSortDirectionKey
import com.aurawave.shared.constants.LikedSongSortKey
import com.aurawave.shared.constants.LikedSongsCustomOrdersJsonKey
import com.aurawave.shared.constants.LikedSongsOrderAccountKey
import com.aurawave.shared.constants.LikedSongsOrderCustomizedKey
import com.aurawave.shared.constants.LikedSongsRecencyJsonKey
import com.aurawave.shared.constants.ListenBrainzApiUrlKey
import com.aurawave.shared.constants.ListenTogetherEnabledKey
import com.aurawave.shared.constants.ListenTogetherServerMetadataKey
import com.aurawave.shared.constants.LoudnessLevelKey
import com.aurawave.shared.constants.LyricsActiveByRealTimingKey
import com.aurawave.shared.constants.LyricsAlwaysShowBackgroundLinesKey
import com.aurawave.shared.constants.LyricsNeutralColorKey
import com.aurawave.shared.constants.LyricsOpenRouterOAuthKey
import com.aurawave.shared.constants.LyricsOpenRouterOAuthSessionKey
import com.aurawave.shared.constants.LyricsPlusLighterKey
import com.aurawave.shared.constants.LyricsProgressiveBlurKey
import com.aurawave.shared.constants.LyricsShareImageStyleKey
import com.aurawave.shared.constants.LyricsShowOriginalLyricsKey
import com.aurawave.shared.constants.LyricsSimpMusicEnabledKey
import com.aurawave.shared.constants.LyricsYoutubeCaptionsEnabledKey
import com.aurawave.shared.constants.LyricsYoutubeMusicEnabledKey
import com.aurawave.shared.constants.MatugenThemeKey
import com.aurawave.shared.constants.AuraEasterEggUnlockedKey
import com.aurawave.shared.constants.MinimumSongDurationSecondsKey
import com.aurawave.shared.constants.MixedPlaylistsJsonKey
import com.aurawave.shared.constants.MonochromePlayerControlsKey
import com.aurawave.shared.constants.MultilineSongTitlesKey
import com.aurawave.shared.constants.MusicMembershipKey
import com.aurawave.shared.constants.MusicVideoCacheJsonKey
import com.aurawave.shared.constants.MusicVideoPlaybackEnabledKey
import com.aurawave.shared.constants.MusicVideoQualityKey
import com.aurawave.shared.constants.OfflineModeKey
import com.aurawave.shared.constants.PauseOnMuteKey
import com.aurawave.shared.constants.PendingContinuePlaybackKey
import com.aurawave.shared.constants.PendingRemoteLibraryRemovalKeysJsonKey
import com.aurawave.shared.constants.PendingSongVotesJsonKey
import com.aurawave.shared.constants.PersistentPlaybackPositionKey
import com.aurawave.shared.constants.PersistentPlaybackStateKey
import com.aurawave.shared.constants.PinMiniplayerOnHyprlandKey
import com.aurawave.shared.constants.PlayAlongsideOtherAppsKey
import com.aurawave.shared.constants.PlayVideosInMiniPlayerKey
import com.aurawave.shared.constants.PlaybackClientHealthJsonKey
import com.aurawave.shared.constants.PlaybackClientStatsJsonKey
import com.aurawave.shared.constants.PlaybackClientStatsLaunchesKey
import com.aurawave.shared.constants.PlaybackPitchKey
import com.aurawave.shared.constants.PlaybackSpeedKey
import com.aurawave.shared.constants.PlayerActionsAtBottomKey
import com.aurawave.shared.constants.PlayerConfigRemoteEtagKey
import com.aurawave.shared.constants.PlayerConfigRemoteSourceUrlKey
import com.aurawave.shared.constants.PlaylistCollectionSortingsKey
import com.aurawave.shared.constants.PlaylistEditLockKey
import com.aurawave.shared.constants.PlaylistPickerSortDirectionKey
import com.aurawave.shared.constants.PlaylistPickerSortKey
import com.aurawave.shared.constants.PlaylistSongSortingsKey
import com.aurawave.shared.constants.PodcastSeekOnSkipKey
import com.aurawave.shared.constants.PreferWordSyncedLyricsKey
import com.aurawave.shared.constants.PromptContinuePlaybackKey
import com.aurawave.shared.constants.QueuedYouTubeHistoryJsonKey
import com.aurawave.shared.constants.RecentPlayedSearchSongsJsonKey
import com.aurawave.shared.constants.RemoteApiAllowNetworkKey
import com.aurawave.shared.constants.RemoteApiClientsKey
import com.aurawave.shared.constants.RemoteApiEnabledKey
import com.aurawave.shared.constants.RemoteApiMcpEnabledKey
import com.aurawave.shared.constants.RemoteApiPortKey
import com.aurawave.shared.constants.ReplaceSystemPreviousWithLikeKey
import com.aurawave.shared.constants.ResumeOnBluetoothConnectKey
import com.aurawave.shared.constants.ResumeOnOpenModeKey
import com.aurawave.shared.constants.ScrobblingEnabledKey
import com.aurawave.shared.constants.SeekDurationSecondsKey
import com.aurawave.shared.constants.SendspinCredentialsKey
import com.aurawave.shared.constants.SentryEnabledKey
import com.aurawave.shared.constants.ShowBottomNavHomeKey
import com.aurawave.shared.constants.ShowBottomNavLibraryKey
import com.aurawave.shared.constants.ShowBottomNavSearchKey
import com.aurawave.shared.constants.ShowExpressiveMiniPlayerLikeButtonKey
import com.aurawave.shared.constants.ShowExpressiveMiniPlayerNextButtonKey
import com.aurawave.shared.constants.ShowExpressiveMiniPlayerPlayPauseButtonKey
import com.aurawave.shared.constants.ShowExpressiveMiniPlayerPlaylistButtonKey
import com.aurawave.shared.constants.ShowExpressiveMiniPlayerPreviousButtonKey
import com.aurawave.shared.constants.ShowExpressiveMiniPlayerProgressKey
import com.aurawave.shared.constants.ShowExpressiveMiniPlayerSubscribeButtonKey
import com.aurawave.shared.constants.ShowLyricsOnPlayerKey
import com.aurawave.shared.constants.ShowMiniPlayerLikeButtonKey
import com.aurawave.shared.constants.ShowMiniPlayerPlaylistButtonKey
import com.aurawave.shared.constants.ShowMiniPlayerSubscribeButtonKey
import com.aurawave.shared.constants.ShowOnlySelectedHomeSectionsKey
import com.aurawave.shared.constants.ShowPlayerCastButtonKey
import com.aurawave.shared.constants.ShowPlayerCollapseButtonKey
import com.aurawave.shared.constants.ShowPlayerVideoButtonKey
import com.aurawave.shared.constants.ShowTaskbarProgressKey
import com.aurawave.shared.constants.SkipSoundProofArtistsKey
import com.aurawave.shared.constants.SleepTimerDefaultFadeOutKey
import com.aurawave.shared.constants.SleepTimerDefaultFinishCurrentSongKey
import com.aurawave.shared.constants.SleepTimerDefaultMinutesKey
import com.aurawave.shared.constants.SliderTrackThicknessDpKey
import com.aurawave.shared.constants.SlimNavBarKey
import com.aurawave.shared.constants.SongShareLinkKey
import com.aurawave.shared.constants.SonosphereEnabledKey
import com.aurawave.shared.constants.SonosphereTokenKey
import com.aurawave.shared.constants.SonosphereUseNowPlayingKey
import com.aurawave.shared.constants.SonosphereUsernameKey
import com.aurawave.shared.constants.SpeedDialArtworkRefreshTimesKey
import com.aurawave.shared.constants.SpeedDialSurprisePinnedKey
import com.aurawave.shared.constants.SponsorBlockEnabledKey
import com.aurawave.shared.constants.SupportPromptDismissedKey
import com.aurawave.shared.constants.SupportPromptLaunchThresholdKey
import com.aurawave.shared.constants.SupportPromptLaunchesKey
import com.aurawave.shared.constants.SwipeToRemoveFromQueueKey
import com.aurawave.shared.constants.SwipeToRemoveSongKey
import com.aurawave.shared.constants.SwipeToSongKey
import com.aurawave.shared.constants.TealAppPasswordKey
import com.aurawave.shared.constants.TealDidKey
import com.aurawave.shared.constants.TealEnabledKey
import com.aurawave.shared.constants.TealHandleKey
import com.aurawave.shared.constants.TealPdsUrlKey
import com.aurawave.shared.constants.TealUseNowPlayingKey
import com.aurawave.shared.constants.TempoPitchPresetsJsonKey
import com.aurawave.shared.constants.TokenLoginWarningDismissedKey
import com.aurawave.shared.constants.UpdateInstallMethodKey
import com.aurawave.shared.constants.UseLegacyShuffleKey
import com.aurawave.shared.constants.VarispeedKey
import com.aurawave.shared.constants.VideoViewerVisibleKey
import com.aurawave.shared.constants.VoiceSearchEnabledKey
import com.aurawave.shared.constants.WrappedCardDismissedYearKey
import com.aurawave.shared.constants.WrappedCardV141ResetKey
import com.aurawave.shared.constants.YouTubeCanvasQualityKey
import com.aurawave.shared.model.CollectionSort
import com.aurawave.shared.model.LyricsProvider
import com.aurawave.shared.model.PlaylistPickerSort
import com.aurawave.shared.model.PlaylistSongSort
import com.aurawave.shared.model.SortDirection
import com.aurawave.shared.playback.SleepTimerDefaults
import com.aurawave.shared.remoteapi.DEFAULT_REMOTE_API_PORT
import com.aurawave.shared.update.ReleaseVersion
import com.aurawave.shared.youtube.playback.PlaybackNetworkState
import com.aurawave.shared.youtube.playback.PlaybackNetworkStateStore
import com.russhwolf.settings.get
import com.russhwolf.settings.set
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.enums.enumEntries
import kotlin.properties.PropertyDelegateProvider
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty
import kotlin.reflect.KProperty0
import kotlin.uuid.Uuid
import com.russhwolf.settings.Settings as MultiplatformSettings

class Settings(
    internal val settings: MultiplatformSettings,
) {
    private val settingTypes = mutableMapOf<String, SettingType>()
    private val preferenceRefreshers = mutableMapOf<String, () -> Unit>()
    private val preferenceDefaults = mutableMapOf<String, Any?>()

    init {
        if ((settings as? DeferredSecretMigrationSettings)?.secretRecoveryPending != true) migrateInitialSettings()
    }

    private fun migrateInitialSettings() {
        migrateLegacySettings(settings)
        migrateAnimatedArtworkCacheSettings(settings)
        if (!settings.getBoolean(WrappedCardV141ResetKey, false) &&
            ReleaseVersion.parse(BuildConfig.APP_VERSION)?.let { it >= ReleaseVersion(14, 1, 0, emptyList()) } == true
        ) {
            settings.removeExisting(WrappedCardDismissedYearKey)
            settings.putBoolean(WrappedCardV141ResetKey, true)
        }
        settings.getFloatOrNull(SliderTrackThicknessDpKey)?.let { thickness ->
            if (thickness !in 2f..10f) settings.putFloat(SliderTrackThicknessDpKey, thickness.coerceIn(2f, 10f))
        }
        if (!settings.hasKey("keepScreenOnMode") && settings.getBoolean("keepScreenOn", false)) {
            settings.putInt("keepScreenOnMode", KeepScreenOnMode.PLAYER_AND_LYRICS.ordinal)
        }
        if (!settings.hasKey(ResumeOnOpenModeKey) && settings.getBoolean(PromptContinuePlaybackKey, false)) {
            settings.putInt(ResumeOnOpenModeKey, ResumeOnOpenMode.ASK.ordinal)
        }
        settings.removeExisting(
            PromptContinuePlaybackKey,
            "keepScreenOn",
            "listenTogetherPairedRoomCode",
            "listenTogetherAutoJoinPairedRoom",
            "deviceConnectRequireApproval",
            "deviceConnectLastUsedDeviceId",
        )
    }

    fun migrateLegacyV13AccountSettings() {
        if (lastFmUsername.isBlank()) {
            lastFmUsername = settings.getString("lastfmUsername", "")
        }
        if (lastFmSession.isBlank()) {
            lastFmSession = settings.getString("lastfmSession", "")
        }
    }

    private val sleepTimerDefaultMinutes by preference(SleepTimerDefaultMinutesKey, 15)
    private val sleepTimerDefaultFinishCurrentSong by preference(SleepTimerDefaultFinishCurrentSongKey, false)
    private val sleepTimerDefaultFadeOut by preference(SleepTimerDefaultFadeOutKey, false)

    val sleepTimerDefaults: SleepTimerDefaults
        get() =
            SleepTimerDefaults(
                durationMinutes = sleepTimerDefaultMinutes.takeIf { it in 1..1439 } ?: SleepTimerDefaults().durationMinutes,
                finishCurrentSong = sleepTimerDefaultFinishCurrentSong,
                fadeOut = sleepTimerDefaultFadeOut,
            )

    var autoBackupEnabled by preference(AutoBackupEnabledKey, false)
    var autoBackupFrequency by preference(AutoBackupFrequencyKey, AutoBackupFrequency.WEEKLY.name)
    var autoBackupLastSuccessEpochMillis by preference(AutoBackupLastSuccessEpochKey, 0L)

    var artistNameAliasesJson by preference(ArtistNameAliasesJsonKey, "{}")
    var playbackClientStatsJson by preference(PlaybackClientStatsJsonKey, "{}")
    var playbackClientStatsLaunches by preference(PlaybackClientStatsLaunchesKey, 0)
    val artistNameAliases: Map<String, String> by derivedStateOf { ArtistNameAliases.deserialize(artistNameAliasesJson) }

    var tokenLoginWarningDismissed by preference(TokenLoginWarningDismissedKey, false)
    var supportPromptDismissed by preference(SupportPromptDismissedKey, false)
    var supportPromptLaunches by preference(SupportPromptLaunchesKey, 0)
    var supportPromptLaunchThreshold by preference(SupportPromptLaunchThresholdKey, 0)
    var visitorData by preference("")
    var dataSyncId by preference("")

    // Brand-account page id, valid only while delegatedSessionDataSyncId equals dataSyncId; blank for a personal account.
    var delegatedSessionId by preference(DelegatedSessionIdKey, "")
    var delegatedSessionDataSyncId by preference(DelegatedSessionDataSyncIdKey, "")
    var innerTubeAuthUser by preference("0")

    // "<session fingerprint>:<MusicMembership>". Read it through InnerTube.SessionSnapshot.musicMembership().
    var musicMembership by preference(MusicMembershipKey, "")
    var accountName by preference("")
    var accountEmail by preference("")
    var accountChannelHandle by preference("")
    var accountThumbnail by preference("")
    var spotifySession by preference("")

    private var storedAppLanguage by preference(AppLanguageKey, "SYSTEM")
    var appLanguage: String
        get() = canonicalAppLanguageTag(storedAppLanguage)
        set(value) {
            storedAppLanguage = canonicalAppLanguageTag(value)
        }
    var contentLanguage by preference("SYSTEM")
    var contentCountry by preference("SYSTEM")
    var lastResolvedContentCountry by preference("")
    var lastResolvedContentLanguage by preference("")
    var hideExplicit by preference(false)
    var explicitOnly by preference(ExplicitOnlyKey, false)
    var hideVideoSongs by preference(false)
    var hideNonMusicalVideos by preference(HideNonMusicalVideosKey, false)
    var hidePodcasts by preference(false)
    var hidePlaylistRecommendations by preference(HidePlaylistRecommendationsKey, false)
    var hideShortSongs by preference(HideShortSongsKey, false)
    var minimumSongDurationSeconds by preference(MinimumSongDurationSecondsKey, 30)
    var blockAiSlopArtists by preference(BlockAiSlopArtistsKey, true)
    var skipSoundProofArtists by preference(SkipSoundProofArtistsKey, false)
    var aiSlopBlocklistCache by blobPreference(AiSlopBlocklistCacheKey)
    var aiSlopBlocklistUpdatedAt by preference(AiSlopBlocklistUpdatedAtKey, 0L)
    var knownUploadIdsJson by preference(KnownUploadIdsJsonKey, "")
    var hasNewUploads by preference(HasNewUploadsKey, false)

    var materialYouEnabled by preference(true)
    var dynamicTheme by preference(true)
    var themeMode by preference(ThemeMode.PURE_BLACK)
    var autoPureBlack by preference(AutoPureBlackKey, false)
    var selectedThemeColor by preference(0L)
    var themePaletteStyle by preference(ThemePaletteStyle.DYNAMIC)
    var matugenTheme by preference(MatugenThemeKey, false)

    var appFont by preference(FontOption.SYSTEM)
    var androidCustomFontFile by preference(AndroidCustomFontFileKey, "")
    var androidCustomFontName by preference(AndroidCustomFontNameKey, "")
    var androidActiveFontId by preference(AndroidActiveFontIdKey, "")
    var iosCustomFontFile by preference(IosCustomFontFileKey, "")
    var iosCustomFontName by preference(IosCustomFontNameKey, "")
    var iosCustomFontRevision by preference(IosCustomFontRevisionKey, 0L)
    var animatedGradient by preference(true)
    var appIcon by preference(AppIconKey, "ORIGINAL")
    internal val hasSavedAppIcon: Boolean
        get() = settings.hasKey(AppIconKey)

    var enableHapticFeedback by preference(EnableHapticFeedbackKey, true)

    var appLayout by preference(AppLayout.EXPRESS)
    var showMiniplayer by preference(false)
    var videoViewerVisible by preference(VideoViewerVisibleKey, false)
    var playVideosInMiniPlayer by preference(PlayVideosInMiniPlayerKey, false)
    var showMiniPlayerPlaylistButton by preference(ShowMiniPlayerPlaylistButtonKey, true)
    var showMiniPlayerLikeButton by preference(ShowMiniPlayerLikeButtonKey, true)
    var showMiniPlayerSubscribeButton by preference(ShowMiniPlayerSubscribeButtonKey, false)
    var showExpressiveMiniPlayerPreviousButton by preference(ShowExpressiveMiniPlayerPreviousButtonKey, true)
    var showExpressiveMiniPlayerPlayPauseButton by preference(ShowExpressiveMiniPlayerPlayPauseButtonKey, true)
    var showExpressiveMiniPlayerNextButton by preference(ShowExpressiveMiniPlayerNextButtonKey, true)
    var showExpressiveMiniPlayerPlaylistButton by preference(ShowExpressiveMiniPlayerPlaylistButtonKey, false)
    var showExpressiveMiniPlayerSubscribeButton by preference(ShowExpressiveMiniPlayerSubscribeButtonKey, false)
    var showExpressiveMiniPlayerLikeButton by preference(ShowExpressiveMiniPlayerLikeButtonKey, false)
    var showExpressiveMiniPlayerProgress by preference(ShowExpressiveMiniPlayerProgressKey, false)
    var expressiveMiniPlayerArtworkPlayback by preference(ExpressiveMiniPlayerArtworkPlaybackKey, false)
    var expressiveMiniPlayerCookieArtwork by preference(ExpressiveMiniPlayerCookieArtworkKey, true)
    var expressiveMiniPlayerShapeMotion by preference(ExpressiveMiniPlayerShapeMotionKey, true)

    var miniplayerFocusMode by preference(false)
    var pinMiniplayerOnHyprland by preference(PinMiniplayerOnHyprlandKey, false)
    var miniPlayerBackgroundStyle by preference("DEFAULT")
    var playerThumbnailStyle by preference(PlayerThumbnailStyle.COMPACT)
    var castEnabled by preference(CastEnabledKey, true)
    var castVolumeStep by preference(CastVolumeStepKey, 5)
    var showPlayerCastButton by preference(ShowPlayerCastButtonKey, true)
    var showPlayerCollapseButton by preference(ShowPlayerCollapseButtonKey, defaultShowPlayerCollapseButton)
    var showPlayerVideoButton by preference(ShowPlayerVideoButtonKey, true)

    val isPlayerCastButtonVisible: Boolean
        get() = (castEnabled || deviceConnectEnabled) && showPlayerCastButton
    var playerBackgroundStyle by preference(PlayerBackgroundStyle.SOLID)
    var sliderStyle by preference(SliderStyle.DEFAULT)
    var sliderTrackThicknessDp by preference(SliderTrackThicknessDpKey, 5f)
    var playbackSpeed by preference(PlaybackSpeedKey, 1f)
    var playbackPitch by preference(PlaybackPitchKey, 1f)
    private var tempoPitchPresetsJson by preference(TempoPitchPresetsJsonKey, "[]")

    val tempoPitchPresets: List<TempoPitchPreset> by derivedStateOf { TempoPitchPreset.decode(tempoPitchPresetsJson) }

    fun saveTempoPitchPreset(
        name: String,
        speed: Float,
        pitch: Float,
    ) {
        val preset = TempoPitchPreset(id = Uuid.random().toString(), name = name.trim(), speed = speed, pitch = pitch)
        if (!preset.isValid) return
        tempoPitchPresetsJson = Json.encodeToString(tempoPitchPresets + preset)
    }

    fun deleteTempoPitchPreset(id: String) {
        tempoPitchPresetsJson = Json.encodeToString(tempoPitchPresets.filterNot { it.id == id })
    }

    var varispeed by preference(VarispeedKey, false)
    var audioTrackPlaybackParams by preference(AudioTrackPlaybackParamsKey, false)
    var equalizerProfilesJson by preference(EqualizerProfilesJsonKey, "")
    var equalizerCurrentProfileJson by preference(EqualizerCurrentProfileJsonKey, "")
    var equalizerActiveProfileId by preference(EqualizerActiveProfileIdKey, "")
    var equalizerEnabled by preference(EqualizerEnabledKey, false)
    var audioBoostDb by preference(AudioBoostDbKey, 0f)
    var playerType by preference(PlayerType.MODERN)
    var miniPlayerType by preference(MiniPlayerType.EXPRESSIVE)
    var useRoundedRectPlayButton by preference(false)
    var playerActionsAtBottom by preference(PlayerActionsAtBottomKey, false)
    var monochromePlayerControls by preference(MonochromePlayerControlsKey, false)
    var cropAlbumArt by preference(true)
    var swapPlayerControls by preference(false)
    var immersivePlayer by preference(false)
    var isExpanded by preference(false)
    var densityScaleFactor by preference(DensityScaleKey, 1f)
    var androidRefreshRateMode by preference(AndroidRefreshRateModeKey, AndroidRefreshRateMode.SYSTEM)
    var enableLandscapeScaling by preference(EnableLandscapeScalingKey, false)
    var multilineSongTitles by preference(MultilineSongTitlesKey, false)
    var forceBottomNavBar by preference(ForceBottomNavBarKey, false)
    var slimNavBar by preference(SlimNavBarKey, false)
    var floatingNavBar by preference(FloatingNavBarKey, false)
    var floatingTopBar by preference(FloatingTopBarKey, false)
    var floatingSearch by preference(false)
    var voiceSearchEnabled by preference(VoiceSearchEnabledKey, true)

    var playerCanvasEnabled by preference(false)

    var hasCanvasToggle = false

    val isCanvasEnabled: Boolean
        get() = if (hasCanvasToggle) playerCanvasEnabled else enableAnimatedCovers

    val isAnimatedArtworkOrCanvasEnabled: Boolean
        get() = isCanvasEnabled || enableAnimatedCovers

    var audioQuality by preference("HIGH")
    var audioClarityMode by preference(AudioClarityModeKey, AudioClarityMode.UNBEATABLE)
    var losslessMirrorUrlsJson by preference(LosslessMirrorUrlsJsonKey, "")
    var audiophileAutopilotEnabled by preference(AudiophileAutopilotEnabledKey, true)
    var ultraAutopilotConfigured by preference(UltraAutopilotConfiguredKey, false)
    var userCustomizedSongCacheSize by preference(UserCustomizedSongCacheSizeKey, false)
    var losslessIsrcCacheJson by preference(LosslessIsrcCacheJsonKey, "")
    var losslessRegistryCacheJson by preference(LosslessRegistryCacheJsonKey, "")
    var losslessRegistrySyncedAtMs by preference(LosslessRegistrySyncedAtMsKey, 0L)
    var pureDirectMode by preference(PureDirectModeKey, false)
    var studioDspEnabled by preference(StudioDspEnabledKey, false)
    var studioDspPreset by preference(StudioDspPresetKey, StudioDspPreset.REFERENCE_FLAT)
    var routeAudioToSoundBrain by preference(RouteAudioToSoundBrainKey, false)
    var smartAudioAdvisorJson by preference(SmartAudioAdvisorJsonKey, "")
    var crystalClarityOverride by preference(CrystalClarityOverrideKey, "AUTO")
    var crystalIntensity by preference(CrystalIntensityKey, "STUDIO")
    var deviceAudioMemoryJson by preference(DeviceAudioMemoryJsonKey, "")
    var audioNormalization by preference(false)
    var loudnessLevel by preference(LoudnessLevelKey, LoudnessLevel.BALANCED)
    var volume by preference(0.7f)

    /** False until a volume is saved, so Android keeps full volume instead of the desktop default. */
    val hasSavedVolume: Boolean get() = settings.hasKey("volume")
    var previousVolume by preference(0.7f)
    var persistentQueue by preference(true)
    var persistentPlaybackPosition by blobPreference(PersistentPlaybackPositionKey)
    var persistentPlaybackState by blobPreference(PersistentPlaybackStateKey)
    var resumeOnOpenMode by preference(ResumeOnOpenMode.NOTHING)
    var pendingContinuePlayback by preference(PendingContinuePlaybackKey, false)
    var persistentShuffleAcrossQueues by preference(false)
    var useLegacyShuffle by preference(UseLegacyShuffleKey, true)
    var rememberShuffleAndRepeat by preference(true)
    var shuffleEnabled by preference(false)
    var androidAutoTargetPlaylist by preference(AndroidAutoTargetPlaylistKey, "")
    var androidAutoPinnedPlaylistsJson by preference(AndroidAutoPinnedPlaylistsJsonKey, "[]")
    var androidAutoPinnedPlaylistPlaybackMode by preference(
        AndroidAutoPinnedPlaylistPlaybackModeKey,
        AutomotivePinnedPlaylistPlaybackMode.IN_ORDER,
    )
    var androidAutoSongPlaybackMode by preference(
        AndroidAutoSongPlaybackModeKey,
        AutomotiveSongPlaybackMode.QUEUE,
    )
    var androidAutoVoiceSearchNameConflict by preference(
        AndroidAutoVoiceSearchNameConflictKey,
        AutomotiveVoiceSearchNameConflict.PREFER_SONG,
    )
    var carLightsEnabled by preference(CarLightsEnabledKey, false)
    var carLightsAutoConnect by preference(CarLightsAutoConnectKey, true)
    var carLightsDeviceAddress by preference(CarLightsDeviceAddressKey, "")
    var carLightsDeviceName by preference(CarLightsDeviceNameKey, "")
    var carLightsCentralRole by preference(CarLightsCentralRoleKey, CarLightRole.PRIMARY)
    var carLightsDoorsRole by preference(CarLightsDoorsRoleKey, CarLightRole.SECONDARY)
    var carLightsRearRole by preference(CarLightsRearRoleKey, CarLightRole.TERTIARY)
    var carLightsVivid by preference(CarLightsVividKey, true)
    var crossfadeEnabled by preference(false)
    var crossfadeDuration by preference(10f)
    var crossfadeGapless by preference(true)
    private var storedOfflineMode by preference(OfflineModeKey, OfflineMode.OFF)
    var offlineMode: OfflineMode
        get() = storedOfflineMode
        set(value) {
            storedOfflineMode = value
            PlaybackNetworkStateStore.setOfflineMode(value)
        }

    var automixMobileData by preference(AutomixMobileDataKey, false)
    var audioOffloadFailedBuild by preference(AudioOffloadFailedBuildKey, "")
    var sponsorBlockEnabled by preference(SponsorBlockEnabledKey, false)
    var audioOutputDevice by preference(AudioOutputDeviceKey, "")
    var audioOutputDeviceName by preference(AudioOutputDeviceNameKey, "")
    var skipSilence by preference(false)
    var skipSilenceInstant by preference(false)
    var keepPausedOnSongChange by preference(KeepPausedOnSongChangeKey, false)
    var playAlongsideOtherApps by preference(PlayAlongsideOtherAppsKey, false)
    var autoSkipNextOnError by preference(false)
    var seekExtraSeconds by preference(false)
    var seekDurationSeconds by preference(SeekDurationSecondsKey, 10)
    var podcastSeekOnSkip by preference(PodcastSeekOnSkipKey, false)
    var pauseOnMute by preference(PauseOnMuteKey, false)
    var replaceSystemPreviousWithLike by preference(ReplaceSystemPreviousWithLikeKey, false)
    var resumeOnBluetoothConnect by preference(ResumeOnBluetoothConnectKey, false)
    var stopMusicOnTaskClear by preference(true)
    var githubNTransformConfigUrl by preference(
        GitHubNTransformConfigUrlKey,
        DEFAULT_FARADAY_PLAYER_CONFIG_URL,
    )

    var globalLyricsOffsetMs by preference(GlobalLyricsOffsetMsKey, 0)
    var lyricsAnimationStyle by preference("Apple")
    var lyricsTextSize by preference(36f)
    var lyricsLineSpacing by preference(1.3f)
    var lyricsPlusLighter by preference(LyricsPlusLighterKey, true)
    var lyricsNeutralColor by preference(LyricsNeutralColorKey, false)
    var lyricsAlwaysShowBackgroundLines by preference(LyricsAlwaysShowBackgroundLinesKey, false)
    var subtitleTextSize by preference(16f)
    var lyricsClickToSeek by preference(true)
    var showLyricsOnPlayer by preference(ShowLyricsOnPlayerKey, false)
    var activeLyricsAboveArtwork by preference(ActiveLyricsAboveArtworkKey, false)
    var lyricsActiveByRealTiming by preference(LyricsActiveByRealTimingKey, false)
    var lyricsProgressiveBlur by preference(LyricsProgressiveBlurKey, false)

    var lyricsTextPosition by preference("CENTER")
    var activeLyricsTextPosition by preference(ActiveLyricsTextPositionKey, "CENTER")
    var lyricsShareImageStyle by preference(LyricsShareImageStyleKey, "")
    var lyricsAutoScroll by preference(true)
    var lyricsProviderOrder by preference(LyricsProvider.userConfigurable.joinToString(",") { it.name })
    var lyricsEnabledProviders by preference("")
    var lyricsYoutubeCaptionsEnabled by preference(LyricsYoutubeCaptionsEnabledKey, true)
    var lyricsYoutubeMusicEnabled by preference(LyricsYoutubeMusicEnabledKey, true)
    var lyricsSimpMusicEnabled by preference(LyricsSimpMusicEnabledKey, true)
    val orderedLyricsProviders: List<LyricsProvider> by derivedStateOf {
        LyricsProvider.parseUserOrderFromStoredCsv(lyricsProviderOrder)
    }
    val enabledLyricsProviders: Set<LyricsProvider> by derivedStateOf {
        buildSet {
            addAll(LyricsProvider.parseEnabledFromStoredCsv(lyricsEnabledProviders))
            if (lyricsYoutubeCaptionsEnabled) add(LyricsProvider.YOUTUBESUBTITLE)
            if (lyricsYoutubeMusicEnabled) add(LyricsProvider.YOUTUBE)
            if (lyricsSimpMusicEnabled) add(LyricsProvider.SIMPMUSIC)
        }
    }

    // The enabled sources in the user's order, as every automatic lookup must search them.
    val lyricsFetchProviders: List<LyricsProvider> by derivedStateOf {
        orderedLyricsProviders.filter { it in enabledLyricsProviders }
    }

    fun setLyricsProviderEnabled(
        provider: LyricsProvider,
        enabled: Boolean,
    ) {
        when (provider) {
            LyricsProvider.YOUTUBESUBTITLE -> {
                lyricsYoutubeCaptionsEnabled = enabled
            }

            LyricsProvider.YOUTUBE -> {
                lyricsYoutubeMusicEnabled = enabled
            }

            LyricsProvider.SIMPMUSIC -> {
                lyricsSimpMusicEnabled = enabled
            }

            else -> {
                val stored = LyricsProvider.parseEnabledFromStoredCsv(lyricsEnabledProviders)
                val updated = if (enabled) stored + provider else stored - provider
                lyricsEnabledProviders =
                    if (updated.isEmpty()) "NONE" else orderedLyricsProviders.filter { it in updated }.joinToString(",") { it.name }
            }
        }
    }

    var preferWordSyncedLyrics by preference(PreferWordSyncedLyricsKey, true)
    var canvasContentOrder by preference(CanvasContentOrderKey, "YOUTUBE_MUSIC_VIDEO,SPOTIFY_CANVAS,APPLE_MUSIC")
    var canvasEnabledSources by preference(CanvasEnabledSourcesKey, "")
    var lyricsShowTranslations by preference(false)
    var lyricsAiTranslationEnabled by preference(false)
    var lyricsAiProvider by preference("OpenRouter")
    var lyricsAiApiKey by preference("")
    var lyricsOpenRouterOAuthKey by preference(LyricsOpenRouterOAuthKey, "")
    var lyricsOpenRouterOAuthSession by preference(LyricsOpenRouterOAuthSessionKey, "")

    var lyricsAiApiKeys by preference("")

    fun lyricsAiApiKeyFor(provider: String): String =
        lyricsAiApiKeys
            .takeIf(String::isNotBlank)
            ?.let {
                runCatching {
                    Json
                        .parseToJsonElement(it)
                        .jsonObject[provider]
                        ?.jsonPrimitive
                        ?.contentOrNull
                }.getOrNull()
            }
            ?: lyricsAiApiKey.takeIf { provider == lyricsAiProvider && lyricsAiApiKeys.isBlank() }.orEmpty()

    fun setLyricsAiApiKey(
        provider: String,
        key: String,
    ) {
        val current =
            lyricsAiApiKeys
                .takeIf(String::isNotBlank)
                ?.let { runCatching { Json.parseToJsonElement(it).jsonObject.mapValues { (_, v) -> v.jsonPrimitive.content } }.getOrNull() }
                ?: lyricsAiApiKey.takeIf(String::isNotBlank)?.let { mapOf(lyricsAiProvider to it) }.orEmpty()
        lyricsAiApiKeys =
            JsonObject((current + (provider to key)).filterValues(String::isNotBlank).mapValues { JsonPrimitive(it.value) }).toString()
    }

    fun lyricsAiCredentials(provider: String): Pair<String, String> {
        // Settings show the stored URL only for providers with an editable one, so a restored backup must not redirect the others.
        val baseUrl =
            AiProviderPresets
                .find(provider)
                ?.takeUnless { it.editableEndpoint }
                ?.endpoint
                ?.takeIf(String::isNotBlank) ?: lyricsAiBaseUrl
        val oauthKey = lyricsOpenRouterOAuthKey.takeIf { provider == "OpenRouter" && it.isNotBlank() }
        return (oauthKey ?: lyricsAiApiKeyFor(provider)) to baseUrl
    }

    data class LyricsAiConnection(
        val provider: String,
        val apiKey: String,
        val baseUrl: String,
    )

    /** Reads the selected service in one step, so a switch on another thread cannot pair its key with another service's address. */
    fun lyricsAiConnection(): LyricsAiConnection {
        val snapshot = Snapshot.takeSnapshot()
        return try {
            snapshot.enter {
                val provider = lyricsAiProvider
                val (apiKey, baseUrl) = lyricsAiCredentials(provider)
                LyricsAiConnection(provider, apiKey, baseUrl)
            }
        } finally {
            snapshot.dispose()
        }
    }

    /** The selected translation service has everything it needs to answer a request. */
    val hasLyricsAiCredentials: Boolean
        get() =
            when (lyricsAiProvider) {
                "DeepL" -> {
                    lyricsDeepLApiKey.isNotBlank()
                }

                "DeepL (keyless)", "Google Translate" -> {
                    true
                }

                else -> {
                    lyricsAiCredentials(lyricsAiProvider).first.isNotBlank() ||
                        AiProviderPresets.find(lyricsAiProvider)?.keyless == true
                }
            }

    /** Hidden translations look like a broken switch, so turning translation on also shows them. */
    fun turnOnLyricsTranslation() {
        lyricsShowTranslations = true
        lyricsAiTranslationEnabled = true
    }

    fun selectLyricsAiProvider(
        preset: AiProviderPreset,
        model: String = preset.defaultModel,
    ) {
        setLyricsAiApiKey(lyricsAiProvider, lyricsAiApiKeyFor(lyricsAiProvider))
        Snapshot.withMutableSnapshot {
            lyricsAiProvider = preset.id
            if (preset.endpoint.isNotBlank()) lyricsAiBaseUrl = preset.endpoint
        }
        if (!preset.supportsOAuth) lyricsOpenRouterOAuthSession = ""
        lyricsAiModel = model
    }

    var lyricsAiBaseUrl by preference("https://openrouter.ai/api/v1/chat/completions")
    var lyricsAiModel by preference(AiProviderPresets.defaultLyricsModel)

    var lyricsAiTargetLanguage by preference("device")
    var lyricsAiTranslationMode by preference("Literal")
    var lyricsAiActivationMode by preference("Automatic")
    var lyricsAiSystemPrompt by preference("")
    var lyricsDeepLApiKey by preference("")
    var lyricsDeepLFormality by preference("default")
    var lyricsRomanizationEnabled by preference(false)
    var lyricsRomanizeAsMain by preference(false)
    var lyricsShowOriginalLyrics by preference(LyricsShowOriginalLyricsKey, true)
    val isLyricsRomanizationActive: Boolean
        get() = lyricsRomanizationEnabled
    var lyricsSyllableRomanizationEnabled by preference(true)
    var lyricsRomanizeCyrillicByLine by preference(false)
    var lyricsRomanizeLanguages by preference(
        "Japanese:true,Korean:true,Chinese:true,Arabic:true,Hindi:true,Punjabi:true,Thai:true,Russian:true,Ukrainian:true,Serbian:true,Bulgarian:true,Belarusian:true,Kyrgyz:true,Macedonian:true",
    )

    var respectAgentPositioning by preference(true)

    var lyricsHideStatusBarInFullscreen by preference(false)

    var pauseListenHistory by preference(false)
    var pauseSearchHistory by preference(false)
    var hideRecentSearches by preference(HideRecentSearchesKey, false)
    var searchHistory by preference("")
    var recentPlayedSearchSongsJson by preference(RecentPlayedSearchSongsJsonKey, "")
    var historyDuration by preference(30f)
    var historyPlaylistsEnabled by preference(HistoryPlaylistsEnabledKey, false)
    var ytmSync by preference(true)
    var queueYouTubeHistoryWhenOffline by preference(false)
    var queuedYouTubeHistoryJson by preference(QueuedYouTubeHistoryJsonKey, "")
    var downloadQueueJson by preference(DownloadQueueJsonKey, "")
    var defaultOpenTab by preference(DefaultOpenTabKey, "HOME")
    var showBottomNavHome by preference(ShowBottomNavHomeKey, true)
    var showBottomNavSearch by preference(ShowBottomNavSearchKey, true)
    var showBottomNavLibrary by preference(ShowBottomNavLibraryKey, true)
    var speedDialArtworkRefreshTimes by blobPreference(SpeedDialArtworkRefreshTimesKey)
    var speedDialSurprisePinned by preference(SpeedDialSurprisePinnedKey, false)

    var showLikedPlaylist by preference(true)
    var showDownloadedPlaylist by preference(true)
    var showTopPlaylist by preference(true)
    var showUploadedPlaylist by preference(true)
    var showCachedPlaylist by preference(true)

    var songCacheEnabled by preference(true)
    var maxSongCacheSize by preference(2048)
    var maxImageCacheSize by preference(512)
    var audioCacheLocation by preference("INTERNAL")
    var downloadLocation by preference("INTERNAL")
    var customDownloadPath by preference("")
    var autoDownloadOnLike by preference(false)
    var autoDownloadSavedCollections by preference(false)
    var autoDownloadPlaylistAdditions by preference(AutoDownloadPlaylistAdditionsKey, false)
    var keepDownloadedPlaylistsJson by preference(KeepDownloadedPlaylistsJsonKey, "")
    var desktopStoppedDownloadIdsJson by preference(DesktopStoppedDownloadIdsJsonKey, "")
    var androidLastStorageAudit by preference(AndroidLastStorageAuditKey, 0L)
    var androidStorageAuditLocation by preference(AndroidStorageAuditLocationKey, "")
    var androidLastTrackedPlaylistSync by preference(AndroidLastTrackedPlaylistSyncKey, 0L)
    var mixedPlaylistsJson by preference(MixedPlaylistsJsonKey, "")

    var checkForUpdates by preference(true)
    var updateNotifications by preference(true)
    var updateChannel by preference("")

    /** Android only: name of the update install method (SYSTEM, ROOT or SHIZUKU). */
    var updateInstallMethod by preference(UpdateInstallMethodKey, "SYSTEM")
    var autoInstallUpdates by preference(AutoInstallUpdatesKey, false)
    var installedNightlyDigest by preference("")
    var lastUpdateCheckTimestamp by preference(0L)
    var lastUpdateCheckAttemptTimestamp by preference(0L)
    var lastRunAppVersion by preference("")
    var cachedAvailableUpdateJson by preference("")
    var cachedUpdateReleasesJson by preference("")
    var updateCacheSource by preference("")
    var updatePromptVersion by preference("")
    var launchesSinceUpdatePrompt by preference(0)
    var lastNotifiedUpdateVersion by preference("")
    var pendingUpdateReleaseJson by preference("")
    var enableLogging by preference(false)
    var sentryEnabled by preference(SentryEnabledKey, false)
    var blockScreenshots by preference(false)
    var keepScreenOnMode by preference(KeepScreenOnMode.NEVER)
    var enableDiscordIntegration by preference(false)
    var discordRpcShowArtistIcon by preference(true)
    var discordAdvancedMode by preference(false)
    var discordActivityType by preference("2")
    var discordActivityName by preference("")
    var discordStateTemplate by preference("{artist.name}")
    var discordDetailsTemplate by preference("{song.name}")
    var discordAlbumTemplate by preference(DiscordAlbumTemplateKey, "{album.name}")
    var discordButton1Enabled by preference(true)
    var discordButton1Text by preference("Listen on YouTube Music")
    var discordButton1Url by preference("{song.url}")
    var discordButton2Enabled by preference(true)
    var discordButton2Text by preference("Visit AuraWave")
    var discordButton2Url by preference("https://github.com/MetrolistGroup/Metrolist")
    var discordUsername by preference("")
    var discordName by preference("")
    var discordAvatar by preference("")
    var discordPendingAuthSession by preference(DiscordPendingAuthSessionKey, "")
    var discordAccessToken by preference("")
    var discordRefreshToken by preference("")
    var discordExpiresAt by preference(0L)
    var discordDeviceVendorId by preference("")
    var discordClientUuid by preference("")

    var scrobblingEnabled by preference(ScrobblingEnabledKey, true)
    var lastFmUsername by preference("")
    var lastFmSession by preference("")
    var lastFmSessionExpired by preference(false)
    var lastFmEnabled by preference(true)
    var lastFmUseNowPlaying by preference(true)
    var lastFmActivityEnabled by preference(true)
    var lastFmDelayPercent by preference(0.5f)
    var lastFmMinDuration by preference(30)
    var lastFmMaxDelay by preference(180)
    var artistBannerSource by preference("YOUTUBE")
    var artistIconSource by preference("YOUTUBE")
    var artistCustomBannersJson by preference("{}")
    var lastFmArtistCacheJson by preference(LastFmArtistCacheJsonKey, "{}")
    var lastFmPhotoCacheJson by preference(LastFmPhotoCacheJsonKey, "{}")

    var listenBrainzToken by preference("")
    var listenBrainzUsername by preference("")
    var listenBrainzEnabled by preference(false)
    var listenBrainzUseNowPlaying by preference(true)
    var listenBrainzApiUrl by preference(ListenBrainzApiUrlKey, "")
    var sonosphereToken by preference(SonosphereTokenKey, "")
    var sonosphereUsername by preference(SonosphereUsernameKey, "")
    var sonosphereEnabled by preference(SonosphereEnabledKey, false)
    var sonosphereUseNowPlaying by preference(SonosphereUseNowPlayingKey, true)
    var tealAppPassword by preference(TealAppPasswordKey, "")
    var tealHandle by preference(TealHandleKey, "")
    var tealDid by preference(TealDidKey, "")
    var tealPdsUrl by preference(TealPdsUrlKey, "")
    var tealEnabled by preference(TealEnabledKey, false)
    var tealUseNowPlaying by preference(TealUseNowPlayingKey, true)
    var songShareLink by preference(SongShareLinkKey, SongShareLink.YOUTUBE_MUSIC.name)
    var pendingScrobblesJson by preference("[]")
    var corruptPendingScrobblesJson by preference("")
    var systemInDarkTheme by preference(false)
    var listenTogetherEnabled by preference(ListenTogetherEnabledKey, true)
    var listenTogetherDesktopSession by preference("")
    var listenTogetherUsername by preference("")
    var listenTogetherServerUrl by preference(DEFAULT_LISTEN_TOGETHER_SERVER_URL)
    var listenTogetherCustomServers by preference("")
    var listenTogetherServerMetadata by preference(ListenTogetherServerMetadataKey, "{}")
    var listenTogetherAutoApproveJoinRequests by preference(false)
    var listenTogetherAutoApproveSongSuggestions by preference(false)
    var listenTogetherSyncHostVolume by preference(true)
    var listenTogetherBlockedUsers by preference("")

    var deviceConnectEnabled by preference(false)
    var deviceConnectDeviceId by preference("")
    var deviceConnectDeviceName by preference("")
    var deviceConnectPairedDevices by preference("")
    var deviceConnectDefaultDeviceId by preference(DeviceConnectDefaultDeviceIdKey, "")
    var deviceConnectServerPort by preference(DeviceConnectServerPortKey, 0)
    var sendspinCredentials by preference(SendspinCredentialsKey, "")

    var remoteApiEnabled by preference(RemoteApiEnabledKey, false)
    var remoteApiMcpEnabled by preference(RemoteApiMcpEnabledKey, false)
    var remoteApiAllowNetwork by preference(RemoteApiAllowNetworkKey, false)
    var remoteApiPort by preference(RemoteApiPortKey, DEFAULT_REMOTE_API_PORT)
    var remoteApiClients by preference(RemoteApiClientsKey, "")

    var swipeThumbnail by preference(true)
    var swipeSensitivity by preference(73f)
    var swipeToSong by preference(SwipeToSongKey, false)
    var swipeToRemoveSong by preference(SwipeToRemoveSongKey, false)
    var swipeToRemoveFromQueue by preference(SwipeToRemoveFromQueueKey, false)
    var autoLoadMore by preference(true)
    var classicRecommendations by preference(ClassicRecommendationsKey, false)
    val useLocalHomeRecommendations: Boolean
        get() = classicRecommendations || !hasSupportedYouTubeAuthCookie(innerTubeCookie)

    var disableLoadMoreWhenRepeatAll by preference(false)
    var preventDuplicateTracksInQueue by preference(false)
    var addToQueueBeforeUpcoming by preference(AddToQueueBeforeUpcomingKey, true)
    var innerTubeCookie by preference("")
    var isQueueLocked by preference(true)
    var playerConfigRemoteJson by preference("")
    var playerConfigRemoteFetchedAt by preference(0L)
    var playerConfigRemoteSourceUrl by preference(PlayerConfigRemoteSourceUrlKey, "")
    var playerConfigRemoteEtag by preference(PlayerConfigRemoteEtagKey, "")
    var devtoolsUnlocked by preference(DevtoolsUnlockedKey, false)
    var metroEasterEggUnlocked by preference(AuraEasterEggUnlockedKey, false)
    var devtoolsPlaybackClient by preference(DevtoolsPlaybackClientKey, "AUTO")
    var devtoolsBenchmarkClients by preference(DevtoolsBenchmarkClientsKey, "")
    var desktopRenderBackend by preference(DesktopRenderBackendKey, "AUTO")

    /** Disabling Devtools clears playback overrides because playback reads them even while Devtools are hidden. */
    fun setDevtoolsEnabled(enabled: Boolean) {
        devtoolsUnlocked = enabled
        if (!enabled) {
            devtoolsPlaybackClient = "AUTO"
            devtoolsBenchmarkClients = ""
        }
    }

    var playbackClientHealthJson by blobPreference(PlaybackClientHealthJsonKey)

    var enableAnimatedCovers by preference(false)
    var disableAnimatedArtworkOnMobileData by preference(DisableAnimatedArtworkOnMobileDataKey, false)

    fun isAnimatedArtworkAllowedOnNetwork(network: PlaybackNetworkState = PlaybackNetworkStateStore.current): Boolean =
        !disableAnimatedArtworkOnMobileData || !network.isCellular

    var enableAppleMusicArtistImages by preference(AppleMusicArtistImagesKey, false)
    var enableAppleMusicArtistVideos by preference(AppleMusicArtistVideosKey, enableAppleMusicArtistImages)
    var animatedCoverResolution by preference(AnimatedCoverResolutionKey, AnimatedCoverResolution.MEDIUM_720)
    var appleMusicArtistVideoResolution by preference(AppleMusicArtistVideoResolutionKey, AnimatedCoverResolution.MEDIUM_720)
    var animatedCoverCacheJson by preference(AnimatedCoverCacheJsonKey, "{}")
    var appleMusicArtistCacheJson by preference(AppleMusicArtistCacheJsonKey, "{}")
    var animatedArtworkCacheSize by preference(AnimatedArtworkCacheSizeKey, 2048)

    var musicVideoCacheJson by preference(MusicVideoCacheJsonKey, "{}")
    var musicVideoPlaybackEnabled by preference(MusicVideoPlaybackEnabledKey, true)
    var musicVideoQuality by preference(MusicVideoQualityKey, MusicVideoQuality.AUTO)
    var youtubeCanvasQuality by preference(YouTubeCanvasQualityKey, MusicVideoQuality.P480)

    var libraryViewType by preference(LibraryViewType.LIST)
    var libraryFilter by preference(
        null,
        LibraryFilterType.DEFAULT,
        SettingType.INT,
        { name, fallback ->
            val stored = settings.getInt(name, fallback.storedValue)
            val filter = LibraryFilterType.fromStoredValue(stored) ?: fallback
            if (stored == 4) settings.putInt(name, filter.storedValue)
            filter
        },
        { name, value -> settings.putInt(name, value.storedValue) },
    )
    var libraryContentSort by preference(LibraryContentSort.RECENTLY_ADDED)
    var albumFilter by preference(AlbumFilterKey, AlbumFilter.LIKED)
    var artistFilter by preference(ArtistFilterKey, ArtistFilter.LIKED)
    var libraryManualOrder by preference(LibraryManualOrderKey, "")
    var playlistPickerSort by preference(PlaylistPickerSortKey, PlaylistPickerSort.LIBRARY)
    var playlistPickerSortDirection by preference(PlaylistPickerSortDirectionKey, SortDirection.ASCENDING)
    var playlistEditLock by preference(PlaylistEditLockKey, true)
    var playlistSongSort by preference(PlaylistSongSort.ORIGINAL)
    var playlistSongSortDirection by preference(SortDirection.ASCENDING)
    var likedSongSort by preference(LikedSongSortKey, PlaylistSongSort.DATE_ADDED)
    var likedSongSortDirection by preference(LikedSongSortDirectionKey, SortDirection.DESCENDING)
    var cachedCollectionSort by preference(CachedCollectionSortKey, CollectionSort.NEWEST)
    var cachedCollectionSortDirection by preference(CachedCollectionSortDirectionKey, SortDirection.DESCENDING)
    var cachedSongsCustomOrder by preference(CachedSongsCustomOrderKey, "[]")

    fun cachedSongsOrder(): List<String> =
        runCatching { Json.decodeFromString<List<String>>(cachedSongsCustomOrder) }.getOrDefault(emptyList())

    fun setCachedSongsOrder(order: List<String>) {
        cachedSongsCustomOrder = Json.encodeToString(order.distinct())
    }

    /** Resolves the persisted sort option for the cached collection. */
    fun cachedCollectionSorting(): SavedPlaylistCollectionSorting =
        playlistCollectionSorting("special:cached", cachedCollectionSort, cachedCollectionSortDirection)

    var downloadedCollectionSort by preference(DownloadedCollectionSortKey, CollectionSort.NEWEST)
    var downloadedCollectionSortDirection by preference(DownloadedCollectionSortDirectionKey, SortDirection.DESCENDING)
    private var collectionCoversJson by preference(CollectionCoversKey, "{}")
    val collectionCovers: Map<String, String> by derivedStateOf {
        runCatching { Json.decodeFromString<Map<String, String>>(collectionCoversJson) }.getOrDefault(emptyMap())
    }

    fun setCollectionCover(
        type: String,
        path: String?,
    ) {
        require(type.isNotBlank())
        require(path == null || path.isNotBlank())
        collectionCoversJson = Json.encodeToString(if (path == null) collectionCovers - type else collectionCovers + (type to path))
    }

    private var playlistSongSortingsJson by preference(PlaylistSongSortingsKey, "{}")
    private var playlistCollectionSortingsJson by preference(PlaylistCollectionSortingsKey, "{}")
    var visibleAutoPlaylists by preference("liked,downloaded,top,uploaded,cached")
    var likedSongsJson by preference("[]")
    var databaseLikesRecoveryVersion by preference(DatabaseLikesRecoveryVersionKey, 0)
    var likedSongsOrderCustomized by preference(LikedSongsOrderCustomizedKey, false)
    var likedSongsOrderAccount by preference(LikedSongsOrderAccountKey, "")
    var likedSongsCustomOrdersJson by preference(LikedSongsCustomOrdersJsonKey, "{}")
    var likedSongsRecencyJson by preference(LikedSongsRecencyJsonKey, "[]")

    var pendingSongVotesJson by preference(PendingSongVotesJsonKey, "{}")

    var likedSongIds by preference("")
    var dislikedSongIds by preference("")
    var blockedSongIds by preference("")
    var blockedSongsJson by preference("[]")
    var blockedArtistIds by preference("")
    var blockedArtistsJson by preference("[]")
    var lastLibraryRefreshEpoch by preference(LastLibraryRefreshEpochKey, 0L)
    var lastLibraryRefreshAccount by preference(LastLibraryRefreshAccountKey, "")
    var lastRemoteLibraryItemKeysJson by preference(LastRemoteLibraryItemKeysJsonKey, "[]")
    var pendingRemoteLibraryRemovalKeysJson by preference(PendingRemoteLibraryRemovalKeysJsonKey, "[]")
    var deletedPlaylistIdsJson by preference(DeletedPlaylistIdsJsonKey, "[]")
    var libraryGridView by preference(true)
    private var libraryViewsByFilterJson by preference(LibraryViewsByFilterKey, "{}")

    fun libraryGridView(
        filter: LibraryFilterType,
        defaultValue: Boolean = libraryGridView,
    ): Boolean =
        libraryViewsByFilter()[(filter.takeUnless { it == LibraryFilterType.DEFAULT } ?: LibraryFilterType.ALL).name] ?: defaultValue

    fun setLibraryGridView(
        filter: LibraryFilterType,
        grid: Boolean,
    ) {
        val key = filter.takeUnless { it == LibraryFilterType.DEFAULT } ?: LibraryFilterType.ALL
        libraryViewsByFilterJson = Json.encodeToString(libraryViewsByFilter() + (key.name to grid))
    }

    private fun libraryViewsByFilter(): Map<String, Boolean> =
        runCatching { Json.decodeFromString<Map<String, Boolean>>(libraryViewsByFilterJson) }.getOrDefault(emptyMap())

    var gridItemSize by preference(GridItemSizeKey, GridItemSize.BIG)

    /** The year whose Wrapped Home card was dismissed or finished; the card returns next December. */
    var wrappedCardDismissedYear by preference(WrappedCardDismissedYearKey, 0)
    private var storedLibraryGridColumns by preference(LibraryGridColumnsKey, 3)
    var libraryGridColumns: Int
        get() = storedLibraryGridColumns.coerceIn(LibraryGridColumnsRange)
        set(value) {
            storedLibraryGridColumns = value.coerceIn(LibraryGridColumnsRange)
        }
    private var storedLibraryPinchColumns by preference(LibraryPinchColumnsKey, 0)

    var libraryPinchColumns: Int
        get() = storedLibraryPinchColumns.takeIf { it in LibraryGridColumnsRange } ?: 0
        set(value) {
            storedLibraryPinchColumns = value.takeIf { it in LibraryGridColumnsRange } ?: 0
        }
    var librarySortDirection by preference(
        LibrarySortDirectionKey,
        if (libraryContentSort in setOf(LibraryContentSort.RECENTLY_ADDED, LibraryContentSort.LAST_UPDATED)) {
            SortDirection.DESCENDING
        } else {
            SortDirection.ASCENDING
        },
    )
    private var librarySortingByFilterJson by preference(LibrarySortingByFilterKey, "{}")

    fun playlistSongSorting(
        playlistKey: String,
        defaultSort: PlaylistSongSort,
        defaultDirection: SortDirection,
    ): SavedPlaylistSongSorting =
        if (playlistKey.startsWith("playlist:") || playlistKey.startsWith("local:")) {
            SavedPlaylistSongSorting(playlistSongSort, playlistSongSortDirection)
        } else {
            playlistSongSortings()[playlistKey] ?: SavedPlaylistSongSorting(defaultSort, defaultDirection)
        }

    fun setPlaylistSongSorting(
        playlistKey: String,
        sorting: SavedPlaylistSongSorting,
    ) {
        if (playlistKey.startsWith("playlist:") || playlistKey.startsWith("local:")) {
            playlistSongSort = sorting.sort
            playlistSongSortDirection = sorting.direction
        } else {
            playlistSongSortingsJson = Json.encodeToString(playlistSongSortings() + (playlistKey to sorting))
        }
    }

    fun playlistCollectionSorting(
        playlistKey: String,
        defaultSort: CollectionSort,
        defaultDirection: SortDirection,
    ): SavedPlaylistCollectionSorting =
        playlistCollectionSortings()[playlistKey] ?: SavedPlaylistCollectionSorting(defaultSort, defaultDirection)

    fun setPlaylistCollectionSorting(
        playlistKey: String,
        sorting: SavedPlaylistCollectionSorting,
    ) {
        playlistCollectionSortingsJson = Json.encodeToString(playlistCollectionSortings() + (playlistKey to sorting))
    }

    private fun playlistSongSortings(): Map<String, SavedPlaylistSongSorting> =
        runCatching { Json.decodeFromString<Map<String, SavedPlaylistSongSorting>>(playlistSongSortingsJson) }
            .getOrDefault(emptyMap())

    private fun playlistCollectionSortings(): Map<String, SavedPlaylistCollectionSorting> =
        runCatching { Json.decodeFromString<Map<String, SavedPlaylistCollectionSorting>>(playlistCollectionSortingsJson) }
            .getOrDefault(emptyMap())

    fun librarySorting(filter: LibraryFilterType): LibrarySorting =
        librarySortingByFilter()[(filter.takeUnless { it == LibraryFilterType.DEFAULT } ?: LibraryFilterType.ALL).name]
            ?: LibrarySorting(libraryContentSort, librarySortDirection)

    fun setLibrarySorting(
        filter: LibraryFilterType,
        sorting: LibrarySorting,
    ) {
        val key = filter.takeUnless { it == LibraryFilterType.DEFAULT } ?: LibraryFilterType.ALL
        librarySortingByFilterJson = Json.encodeToString(librarySortingByFilter() + (key.name to sorting))
    }

    private fun librarySortingByFilter(): Map<String, LibrarySorting> =
        runCatching { Json.decodeFromString<Map<String, LibrarySorting>>(librarySortingByFilterJson) }
            .getOrDefault(emptyMap())

    var hiddenLibraryUndoHintShown by preference(HiddenLibraryUndoHintShownKey, false)
    var hiddenHomeUndoHintShown by preference(HiddenHomeUndoHintShownKey, false)
    var blockedArtistsUndoHintShown by preference(BlockedArtistsUndoHintShownKey, false)
    var blockedSongsUndoHintShown by preference(BlockedSongsUndoHintShownKey, false)
    var blockedUsersUndoHintShown by preference(BlockedUsersUndoHintShownKey, false)

    var hiddenLibraryPlaylistsJson by preference("[]")
    var hiddenHomeItemsJson by preference(HiddenHomeItemsJsonKey, "[]")

    var showOnlySelectedHomeSections by preference(ShowOnlySelectedHomeSectionsKey, false)
    var homeSectionVisibility by preference("")
    var lastHomePageJson by blobPreference("lastHomePageJson")

    var enableSystemWindowFrame by preference(false)
    var minimizeToTrayOnClose by preference(defaultMinimizeToTrayOnClose())
    var desktopTrayToggleOnClick by preference(true)
    var showTaskbarProgress by preference(ShowTaskbarProgressKey, false)
    var waylandDefaultFrameApplied by preference(false)
    var disableWaylandScaleFix by preference(false)
    var macDefaultFrameApplied by preference(false)
    var desktopOnboardingComplete by preference(false)
    var desktopOnboardingInitialized by preference(false)
    var desktopPendingOnboardingSentryConsent by preference("")
    var iosOnboardingComplete by preference(IosOnboardingCompleteKey, false)
    var sidebarNavItems by preference(
        listOf(
            NavItem(NavigationId.HOME),
            NavItem(NavigationId.LIBRARY),
            NavItem(NavigationId.HISTORY),
            NavItem(NavigationId.STATISTICS),
            NavItem(NavigationId.LISTEN_TOGETHER),
        ).joinToString(",") { "${it.id}:${it.visible}" },
    )
    var desktopQueuePaneWidth by preference(DesktopQueuePaneWidthKey, 360f)
    var desktopLyricsPaneWidth by preference(DesktopLyricsPaneWidthKey, 360f)
    var desktopWindowPosition by preference(DesktopWindowPositionKey, "")
    var desktopWindowPlacement by preference(DesktopWindowPlacementKey, "")
    var savedWidth by preference(1080)
    var savedHeight by preference(720)

    // Read these non-reactive payloads on demand to avoid retaining a second copy in Compose state.
    private fun blobPreference(key: String): ReadWriteProperty<Settings, String> {
        settingTypes[key] = SettingType.STRING
        return object : ReadWriteProperty<Settings, String> {
            override fun getValue(
                thisRef: Settings,
                property: KProperty<*>,
            ): String = settings.getString(key, "")

            override fun setValue(
                thisRef: Settings,
                property: KProperty<*>,
                value: String,
            ) {
                settings.putString(key, value)
            }
        }
    }

    private fun preference(defaultValue: String) = preference(null, defaultValue)

    private fun preference(
        key: String?,
        defaultValue: String,
    ) = preference(key, defaultValue, SettingType.STRING, settings::get, settings::set)

    private fun preference(defaultValue: Boolean) = preference(null, defaultValue)

    private fun preference(
        key: String?,
        defaultValue: Boolean,
    ) = preference(key, defaultValue, SettingType.BOOLEAN, settings::get, settings::set)

    private fun preference(defaultValue: Int) = preference(null, defaultValue)

    private fun preference(
        key: String?,
        defaultValue: Int,
    ) = preference(key, defaultValue, SettingType.INT, settings::get, settings::set)

    private fun preference(defaultValue: Long) = preference(null, defaultValue)

    private fun preference(
        key: String?,
        defaultValue: Long,
    ) = preference(key, defaultValue, SettingType.LONG, settings::get, settings::set)

    private fun preference(defaultValue: Float) = preference(null, defaultValue)

    private fun preference(
        key: String?,
        defaultValue: Float,
    ) = preference(key, defaultValue, SettingType.FLOAT, settings::get, settings::set)

    private inline fun <reified E : Enum<E>> preference(defaultValue: E) = preference(null, defaultValue)

    private inline fun <reified E : Enum<E>> preference(
        key: String?,
        defaultValue: E,
    ) = preference(
        key,
        defaultValue,
        SettingType.INT,
        { name, fallback -> enumEntries<E>().getOrElse(settings.getInt(name, fallback.ordinal)) { fallback } },
        { name, value -> settings.putInt(name, value.ordinal) },
    )

    @Suppress("UNCHECKED_CAST")
    fun <T> defaultValue(property: KProperty0<T>): T = preferenceDefaults.getValue(property.name) as T

    private fun <T> preference(
        key: String?,
        defaultValue: T,
        type: SettingType,
        getter: (String, T) -> T,
        setter: (String, T) -> Unit,
    ) = PropertyDelegateProvider<Settings, Preference<T>> { _, property ->
        val name = key ?: property.name
        settingTypes[name] = type
        preferenceDefaults[property.name] = defaultValue
        Preference(name, defaultValue, getter, setter).also {
            preferenceRefreshers[name] = it::refresh
        }
    }

    // Adapted from https://github.com/zt64/tau/blob/main/core/src/main/kotlin/dev/zt64/tau/domain/manager/base/BasePreferencesManager.kt
    // Copyright 2025 zt and contributors, SPDX-License-Identifier: GPL-3.0-only
    private class Preference<T>(
        private val key: String,
        private val defaultValue: T,
        private val getter: (String, T) -> T,
        private val setter: (String, T) -> Unit,
    ) {
        private val lock = SynchronizedObject()

        private var value by mutableStateOf(
            lazy(LazyThreadSafetyMode.NONE) { getter(key, defaultValue) },
            object : SnapshotMutationPolicy<Lazy<T>> {
                override fun equivalent(
                    a: Lazy<T>,
                    b: Lazy<T>,
                ): Boolean = a === b || (a.isInitialized() && b.isInitialized() && a.value == b.value)
            },
        )

        fun refresh() {
            synchronized(lock) {
                if (value.isInitialized()) {
                    val restored = getter(key, defaultValue)
                    if (value.value != restored) value = lazyOf(restored)
                }
            }
        }

        operator fun getValue(
            thisRef: Settings,
            property: KProperty<*>,
        ): T = synchronized(lock) { value.value }

        operator fun setValue(
            thisRef: Settings,
            property: KProperty<*>,
            value: T,
        ) {
            synchronized(lock) {
                if (this.value.value == value) return
                setter(key, value)
                this.value = lazyOf(value)
            }
        }
    }

    fun exportBackupSettings(): PortableSettings = exportSettings(backupExcludedKeys)

    fun flush() {
        (settings as? FlushableSettings)?.flush()
    }

    private fun exportSettings(excludedKeys: Set<String>): PortableSettings =
        PortableSettings(
            entries =
                settings.keys
                    .asSequence()
                    .filterNot { it in excludedKeys }
                    .mapNotNull { key ->
                        val type = settingTypes[key] ?: return@mapNotNull null
                        val value =
                            when (type) {
                                SettingType.STRING -> settings.getStringOrNull(key)
                                SettingType.BOOLEAN -> settings.getBooleanOrNull(key)?.toString()
                                SettingType.INT -> settings.getIntOrNull(key)?.toString()
                                SettingType.LONG -> settings.getLongOrNull(key)?.toString()
                                SettingType.FLOAT -> settings.getFloatOrNull(key)?.toString()
                            }
                        value?.let { PortableSetting(key, type, it) }
                    }.sortedBy(PortableSetting::key)
                    .toList(),
        )

    fun importBackupSettings(backup: PortableSettings) {
        validatePortableSettings(backup)
        val normalized =
            backup.copy(entries = backup.entries.map { it.copy(value = normalizeLegacyStringSetting(it.key, it.value)) })
        importSettings(normalized, backupExcludedKeys, backupCredentialKeys + ArtistNameAliasesJsonKey)
    }

    fun restoreBackupSettingsSnapshot(snapshot: PortableSettings) {
        validatePortableSettings(snapshot)
        val snapshotKeys = snapshot.entries.mapTo(mutableSetOf(), PortableSetting::key)
        val removedKeys = settings.keys.filterTo(mutableSetOf()) { it in settingTypes && it !in backupExcludedKeys && it !in snapshotKeys }
        importSettings(snapshot, backupExcludedKeys, removedKeys)
    }

    private fun importSettings(
        backup: PortableSettings,
        excludedKeys: Set<String>,
        removedKeys: Set<String>,
    ) {
        val supported = backup.entries.filter(::isSupported).associateBy { it.key }
        val entries = supported.filterKeys { it !in excludedKeys && it !in convertedPortableSettingTypes }.toMutableMap()
        if ("keepScreenOnMode" !in entries) {
            supported["keepScreenOn"]?.let { legacy ->
                val mode = if (legacy.value.toBooleanStrict()) KeepScreenOnMode.PLAYER_AND_LYRICS else KeepScreenOnMode.NEVER
                entries["keepScreenOnMode"] = PortableSetting("keepScreenOnMode", SettingType.INT, mode.ordinal.toString())
            }
        }
        if (ResumeOnOpenModeKey !in entries) {
            supported[PromptContinuePlaybackKey]?.let { legacy ->
                val mode = if (legacy.value.toBooleanStrict()) ResumeOnOpenMode.ASK else ResumeOnOpenMode.NOTHING
                entries[ResumeOnOpenModeKey] = PortableSetting(ResumeOnOpenModeKey, SettingType.INT, mode.ordinal.toString())
            }
        }
        val legacyCanvasLimit = supported[CanvasCacheSizeKey]?.value?.toInt()
        val legacyCoverLimit = supported[AnimatedCoverCacheSizeKey]?.value?.toInt()
        if (AnimatedArtworkCacheSizeKey !in supported && (legacyCanvasLimit != null || legacyCoverLimit != null)) {
            entries[AnimatedArtworkCacheSizeKey] =
                PortableSetting(
                    AnimatedArtworkCacheSizeKey,
                    SettingType.INT,
                    combinedAnimatedArtworkCacheLimit(legacyCanvasLimit, legacyCoverLimit).toString(),
                )
        }
        if (supported["pureBlack"]?.value == "true") {
            entries["themeMode"] = PortableSetting("themeMode", SettingType.INT, ThemeMode.PURE_BLACK.ordinal.toString())
        }
        settings.applyBatch(entries.values.toList(), removedKeys)
        flush()
        preferenceRefreshers.values.forEach { it() }
    }

    internal fun applyStringBatch(values: Map<String, String>) {
        settings.applyBatch(values.map { (key, value) -> PortableSetting(key, SettingType.STRING, value) }, emptySet())
        values.keys.forEach { preferenceRefreshers[it]?.invoke() }
    }

    var credentialsPending by mutableStateOf((settings as? DeferredSecretMigrationSettings)?.secretRecoveryPending == true)
        private set

    internal fun refreshStoredValues() {
        preferenceRefreshers.values.forEach { it() }
        credentialsPending = (settings as? DeferredSecretMigrationSettings)?.secretRecoveryPending == true
    }

    internal fun checkSecretsSaved() {
        (settings as? DeferredSecretWriteSettings)?.checkSecretsSaved()
    }

    internal fun finishPendingSecretMigrations() {
        migrateInitialSettings()
    }

    // Backups from other versions can hold settings that were since removed or retyped. Skip those instead of failing the restore.
    private fun isSupported(entry: PortableSetting): Boolean =
        (settingTypes[entry.key] ?: convertedPortableSettingTypes[entry.key]) == entry.type

    fun validatePortableSettings(backup: PortableSettings) {
        require(backup.formatVersion in 1..PORTABLE_SETTINGS_VERSION) { "Unsupported backup settings version" }
        val entries = backup.entries
        require(entries.map(PortableSetting::key).distinct().size == entries.size) { "Backup contains duplicate settings" }
        entries.filter(::isSupported).forEach { entry ->
            if (entry.key == ArtistNameAliasesJsonKey) ArtistNameAliases.deserialize(entry.value)
            require(entry.isValidValue()) { "Invalid backup setting value for ${entry.key}" }
            if (entry.key == "maxImageCacheSize") {
                require(entry.value.toInt() >= 0) { "Invalid backup setting value for ${entry.key}" }
            }
        }
    }

    fun portableSettingsFromLegacy(values: Map<String, Any>): PortableSettings =
        PortableSettings(
            entries =
                values
                    .toMutableMap()
                    .also { legacy ->
                        if ("keepScreenOnMode" !in legacy) {
                            legacy.remove("keepScreenOn")?.let(::legacyBoolean)?.let { enabled ->
                                val mode = if (enabled) KeepScreenOnMode.PLAYER_AND_LYRICS else KeepScreenOnMode.NEVER
                                legacy["keepScreenOnMode"] = mode.ordinal
                            }
                        }
                        if (ResumeOnOpenModeKey !in legacy) {
                            legacy.remove(PromptContinuePlaybackKey)?.let(::legacyBoolean)?.let { enabled ->
                                legacy[ResumeOnOpenModeKey] = (if (enabled) ResumeOnOpenMode.ASK else ResumeOnOpenMode.NOTHING).ordinal
                            }
                        }
                        val canvasLimit = legacy.remove(CanvasCacheSizeKey)?.toString()?.toIntOrNull()
                        val coverLimit = legacy.remove(AnimatedCoverCacheSizeKey)?.toString()?.toIntOrNull()
                        if (AnimatedArtworkCacheSizeKey !in legacy && (canvasLimit != null || coverLimit != null)) {
                            legacy[AnimatedArtworkCacheSizeKey] = combinedAnimatedArtworkCacheLimit(canvasLimit, coverLimit)
                        }
                        if (legacy.remove("pureBlack")?.let(::legacyBoolean) == true) {
                            legacy["themeMode"] = ThemeMode.PURE_BLACK.name
                        }
                        if (!legacy.containsKey("sliderStyle")) {
                            legacy["squigglySlider"]?.let(::legacyBoolean)?.let { enabled ->
                                legacy["sliderStyle"] = if (enabled) SliderStyle.SQUIGGLY.name else SliderStyle.DEFAULT.name
                            }
                        }
                        if (!legacy.containsKey("playerType")) {
                            legacy["useNewPlayerDesign"]?.let(::legacyBoolean)?.let { enabled ->
                                legacy["playerType"] = if (enabled) PlayerType.MODERN.name else PlayerType.VINTAGE.name
                            }
                        }
                        if (!legacy.containsKey("miniPlayerType")) {
                            legacy["useNewMiniPlayerDesign"]?.let(::legacyBoolean)?.let { enabled ->
                                legacy["miniPlayerType"] = if (enabled) MiniPlayerType.MODERN.name else MiniPlayerType.VINTAGE.name
                            }
                        }
                        if (legacy.remove("pureBlackMiniPlayer")?.let(::legacyBoolean) == true &&
                            legacy["miniPlayerType"]?.toString() == MiniPlayerType.VINTAGE.name
                        ) {
                            legacy["miniPlayerBackgroundStyle"] = "SOLID_BLACK"
                        }
                        val similar = legacy.remove("similarContent")?.let { legacyBoolean(it) }
                        if (similar != null) {
                            val autoLoadMore = legacy["autoLoadMore"]?.let(::legacyBoolean) ?: true
                            legacy["autoLoadMore"] = autoLoadMore && similar
                        }
                        val providerFlags =
                            linkedMapOf(
                                "enableBetterLyrics" to "BETTERLYRICS",
                                "enableLrclib" to "LRCLIB",
                                "enableKugou" to "KUGOU",
                                "enablePaxsenix" to "PAXSENIX",
                            )
                        if (!legacy.containsKey("lyricsEnabledProviders")) {
                            val presentFlags = providerFlags.keys.filter(legacy::containsKey)
                            val flags =
                                presentFlags
                                    .mapNotNull { key ->
                                        legacy[key]?.let {
                                            legacyBoolean(it)?.let { enabled ->
                                                key to
                                                    enabled
                                            }
                                        }
                                    }.toMap()
                            if (flags.isNotEmpty()) {
                                legacy["lyricsEnabledProviders"] =
                                    buildList {
                                        providerFlags.forEach { (key, provider) ->
                                            if (flags[key] != false) add(provider)
                                        }
                                        add("UNISON")
                                    }.joinToString(",")
                            }
                        }
                    }.toList()
                    .sortedWith(compareBy({ legacyAliases[it.first] != null }, { it.first }))
                    .mapNotNull { (sourceKey, rawValue) ->
                        val key = legacyAliases[sourceKey] ?: sourceKey
                        if (key in removedLegacyKeys) return@mapNotNull null
                        val type = settingTypes[key] ?: return@mapNotNull null
                        val value = legacyValue(key, type, rawValue) ?: return@mapNotNull null
                        PortableSetting(key, type, value)
                    }.distinctBy(PortableSetting::key)
                    .sortedBy(PortableSetting::key),
        )

    private val sectionVisibility by derivedStateOf {
        if (homeSectionVisibility.isBlank()) return@derivedStateOf emptyMap<String, Boolean>()
        if (homeSectionVisibility.trimStart().startsWith("{")) {
            runCatching { Json.decodeFromString<Map<String, Boolean>>(homeSectionVisibility) }.getOrDefault(emptyMap())
        } else {
            Regex("(?:^|,)(.*?):(true|false)(?=,|$)")
                .findAll(homeSectionVisibility)
                .associate { it.groupValues[1] to (it.groupValues[2] == "true") }
        }
    }

    fun shouldShowHomeSection(
        sectionKey: String,
        legacyTitle: String = sectionKey,
        legacyKey: String? = null,
    ): Boolean = savedHomeSectionVisibility(sectionKey, legacyTitle, legacyKey) ?: !showOnlySelectedHomeSections

    // Speed Dial draws from other sections. Only an explicit hide should exclude their items.
    internal fun canRecommendFromHomeSection(
        sectionKey: String,
        title: String,
        legacyKey: String?,
    ): Boolean = savedHomeSectionVisibility(sectionKey, title, legacyKey) != false

    private fun savedHomeSectionVisibility(
        sectionKey: String,
        legacyTitle: String,
        legacyKey: String?,
    ): Boolean? {
        val current = sectionVisibility
        current[sectionKey]?.let { return it }
        val legacy = legacyKey?.let(current::get) ?: current[legacyTitle] ?: return null
        homeSectionVisibility = Json.encodeToString(current + (sectionKey to legacy))
        return legacy
    }

    fun toggleHomeSectionVisibility(
        sectionTitle: String,
        visible: Boolean,
    ) {
        homeSectionVisibility = Json.encodeToString(sectionVisibility + (sectionTitle to visible))
    }

    fun getBlockedSongIdSet(): Set<String> =
        blockedSongIds
            .split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()

    fun isSongBlocked(songId: String): Boolean = songId.isNotBlank() && getBlockedSongIdSet().contains(songId)

    fun setSongBlocked(
        songId: String,
        blocked: Boolean,
    ) {
        if (songId.isBlank()) return
        val updated = getBlockedSongIdSet().toMutableSet()
        if (blocked) {
            updated.add(songId)
        } else {
            updated.remove(songId)
        }
        blockedSongIds = updated.joinToString(",")
    }

    fun getCurrentThemeIsDark(): Boolean =
        when (themeMode) {
            ThemeMode.LIGHT -> false
            ThemeMode.DARK, ThemeMode.PURE_BLACK -> true
            ThemeMode.AUTO -> systemInDarkTheme
        }

    fun isPureBlackTheme(darkTheme: Boolean = getCurrentThemeIsDark()): Boolean =
        darkTheme && (themeMode == ThemeMode.PURE_BLACK || (themeMode == ThemeMode.AUTO && autoPureBlack))

    companion object {
        private val backupCredentialKeys =
            secureSettingsKeys -
                setOf(
                    "listenTogetherPairedRoomCode",
                    "deviceConnectPairedDevices",
                    SendspinCredentialsKey,
                    RemoteApiClientsKey,
                    "spotifySession",
                    LyricsOpenRouterOAuthSessionKey,
                    DiscordPendingAuthSessionKey,
                )
        private val nonPortableKeys =
            secureSettingsKeys +
                setOf(
                    "lastFmSessionExpired",
                    SkipSoundProofArtistsKey,
                    "aiSlopBlocklistCache",
                    "aiSlopBlocklistUpdatedAt",
                    SpeedDialArtworkRefreshTimesKey,
                    "customDownloadPath",
                    DownloadQueueJsonKey,
                    AutoDownloadPlaylistAdditionsKey,
                    KeepDownloadedPlaylistsJsonKey,
                    MixedPlaylistsJsonKey,
                    AutomixMobileDataKey,
                    OfflineModeKey,
                    CarLightsDeviceAddressKey,
                    CarLightsDeviceNameKey,
                    AudioOffloadFailedBuildKey,
                    CrystalClarityOverrideKey,
                    CrystalIntensityKey,
                    DeviceAudioMemoryJsonKey,
                    UltraAutopilotConfiguredKey,
                    LosslessIsrcCacheJsonKey,
                    LosslessRegistryCacheJsonKey,
                    LosslessRegistrySyncedAtMsKey,
                    PlayAlongsideOtherAppsKey,
                    RouteAudioToSoundBrainKey,
                    SmartAudioAdvisorJsonKey,
                    "knownUploadIdsJson",
                    "hasNewUploads",
                    "desktopOnboardingComplete",
                    "desktopOnboardingInitialized",
                    "desktopPendingOnboardingSentryConsent",
                    IosOnboardingCompleteKey,
                    SentryEnabledKey,
                    IosCustomFontFileKey,
                    CollectionCoversKey,
                    IosCustomFontNameKey,
                    IosCustomFontRevisionKey,
                    "deviceConnectEnabled",
                    DeviceConnectExperimentalEnabledKey,
                    RemoteApiEnabledKey,
                    RemoteApiMcpEnabledKey,
                    RemoteApiAllowNetworkKey,
                    "deviceConnectDeviceId",
                    "deviceConnectLastUsedDeviceId",
                    "listenTogetherAutoJoinPairedRoom",
                    "cachedAvailableUpdateJson",
                    "cachedUpdateReleasesJson",
                    "pendingUpdateReleaseJson",
                    "installedNightlyDigest",
                    "lastUpdateCheckTime",
                    UpdateInstallMethodKey,
                    AutoInstallUpdatesKey,
                    DevtoolsUnlockedKey,
                    AuraEasterEggUnlockedKey,
                    DevtoolsPlaybackClientKey,
                    DevtoolsBenchmarkClientsKey,
                    DesktopRenderBackendKey,
                    AudioOutputDeviceKey,
                    AudioOutputDeviceNameKey,
                    "playbackClientHealthJson",
                    "appleMusicArtistCacheJson",
                    LastFmArtistCacheJsonKey,
                    LastFmPhotoCacheJsonKey,
                    AutoBackupEnabledKey,
                    AutoBackupFrequencyKey,
                    AutoBackupLastSuccessEpochKey,
                )
        private val backupExcludedKeys = nonPortableKeys - backupCredentialKeys
        private const val PORTABLE_SETTINGS_VERSION = 1
        const val DEFAULT_LISTEN_TOGETHER_SERVER_URL = "wss://metroserverx.meowery.eu/ws"
        const val DEFAULT_FARADAY_PLAYER_CONFIG_URL =
            "https://raw.githubusercontent.com/MetrolistGroup/faraday/master/registry/player_configs.json"

        private val defaultShared by lazy { Settings(defaultMultiplatformSettings()) }
        private var sharedOverride: Settings? = null

        val shared: Settings
            get() = sharedOverride ?: defaultShared

        fun replaceSharedForTest(settings: Settings?) {
            sharedOverride = settings
        }

        fun sharedOverrideForTest(): Settings? = sharedOverride
    }
}

@Serializable
data class PortableSettings(
    val formatVersion: Int = 1,
    val entries: List<PortableSetting>,
)

@Serializable
data class PortableSetting(
    val key: String,
    val type: SettingType,
    val value: String,
)

@Serializable
enum class SettingType { STRING, BOOLEAN, INT, LONG, FLOAT }

// Removed settings that importSettings still converts to their replacements.
private val convertedPortableSettingTypes =
    mapOf(
        CanvasCacheSizeKey to SettingType.INT,
        AnimatedCoverCacheSizeKey to SettingType.INT,
        "keepScreenOn" to SettingType.BOOLEAN,
        PromptContinuePlaybackKey to SettingType.BOOLEAN,
        "pureBlack" to SettingType.BOOLEAN,
    )

private fun PortableSetting.isValidValue(): Boolean =
    when (type) {
        SettingType.STRING -> true
        SettingType.BOOLEAN -> value.toBooleanStrictOrNull() != null
        SettingType.INT -> value.toIntOrNull() != null
        SettingType.LONG -> value.toLongOrNull() != null
        SettingType.FLOAT -> value.toFloatOrNull()?.isFinite() == true
    }

private fun legacyValue(
    key: String,
    type: SettingType,
    value: Any,
): String? =
    when (type) {
        SettingType.BOOLEAN -> legacyBoolean(value)?.toString()
        else -> convertLegacyValue(key, value)?.toString()
    }

private fun legacyBoolean(value: Any): Boolean? = value as? Boolean ?: (value as? String)?.toBooleanStrictOrNull()
