package com.aurawave.shared.settings

import com.aurawave.shared.model.CollectionSort
import com.aurawave.shared.model.PlaylistSongSort
import com.aurawave.shared.model.SortDirection
import kotlinx.serialization.Serializable

@Serializable
data class SavedPlaylistSongSorting(
    val sort: PlaylistSongSort,
    val direction: SortDirection,
)

@Serializable
data class SavedPlaylistCollectionSorting(
    val sort: CollectionSort,
    val direction: SortDirection,
)
