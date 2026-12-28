package com.aurawave.shared.listentogether.network

import com.aurawave.listentogether.codec.MessageCodec

internal actual fun createListenTogetherMessageCodec(): ListenTogetherMessageCodec = MessageCodec()
