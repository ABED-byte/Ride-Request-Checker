package com.rapidohelper.autoaccept

import java.util.Locale

/**
 * Pure deterministic rule evaluator (zero Android dependencies, microseconds runtime).
 */
object FilterEngine {

    fun evaluate(ride: ParsedRide, config: FilterConfig): FilterDecision {
        // 1. Service type filter (protects rickshaw driver from accidentally accepting Bike/Parcel)
        when (config.serviceFilter) {
            ServiceFilterMode.AUTO_BOOST_ONLY -> {
                if (ride.serviceKind != ServiceKind.AUTO_BOOST) {
                    return FilterDecision(
                        false,
                        "Service is ${ride.serviceKind.label} (Auto Boost only)"
                    )
                }
            }
            ServiceFilterMode.AUTO_AND_BOOST -> {
                val allowed = ride.serviceKind == ServiceKind.AUTO ||
                    ride.serviceKind == ServiceKind.AUTO_BOOST ||
                    (ride.serviceKind == ServiceKind.UNKNOWN && !config.requireAllFields)
                if (!allowed) {
                    return FilterDecision(
                        false,
                        "Service is ${ride.serviceKind.label} (Auto only)"
                    )
                }
            }
            ServiceFilterMode.ANY -> Unit
        }

        // 2. Minimum fare
        val effectiveFare = ride.effectiveFare(config.includeBoostInFare)
        if (config.minFare > 0) {
            if (effectiveFare == null) {
                if (config.requireAllFields) {
                    return FilterDecision(false, "Fare not readable (safety skip)")
                }
            } else if (effectiveFare < config.minFare) {
                return FilterDecision(false, "Fare ₹$effectiveFare < min ₹${config.minFare}")
            }
        }

        // 3. Max pickup distance
        if (config.maxPickupKm > 0.0) {
            val pickup = ride.pickupKm
            if (pickup == null) {
                if (config.requireAllFields) {
                    return FilterDecision(false, "Pickup km not readable (safety skip)")
                }
            } else if (pickup > config.maxPickupKm + 0.0001) {
                return FilterDecision(false, "Pickup ${fmt(pickup)} km > max ${fmt(config.maxPickupKm)} km")
            }
        }

        // 4. Min / Max trip distance
        if (config.minTripKm > 0.0) {
            val trip = ride.tripKm
            if (trip == null) {
                if (config.requireAllFields) {
                    return FilterDecision(false, "Trip km not readable (safety skip)")
                }
            } else if (trip < config.minTripKm - 0.0001) {
                return FilterDecision(false, "Trip ${fmt(trip)} km < min ${fmt(config.minTripKm)} km")
            }
        }

        if (config.maxTripKm > 0.0) {
            val trip = ride.tripKm
            if (trip == null) {
                if (config.requireAllFields) {
                    return FilterDecision(false, "Trip km not readable (safety skip)")
                }
            } else if (trip > config.maxTripKm + 0.0001) {
                return FilterDecision(false, "Trip ${fmt(trip)} km > max ${fmt(config.maxTripKm)} km")
            }
        }

        // 5. Minimum ₹/km rate
        val rate = ride.ratePerKm(config.includeBoostInFare, config.includePickupInKm)
        if (config.minPerKm > 0.0) {
            if (rate == null) {
                if (config.requireAllFields) {
                    return FilterDecision(false, "₹/km not computable (safety skip)")
                }
            } else if (rate < config.minPerKm - 0.0001) {
                return FilterDecision(
                    false,
                    "Rate ₹${fmt(rate)}/km < min ₹${fmt(config.minPerKm)}/km"
                )
            }
        }

        // 6. Safety check: if no area keywords, still ensure fare + trip exist when strict mode is ON
        if (config.requireAllFields && (effectiveFare == null || ride.pickupKm == null || ride.tripKm == null)) {
            return FilterDecision(false, "Incomplete card data (waiting for full render)")
        }

        // 7. Blocked area keywords (always checked before preferred)
        if (config.blockedKeywords.isNotEmpty()) {
            val haystack = buildSearchText(ride, config.blockedTarget)
            val hit = config.blockedKeywords.firstOrNull { haystack.contains(it) }
            if (hit != null) {
                return FilterDecision(false, "Blocked area keyword: $hit")
            }
        }

        // 8. Preferred area keywords (if configured, at least one must match)
        if (config.preferredKeywords.isNotEmpty()) {
            val haystack = buildSearchText(ride, config.preferredTarget)
            if (haystack.isBlank() && config.requireAllFields) {
                return FilterDecision(false, "Area text not readable (safety skip)")
            }
            val matched = config.preferredKeywords.firstOrNull { haystack.contains(it) }
            if (matched == null) {
                val scopeLabel = if (config.preferredTarget == AreaMatchTarget.DROP) "drop" else "pickup/drop"
                return FilterDecision(false, "No preferred keyword in $scopeLabel")
            }
        }

        val summaryParts = ArrayList<String>(3)
        if (effectiveFare != null) summaryParts.add("₹$effectiveFare")
        if (rate != null) summaryParts.add("₹${fmt(rate)}/km")
        if (ride.pickupKm != null) summaryParts.add("P:${fmt(ride.pickupKm)}km")
        val details = if (summaryParts.isNotEmpty()) summaryParts.joinToString(" · ") else "Matched"
        return FilterDecision(true, details)
    }

    private fun buildSearchText(ride: ParsedRide, target: AreaMatchTarget): String {
        val raw = when (target) {
            AreaMatchTarget.DROP -> ride.dropText
            AreaMatchTarget.BOTH -> "${ride.pickupText} ${ride.dropText}"
        }
        return raw.lowercase(Locale.ROOT)
    }

    private fun fmt(v: Double): String = String.format(Locale.US, "%.1f", v)
}
