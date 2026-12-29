package com.rapidohelper.autoaccept

import java.util.Locale

/**
 * Fast, pre-compiled regex parser tuned to Rapido Captain auto-rickshaw order cards.
 *
 * Handles examples like:
 *   "Auto Boost"
 *   "₹548 + ₹81"   (or split across separate TextViews: "₹548", "+", "₹81" / "+ ₹81")
 *   "0.6 Km"
 *   "D Mart Miyapur - Bollaram Road, Miyapur, ..."
 *   "47.4 Km"
 *   "Shamshabad 2 - Airport - Tukkuguda Bus Stand, ..."
 *   "Accept"
 */
object RapidoParser {

    // Combined fare line: "₹548 + ₹81", "₹1,240+₹95", or "Rs. 85"
    private val COMBINED_FARE_REGEX = Regex(
        """(?:₹|Rs\.?|INR)\s*([\d,]+(?:\.\d+)?)\s*(?:\+\s*(?:₹|Rs\.?|INR)?\s*([\d,]+(?:\.\d+)?))?""",
        RegexOption.IGNORE_CASE
    )

    // Standalone boost line: "+ ₹81" or "+₹81"
    private val BOOST_ONLY_REGEX = Regex(
        """^\+\s*(?:₹|Rs\.?|INR)?\s*([\d,]+(?:\.\d+)?)\s*$""",
        RegexOption.IGNORE_CASE
    )

    // Distance line in Km: "0.6 Km", "47.4 km", "3 kms"
    private val KM_REGEX = Regex(
        """(\d+(?:\.\d+)?)\s*kms?\b""",
        RegexOption.IGNORE_CASE
    )

    // Standalone distance in meters: "600 m", "850 meters" (avoids matching "Miyapur" or "500049")
    private val METERS_ONLY_REGEX = Regex(
        """^\s*(\d{2,4})\s*(?:m|mtr|mtrs|meters?|metres?)\s*$""",
        RegexOption.IGNORE_CASE
    )

    private val WORD_AUTO_BOOST = Regex("""\bauto\s*boost\b""", RegexOption.IGNORE_CASE)
    private val WORD_AUTO = Regex("""\bauto\b""", RegexOption.IGNORE_CASE)
    private val WORD_BIKE = Regex("""\b(bike|moto)\b""", RegexOption.IGNORE_CASE)
    private val WORD_PARCEL = Regex("""\bparcel\b""", RegexOption.IGNORE_CASE)
    private val WORD_CAB = Regex("""\bcab\b""", RegexOption.IGNORE_CASE)
    private val ORDER_HEADER_REGEX = Regex("""^\d+\s*orders?$""", RegexOption.IGNORE_CASE)
    private val NOISE_TOKENS = setOf("accept", "reject", "skip", "decline", "services", "go to", "on", "off", "-", "—", "+")

    fun parse(rawLines: List<String>): ParsedRide {
        val cleaned = ArrayList<String>(rawLines.size)
        for (line in rawLines) {
            val trimmed = line.replace('\u00A0', ' ').trim()
            if (trimmed.isNotEmpty()) {
                cleaned.add(trimmed)
            }
        }

        val serviceKind = detectService(cleaned)
        val (baseFare, boostFare) = extractFare(cleaned)
        val (distances, distanceIndices) = extractDistances(cleaned)

        val pickupKm = distances.getOrNull(0)
        val tripKm = distances.getOrNull(1)

        val pickupIdx = distanceIndices.getOrNull(0)
        val tripIdx = distanceIndices.getOrNull(1)

        val pickupText = if (pickupIdx != null) {
            val end = tripIdx ?: cleaned.size
            collectAddress(cleaned, pickupIdx + 1, end)
        } else {
            ""
        }

        val dropText = if (tripIdx != null) {
            collectAddress(cleaned, tripIdx + 1, cleaned.size)
        } else {
            ""
        }

        return ParsedRide(
            serviceKind = serviceKind,
            baseFare = baseFare,
            boostFare = boostFare,
            pickupKm = pickupKm,
            tripKm = tripKm,
            pickupText = pickupText,
            dropText = dropText,
            rawTexts = cleaned
        )
    }

    private fun detectService(lines: List<String>): ServiceKind {
        // Check short top badge labels first to avoid matching street/address names.
        val badgeCandidates = lines.filter { it.length <= 28 }
        for (line in badgeCandidates) {
            if (WORD_AUTO_BOOST.containsMatchIn(line)) return ServiceKind.AUTO_BOOST
        }
        for (line in badgeCandidates) {
            if (WORD_AUTO.containsMatchIn(line)) return ServiceKind.AUTO
            if (WORD_BIKE.containsMatchIn(line)) return ServiceKind.BIKE
            if (WORD_PARCEL.containsMatchIn(line)) return ServiceKind.PARCEL
            if (WORD_CAB.containsMatchIn(line)) return ServiceKind.CAB
        }
        return ServiceKind.UNKNOWN
    }

    private fun extractFare(lines: List<String>): Pair<Int?, Int> {
        var base: Int? = null
        var boost = 0
        var baseLineIdx = -1

        for (i in lines.indices) {
            val line = lines[i]

            // Standalone boost line like "+ ₹81"
            val boostOnly = BOOST_ONLY_REGEX.matchEntire(line)
            if (boostOnly != null) {
                val b = parseWholeRupees(boostOnly.groupValues[1])
                if (b != null && b > 0) {
                    boost = b
                }
                continue
            }

            // Combined or base fare line like "₹548 + ₹81" or "₹548"
            val fareMatch = COMBINED_FARE_REGEX.find(line)
            if (fareMatch != null) {
                val firstAmount = parseWholeRupees(fareMatch.groupValues[1])
                val secondAmount = fareMatch.groupValues.getOrNull(2)?.let { parseWholeRupees(it) }

                if (firstAmount != null) {
                    if (base == null) {
                        base = firstAmount
                        baseLineIdx = i
                        if (secondAmount != null && secondAmount > 0) {
                            boost = secondAmount
                            break
                        }
                    } else if (boost == 0 && baseLineIdx >= 0 && i - baseLineIdx <= 2) {
                        // Handles split TextViews: ["₹548", "+", "₹81"]
                        val prevLine = if (i > 0) lines[i - 1] else ""
                        if (prevLine == "+" || line.startsWith("+")) {
                            boost = firstAmount
                            break
                        }
                    }
                }
            }
        }

        // Also handle case where "+ ₹81" appeared cleanly on the line after base fare
        if (boost == 0 && baseLineIdx >= 0) {
            for (j in (baseLineIdx + 1)..minOf(baseLineIdx + 2, lines.lastIndex)) {
                val m = BOOST_ONLY_REGEX.matchEntire(lines[j])
                if (m != null) {
                    boost = parseWholeRupees(m.groupValues[1]) ?: 0
                    break
                }
            }
        }

        return Pair(base, boost)
    }

    private fun extractDistances(lines: List<String>): Pair<List<Double>, List<Int>> {
        val values = ArrayList<Double>(2)
        val indices = ArrayList<Int>(2)

        for (i in lines.indices) {
            val line = lines[i]

            // Skip long full-address sentences when collecting card headline distances
            val kmMatch = KM_REGEX.find(line)
            if (kmMatch != null && line.length <= 36) {
                val v = kmMatch.groupValues[1].toDoubleOrNull()
                if (v != null && v in 0.0..500.0) {
                    values.add(v)
                    indices.add(i)
                    if (values.size == 2) break
                    continue
                }
            }

            val mMatch = METERS_ONLY_REGEX.matchEntire(line)
            if (mMatch != null) {
                val meters = mMatch.groupValues[1].toDoubleOrNull()
                if (meters != null && meters in 10.0..9999.0) {
                    values.add(meters / 1000.0)
                    indices.add(i)
                    if (values.size == 2) break
                }
            }
        }

        return Pair(values, indices)
    }

    private fun collectAddress(lines: List<String>, start: Int, endExclusive: Int): String {
        val parts = ArrayList<String>()
        for (i in start until endExclusive.coerceAtMost(lines.size)) {
            val line = lines[i]
            val lower = line.lowercase(Locale.ROOT)
            if (lower in NOISE_TOKENS) continue
            if (ORDER_HEADER_REGEX.matches(line)) continue
            if (COMBINED_FARE_REGEX.containsMatchIn(line) && line.length <= 24) continue
            if (BOOST_ONLY_REGEX.matches(line)) continue
            if (WORD_AUTO_BOOST.matches(line)) continue
            parts.add(line)
        }
        return parts.joinToString(" ").trim()
    }

    private fun parseWholeRupees(raw: String): Int? {
        return raw.replace(",", "").toDoubleOrNull()?.toInt()
    }
}
