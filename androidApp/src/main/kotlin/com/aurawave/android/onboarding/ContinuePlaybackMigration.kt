package com.aurawave.android.onboarding

internal inline fun shouldApplyTvContinuePlaybackDefault(
    isTv: () -> Boolean,
    hasLegacyInstallation: Boolean,
    onboardingComplete: Boolean,
    migrationApplied: Boolean,
): Boolean = !hasLegacyInstallation && !onboardingComplete && !migrationApplied && isTv()
