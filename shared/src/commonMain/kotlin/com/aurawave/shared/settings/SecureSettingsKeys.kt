package com.aurawave.shared.settings

import com.aurawave.shared.constants.DelegatedSessionDataSyncIdKey
import com.aurawave.shared.constants.DelegatedSessionIdKey
import com.aurawave.shared.constants.DiscordPendingAuthSessionKey
import com.aurawave.shared.constants.LyricsOpenRouterOAuthKey
import com.aurawave.shared.constants.LyricsOpenRouterOAuthSessionKey
import com.aurawave.shared.constants.RemoteApiClientsKey
import com.aurawave.shared.constants.SendspinCredentialsKey
import com.aurawave.shared.constants.SonosphereTokenKey
import com.aurawave.shared.constants.TealAppPasswordKey

internal val secureSettingsKeys =
    setOf(
        DiscordPendingAuthSessionKey,
        "innerTubeCookie",
        "visitorData",
        "dataSyncId",
        DelegatedSessionIdKey,
        DelegatedSessionDataSyncIdKey,
        "innerTubeAuthUser",
        "lastFmSession",
        "listenBrainzToken",
        SonosphereTokenKey,
        TealAppPasswordKey,
        "lyricsAiApiKey",
        "lyricsAiApiKeys",
        LyricsOpenRouterOAuthKey,
        LyricsOpenRouterOAuthSessionKey,
        "lyricsDeepLApiKey",
        "accountName",
        "accountEmail",
        "accountChannelHandle",
        "accountThumbnail",
        "discordAccessToken",
        "discordRefreshToken",
        "listenTogetherDesktopSession",
        "listenTogetherServerUrl",
        "listenTogetherCustomServers",
        "listenTogetherServerMetadata",
        "deviceConnectPairedDevices",
        RemoteApiClientsKey,
        "listenTogetherPairedRoomCode",
        "spotifySession",
        SendspinCredentialsKey,
    )
