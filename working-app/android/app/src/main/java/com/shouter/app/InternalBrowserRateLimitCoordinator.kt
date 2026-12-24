package com.shouter.app

import android.content.Context

/**
 * Persistent coordination for rate limits detected inside the Internal Browser Workspace.
 * External browser integrations never call this coordinator.
 */
internal object InternalBrowserRateLimitCoordinator {
    private const val PREFS = ShouterState.PREFS
    private const val SELECTED_IDS = "internal_browser_rate_limit_selected_ids"
    private const val ALL_SELECTED = "internal_browser_rate_limit_all_selected"
    private const val BLOCKER_IDS = "internal_browser_rate_limit_blocker_ids"
    private const val EXPIRY_PREFIX = "internal_browser_rate_limit_expiry_"
    private const val REFRESH_PREFIX = "internal_browser_rate_limit_refresh_"
    private const val REFRESH_VERIFY_DELAY_MS = 5_000L
    private val lock = Any()

    data class BlockerState(val profileId: String, val expiresAt: Long, val refreshRequestedAt: Long)

    fun parseRetryMinutes(text: String): Int? {
        val normalized = text.lowercase()
        val isNotice = normalized.contains("quick check to keep chatgpt reliable") ||
            (normalized.contains("try again in") && normalized.contains("minute")) ||
            (normalized.contains("rate limit") && normalized.contains("try again"))
        if (!isNotice) return null
        val match = Regex("""(\d+)\s*(?:minutes?|mins?)""", RegexOption.IGNORE_CASE).find(text)
        return match?.groupValues?.getOrNull(1)?.toIntOrNull()?.coerceIn(1, 24 * 60) ?: 1
    }

    fun cooldownDurationMs(retryMinutes: Int): Long =
        (retryMinutes.coerceAtLeast(1) + 1L) * 60_000L

    fun selectedIds(context: Context): Set<String> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val current = BrowserProfileRepository.profiles(context).mapTo(linkedSetOf()) { it.id }
        if (!prefs.contains(SELECTED_IDS) || prefs.getBoolean(ALL_SELECTED, true)) return current
        return prefs.getString(SELECTED_IDS, "").orEmpty()
            .split(',')
            .filter(String::isNotBlank)
            .filterTo(linkedSetOf()) { it in current }
    }

    fun setSelectedIds(context: Context, ids: Set<String>) {
        val current = BrowserProfileRepository.profiles(context).mapTo(hashSetOf()) { it.id }
        val selected = ids.filter { it in current }.distinct().toSet()
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(SELECTED_IDS, selected.joinToString(","))
            .putBoolean(ALL_SELECTED, current.isNotEmpty() && selected.containsAll(current))
            .commit()
    }

    fun isSelected(context: Context, profileId: String): Boolean =
        profileId in selectedIds(context)

    fun blockers(context: Context): List<BlockerState> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val storedIds = prefs.getStringSet(BLOCKER_IDS, emptySet()).orEmpty()
        val selected = selectedIds(context)
        val ids = storedIds.filter { it in selected }
        val removed = storedIds - ids.toSet()
        if (removed.isNotEmpty()) {
            synchronized(lock) {
                val current = prefs.getStringSet(BLOCKER_IDS, emptySet()).orEmpty().toMutableSet()
                current.removeAll(removed)
                val editor = prefs.edit().putStringSet(BLOCKER_IDS, current)
                removed.forEach { id ->
                    editor.remove(EXPIRY_PREFIX + id).remove(REFRESH_PREFIX + id)
                }
                editor.commit()
            }
        }
        return ids.map { id ->
            BlockerState(
                id,
                prefs.getLong(EXPIRY_PREFIX + id, 0L),
                prefs.getLong(REFRESH_PREFIX + id, 0L)
            )
        }
    }

    fun observeRestriction(context: Context, profileId: String, minutes: Int): BlockerState? {
        if (!isSelected(context, profileId)) return null
        synchronized(lock) {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val ids = prefs.getStringSet(BLOCKER_IDS, emptySet()).orEmpty().toMutableSet()
            val now = System.currentTimeMillis()
            val expiryKey = EXPIRY_PREFIX + profileId
            val refreshKey = REFRESH_PREFIX + profileId
            val expiry = prefs.getLong(expiryKey, 0L)
            val refreshAt = prefs.getLong(refreshKey, 0L)
            if (profileId !in ids || (refreshAt > 0L && now - refreshAt >= REFRESH_VERIFY_DELAY_MS)) {
                ids.add(profileId)
                val nextExpiry = now + cooldownDurationMs(minutes)
                prefs.edit()
                    .putStringSet(BLOCKER_IDS, ids)
                    .putLong(expiryKey, nextExpiry)
                    .putLong(refreshKey, 0L)
                    .commit()
                return BlockerState(profileId, nextExpiry, 0L)
            }
            return BlockerState(profileId, expiry, refreshAt)
        }
    }

    fun requestRefreshIfDue(context: Context, profileId: String): Boolean {
        synchronized(lock) {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val ids = prefs.getStringSet(BLOCKER_IDS, emptySet()).orEmpty()
            val now = System.currentTimeMillis()
            val expiry = prefs.getLong(EXPIRY_PREFIX + profileId, 0L)
            val refreshAt = prefs.getLong(REFRESH_PREFIX + profileId, 0L)
            if (profileId !in ids || expiry == 0L || now < expiry || refreshAt != 0L) return false
            return prefs.edit().putLong(REFRESH_PREFIX + profileId, now).commit()
        }
    }

    fun refreshVerificationElapsed(context: Context, profileId: String): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val refreshAt = prefs.getLong(REFRESH_PREFIX + profileId, 0L)
        return refreshAt > 0L && System.currentTimeMillis() - refreshAt >= REFRESH_VERIFY_DELAY_MS
    }

    fun clearRecoveredBlocker(context: Context, profileId: String) {
        synchronized(lock) {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val ids = prefs.getStringSet(BLOCKER_IDS, emptySet()).orEmpty().toMutableSet()
            if (profileId !in ids) return
            ids.remove(profileId)
            prefs.edit()
                .putStringSet(BLOCKER_IDS, ids)
                .remove(EXPIRY_PREFIX + profileId)
                .remove(REFRESH_PREFIX + profileId)
                .commit()
        }
    }

    fun shouldPause(context: Context, profileId: String): Boolean {
        if (!isSelected(context, profileId)) return false
        return blockers(context).isNotEmpty()
    }

    fun remainingMs(context: Context): Long =
        blockers(context).filter { it.refreshRequestedAt == 0L }
            .minOfOrNull { (it.expiresAt - System.currentTimeMillis()).coerceAtLeast(0L) } ?: 0L
}
