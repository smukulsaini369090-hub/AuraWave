package com.aurawave.shared.api

class PlaylistNotFoundException(
    val playlistId: String,
) : Exception()
