package com.rapidohelper.autoaccept

import android.content.Context
import android.content.SharedPreferences

enum class ServiceFilterMode(val code: String) {
    ANY("ANY"),
    AUTO_AND_BOOST("AUTO_AND_BOOST"),
    AUTO_BOOST_ONLY("AUTO_BOOST_ONLY");

    companion object {
        fun fromCode(code: String?): ServiceFilterMode {
            return entries.firstOrNull { it.code == code } ?: ANY
        }
    }
}

enum class AreaMatchTarget(val code: String) {
    DROP("DROP"),
    BOTH("BOTH");

    companion object {
        fun fromCode(code: String?): AreaMatchTarget {
            return entries.firstOrNull { it.code == code } ?: DROP
        }
    }
}

data class FilterConfig(
    val enabled: Boolean = false,
    val dryRunMode: Boolean = false,
    val minFare: Int = 0,
    val includeBoostInFare: Boolean = true,
    val minPerKm: Double = 0.0,
    val includePickupInKm: Boolean = true,
    val maxPickupKm: Double = 0.0,
    val minTripKm: Double = 0.0,
    val maxTripKm: Double = 0.0,
    val serviceFilter: ServiceFilterMode = ServiceFilterMode.AUTO_AND_BOOST,
    val requireAllFields: Boolean = true,
    val preferredKeywordsRaw: String = "",
    val preferredTarget: AreaMatchTarget = AreaMatchTarget.DROP,
    val blockedKeywordsRaw: String = "",
    val blockedTarget: AreaMatchTarget = AreaMatchTarget.DROP,
    val acceptDelayMs: Long = 0L,
    val voiceEnabled: Boolean = true,
    val voiceLanguage: String = "en",
    val debugLogNodes: Boolean = true
) {
    val preferredKeywords: List<String> = parseKeywords(preferredKeywordsRaw)
    val blockedKeywords: List<String> = parseKeywords(blockedKeywordsRaw)

    companion object {
        private fun parseKeywords(raw: String): List<String> {
            return raw.split(',', '\n')
                .map { it.trim().lowercase() }
                .filter { it.isNotEmpty() }
                .distinct()
        }
    }
}

/**
 * In-memory cached SharedPreferences store so AccessibilityService reads filter rules
 * in nanoseconds without touching disk on incoming order events.
 */
object FilterStore {
    const val PREFS_NAME = "rapido_auto_filters"

    private const val K_ENABLED = "enabled"
    private const val K_DRY_RUN = "dry_run"
    private const val K_MIN_FARE = "min_fare"
    private const val K_INCLUDE_BOOST = "include_boost"
    private const val K_MIN_PER_KM = "min_per_km"
    private const val K_INCLUDE_PICKUP_KM = "include_pickup_km"
    private const val K_MAX_PICKUP_KM = "max_pickup_km"
    private const val K_MIN_TRIP_KM = "min_trip_km"
    private const val K_MAX_TRIP_KM = "max_trip_km"
    private const val K_SERVICE_FILTER = "service_filter"
    private const val K_REQUIRE_ALL = "require_all_fields"
    private const val K_PREFERRED = "preferred_keywords"
    private const val K_PREFERRED_TARGET = "preferred_target"
    private const val K_BLOCKED = "blocked_keywords"
    private const val K_BLOCKED_TARGET = "blocked_target"
    private const val K_ACCEPT_DELAY = "accept_delay_ms"
    private const val K_VOICE_ENABLED = "voice_enabled"
    private const val K_VOICE_LANG = "voice_lang"
    private const val K_DEBUG_NODES = "debug_log_nodes"

    @Volatile
    private var cached: FilterConfig? = null

    private val stateListeners = java.util.concurrent.CopyOnWriteArraySet<(FilterConfig) -> Unit>()

    private var prefListener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    fun addStateListener(listener: (FilterConfig) -> Unit) {
        stateListeners.add(listener)
    }

    fun removeStateListener(listener: (FilterConfig) -> Unit) {
        stateListeners.remove(listener)
    }

    private fun notifyListeners(config: FilterConfig) {
        for (l in stateListeners) {
            l.invoke(config)
        }
    }

    fun get(context: Context): FilterConfig {
        val current = cached
        if (current != null) return current
        return synchronized(this) {
            cached ?: readFromPrefs(prefs(context)).also { cached = it }
        }
    }

    fun watch(context: Context) {
        val sp = prefs(context)
        if (prefListener == null) {
            val l = SharedPreferences.OnSharedPreferenceChangeListener { shared, _ ->
                val fresh = readFromPrefs(shared)
                cached = fresh
                notifyListeners(fresh)
            }
            prefListener = l
            sp.registerOnSharedPreferenceChangeListener(l)
        }
        cached = readFromPrefs(sp)
    }

    fun save(context: Context, config: FilterConfig) {
        val sp = prefs(context)
        cached = config
        sp.edit()
            .putBoolean(K_ENABLED, config.enabled)
            .putBoolean(K_DRY_RUN, config.dryRunMode)
            .putInt(K_MIN_FARE, config.minFare.coerceAtLeast(0))
            .putBoolean(K_INCLUDE_BOOST, config.includeBoostInFare)
            .putString(K_MIN_PER_KM, config.minPerKm.coerceAtLeast(0.0).toString())
            .putBoolean(K_INCLUDE_PICKUP_KM, config.includePickupInKm)
            .putString(K_MAX_PICKUP_KM, config.maxPickupKm.coerceAtLeast(0.0).toString())
            .putString(K_MIN_TRIP_KM, config.minTripKm.coerceAtLeast(0.0).toString())
            .putString(K_MAX_TRIP_KM, config.maxTripKm.coerceAtLeast(0.0).toString())
            .putString(K_SERVICE_FILTER, config.serviceFilter.code)
            .putBoolean(K_REQUIRE_ALL, config.requireAllFields)
            .putString(K_PREFERRED, config.preferredKeywordsRaw.trim())
            .putString(K_PREFERRED_TARGET, config.preferredTarget.code)
            .putString(K_BLOCKED, config.blockedKeywordsRaw.trim())
            .putString(K_BLOCKED_TARGET, config.blockedTarget.code)
            .putLong(K_ACCEPT_DELAY, config.acceptDelayMs.coerceIn(0L, 5000L))
            .putBoolean(K_VOICE_ENABLED, config.voiceEnabled)
            .putString(K_VOICE_LANG, if (config.voiceLanguage == "hi") "hi" else "en")
            .putBoolean(K_DEBUG_NODES, config.debugLogNodes)
            .apply()
        notifyListeners(config)
    }

    fun setEnabled(context: Context, enabled: Boolean): FilterConfig {
        val next = get(context).copy(enabled = enabled)
        save(context, next)
        return next
    }

    private fun prefs(context: Context): SharedPreferences {
        return context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    private fun readDouble(sp: SharedPreferences, key: String, fallback: Double): Double {
        return sp.getString(key, null)?.toDoubleOrNull() ?: fallback
    }

    private fun readFromPrefs(sp: SharedPreferences): FilterConfig {
        return FilterConfig(
            enabled = sp.getBoolean(K_ENABLED, false),
            dryRunMode = sp.getBoolean(K_DRY_RUN, false),
            minFare = sp.getInt(K_MIN_FARE, 0),
            includeBoostInFare = sp.getBoolean(K_INCLUDE_BOOST, true),
            minPerKm = readDouble(sp, K_MIN_PER_KM, 0.0),
            includePickupInKm = sp.getBoolean(K_INCLUDE_PICKUP_KM, true),
            maxPickupKm = readDouble(sp, K_MAX_PICKUP_KM, 0.0),
            minTripKm = readDouble(sp, K_MIN_TRIP_KM, 0.0),
            maxTripKm = readDouble(sp, K_MAX_TRIP_KM, 0.0),
            serviceFilter = ServiceFilterMode.fromCode(sp.getString(K_SERVICE_FILTER, null)),
            requireAllFields = sp.getBoolean(K_REQUIRE_ALL, true),
            preferredKeywordsRaw = sp.getString(K_PREFERRED, "") ?: "",
            preferredTarget = AreaMatchTarget.fromCode(sp.getString(K_PREFERRED_TARGET, null)),
            blockedKeywordsRaw = sp.getString(K_BLOCKED, "") ?: "",
            blockedTarget = AreaMatchTarget.fromCode(sp.getString(K_BLOCKED_TARGET, null)),
            acceptDelayMs = sp.getLong(K_ACCEPT_DELAY, 0L).coerceIn(0L, 5000L),
            voiceEnabled = sp.getBoolean(K_VOICE_ENABLED, true),
            voiceLanguage = sp.getString(K_VOICE_LANG, "en") ?: "en",
            debugLogNodes = sp.getBoolean(K_DEBUG_NODES, true)
        )
    }
}
