package com.soundbrain.app.bridge;

import android.os.SharedMemory;

interface ISoundBrainBridge {
    SharedMemory openSession(int sampleRate, int channelCount);
    void setPlaying(boolean playing);
    void flush(long epoch);
    void updateMetadata(String title, String artist, String artworkUri, long durationMs);
    void closeSession();
    boolean isReady();
    void setAudioMode(int modeId);
    int getActiveAudioMode();
    float[] readTelemetrySnapshot();
    void updatePlaybackContext(int deviceClassId, float volumeFraction, int trackEpoch);
}
