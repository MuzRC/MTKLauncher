package com.muzrc.mtklauncher.model

data class AppLimitConfig(
    val packageName: String,
    val sessionLimitMinutes: Int = 0,
    val cooldownMinutes: Int = 0,
    val dailyLimitMinutes: Int = 0,
    val isEntertainmentGroup: Boolean = false
) {
    fun hasAnyLimit(): Boolean {
        return sessionLimitMinutes > 0 || dailyLimitMinutes > 0 || isEntertainmentGroup
    }
}

data class AppUsageRecord(
    val dayKey: String,
    val dailyUsedMs: Long = 0L,
    val sessionUsedMs: Long = 0L,
    val lastUsedWallMs: Long = 0L,
    val cooldownUntilWallMs: Long = 0L
)

data class EntertainmentGroupState(
    val dayKey: String,
    val sessionUsedMs: Long = 0L,
    val lastUsedWallMs: Long = 0L,
    val cooldownUntilWallMs: Long = 0L,
    val cooldownDurationMinutes: Int = 0
)

data class ActiveAppSession(
    val packageName: String,
    val startedElapsedMs: Long,
    val startedWallMs: Long,
    val isPaused: Boolean = false
)

enum class AppBlockReason {
    NONE,
    COOLDOWN,
    DAILY_LIMIT
}

data class AppLimitStatus(
    val packageName: String,
    val config: AppLimitConfig,
    val blockReason: AppBlockReason,
    val dailyUsedMs: Long,
    val dailyRemainingMs: Long,
    val sessionUsedMs: Long,
    val sessionRemainingMs: Long,
    val cooldownRemainingMs: Long,
    val cooldownUntilWallMs: Long
) {
    val isBlocked: Boolean
        get() = blockReason != AppBlockReason.NONE
}
