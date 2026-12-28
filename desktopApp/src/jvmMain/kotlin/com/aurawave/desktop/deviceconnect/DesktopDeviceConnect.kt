package com.aurawave.desktop.deviceconnect

import com.aurawave.desktop.state.playback.ListenTogetherState
import com.aurawave.shared.deviceconnect.DeviceConnectDeviceType
import com.aurawave.shared.deviceconnect.DeviceConnectManager

object DesktopDeviceConnect {
    val manager: DeviceConnectManager =
        DeviceConnectManager(localDeviceType = DeviceConnectDeviceType.DESKTOP).also {
            it.remote.transferBlocked = { ListenTogetherState.listenTogetherManager.hasActiveOrPendingRoom }
        }
}
