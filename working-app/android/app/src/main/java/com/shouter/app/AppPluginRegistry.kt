package com.shouter.app

import android.content.Context

/** Compile-time bundled app plugins, enabled independently at runtime. */
object AppPluginRegistry {
    data class Descriptor(val id: String, val label: String, val packageName: String)

    val descriptors = listOf(
        Descriptor("gpt_android", "GPT Android", "com.openai.chatgpt"),
        Descriptor("gpt_web", "GPT Web (Chrome)", "com.android.chrome"),
        Descriptor("via_browser", "GPT Web (Via Browser)", "mark.via.gp")
    )

    const val PREF_INTERNAL_MONITORING_ENABLED = "internal_browser_monitoring_enabled"

    private fun preferenceKey(id: String) = "plugin_enabled_$id"

    fun isInternalMonitoringEnabled(context: Context): Boolean =
        context.getSharedPreferences(ShouterState.PREFS, Context.MODE_PRIVATE)
            .getBoolean(PREF_INTERNAL_MONITORING_ENABLED, true)

    fun hasEnabledExternalPlugins(context: Context): Boolean =
        descriptors.any { isEnabled(context, it.id) }

    fun isExternalPackageEnabled(context: Context, packageName: String?): Boolean =
        packageName != null && descriptors.any { descriptor ->
            descriptor.packageName == packageName && isEnabled(context, descriptor.id)
        }

    fun isEnabled(context: Context, id: String): Boolean =
        context.getSharedPreferences(ShouterState.PREFS, Context.MODE_PRIVATE)
            .getBoolean(preferenceKey(id), true)

    fun setEnabled(context: Context, id: String, enabled: Boolean) {
        context.getSharedPreferences(ShouterState.PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(preferenceKey(id), enabled).apply()
    }

    fun profileFor(context: Context, packageName: String): AppProfile? {
        val descriptor = descriptors.firstOrNull { it.packageName == packageName } ?: return null
        if (!isEnabled(context, descriptor.id)) return null
        return when (descriptor.id) {
            "gpt_android" -> GptAndroidProfile()
            "gpt_web" -> GptWebProfile()
            "via_browser" -> ViaBrowserProfile()
            else -> null
        }
    }
}
