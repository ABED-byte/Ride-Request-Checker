package com.rapidohelper.autoaccept

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

enum class ServiceKind(val label: String) {
    AUTO_BOOST("Auto Boost"),
    AUTO("Auto"),
    BIKE("Bike"),
    PARCEL("Parcel"),
    CAB("Cab"),
    UNKNOWN("Unknown")
}

data class ParsedRide(
    val serviceKind: ServiceKind,
    val baseFare: Int?,
    val boostFare: Int,
    val pickupKm: Double?,
    val tripKm: Double?,
    val pickupText: String,
    val dropText: String,
    val rawTexts: List<String>
) {
    fun effectiveFare(includeBoost: Boolean): Int? {
        val base = baseFare ?: return null
        return if (includeBoost) base + boostFare else base
    }

    fun effectiveKm(includePickup: Boolean): Double? {
        val trip = tripKm ?: return null
        if (!includePickup) return trip
        val pickup = pickupKm ?: return null
        return pickup + trip
    }

    fun ratePerKm(includeBoost: Boolean, includePickup: Boolean): Double? {
        val fare = effectiveFare(includeBoost) ?: return null
        val km = effectiveKm(includePickup) ?: return null
        if (km <= 0.0) return null
        return fare / km
    }

    /** Unique signature used to prevent duplicate taps/logs on the same ticking card. */
    fun signature(): String {
        val dropKey = dropText.trim().lowercase().take(28)
        return "${baseFare ?: -1}|$boostFare|${pickupKm ?: -1.0}|${tripKm ?: -1.0}|$dropKey"
    }

    fun summaryFare(): String {
        val base = baseFare ?: return "Fare ?"
        return if (boostFare > 0) "₹$base + ₹$boostFare (₹${base + boostFare})" else "₹$base"
    }
}

data class FilterDecision(
    val shouldAccept: Boolean,
    val reason: String
)

data class RideLogEntry(
    val timestampMs: Long,
    val status: String, // ACCEPTED, TEST_MATCH, SKIPPED, CLICK_FAILED
    val fareText: String,
    val pickupKm: Double?,
    val tripKm: Double?,
    val ratePerKm: Double?,
    val serviceLabel: String,
    val dropPreview: String,
    val reason: String,
    val reactionMs: Long
)

object RideLogStore {
    private const val PREFS_NAME = "rapido_auto_logs"
    private const val KEY_ENTRIES = "entries_json"
    private const val KEY_LAST_RAW = "last_raw_card"
    private const val MAX_ENTRIES = 80

    @Volatile
    private var listener: (() -> Unit)? = null

    fun setListener(onUpdate: (() -> Unit)?) {
        listener = onUpdate
    }

    @Synchronized
    fun append(context: Context, entry: RideLogEntry) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val existing = try {
            JSONArray(prefs.getString(KEY_ENTRIES, "[]") ?: "[]")
        } catch (_: Exception) {
            JSONArray()
        }

        val obj = JSONObject().apply {
            put("ts", entry.timestampMs)
            put("status", entry.status)
            put("fare", entry.fareText)
            put("pickupKm", entry.pickupKm ?: JSONObject.NULL)
            put("tripKm", entry.tripKm ?: JSONObject.NULL)
            put("rate", entry.ratePerKm ?: JSONObject.NULL)
            put("service", entry.serviceLabel)
            put("drop", entry.dropPreview.take(80))
            put("reason", entry.reason.take(160))
            put("ms", entry.reactionMs)
        }

        val updated = JSONArray()
        updated.put(obj)
        val keepCount = minOf(existing.length(), MAX_ENTRIES - 1)
        for (i in 0 until keepCount) {
            updated.put(existing.get(i))
        }

        prefs.edit().putString(KEY_ENTRIES, updated.toString()).apply()
        listener?.invoke()
    }

    @Synchronized
    fun load(context: Context): List<RideLogEntry> {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val arr = try {
            JSONArray(prefs.getString(KEY_ENTRIES, "[]") ?: "[]")
        } catch (_: Exception) {
            return emptyList()
        }

        val out = ArrayList<RideLogEntry>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out.add(
                RideLogEntry(
                    timestampMs = o.optLong("ts", 0L),
                    status = o.optString("status", "SKIPPED"),
                    fareText = o.optString("fare", "Fare ?"),
                    pickupKm = if (o.isNull("pickupKm")) null else o.optDouble("pickupKm"),
                    tripKm = if (o.isNull("tripKm")) null else o.optDouble("tripKm"),
                    ratePerKm = if (o.isNull("rate")) null else o.optDouble("rate"),
                    serviceLabel = o.optString("service", "Unknown"),
                    dropPreview = o.optString("drop", ""),
                    reason = o.optString("reason", ""),
                    reactionMs = o.optLong("ms", 0L)
                )
            )
        }
        return out
    }

    @Synchronized
    fun clear(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().remove(KEY_ENTRIES).remove(KEY_LAST_RAW).apply()
        listener?.invoke()
    }

    @Synchronized
    fun saveLastRawCard(context: Context, lines: List<String>) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_LAST_RAW, lines.joinToString("\n")).apply()
    }

    @Synchronized
    fun loadLastRawCard(context: Context): String {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_LAST_RAW, "") ?: ""
    }

    @Synchronized
    fun saveDiagnostic(context: Context, message: String) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString("last_diag_msg", message).apply()
        listener?.invoke()
    }

    @Synchronized
    fun loadDiagnostic(context: Context): String {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString("last_diag_msg", "") ?: ""
    }
}
