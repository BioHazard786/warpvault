package info.warplabs.warpvault

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.OffsetDateTime

/** A secret created on this phone. The share link (with its #key) is kept so it can be copied again. */
data class HistoryRecord(
    val id: String,
    val shareUrl: String,
    val burn: Boolean,
    val createdAt: String,
    val expiresAt: String,
    val deleteToken: String,
    /** View limit: 1 for classic burn, 0 for none (and for records from before view limits). */
    val maxViews: Int = if (burn) 1 else 0,
    val ipLocked: Boolean = false,
)

const val MAX_HISTORY = 50

/** Null when missing or invalid. */
fun parseTime(iso: String): Instant? = runCatching { OffsetDateTime.parse(iso).toInstant() }.getOrNull()

/** Valid, unexpired records from the stored JSON. */
fun parseHistory(raw: String, now: Instant = Instant.now()): List<HistoryRecord> {
    val list = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
    return (0 until list.length()).mapNotNull { i ->
        val j = list.optJSONObject(i) ?: return@mapNotNull null
        HistoryRecord(
            j.optString("id"), j.optString("shareUrl"), j.optBoolean("burn"),
            j.optString("createdAt"), j.optString("expiresAt"), j.optString("deleteToken"),
            j.optInt("maxViews", if (j.optBoolean("burn")) 1 else 0), j.optBoolean("ipLocked"),
        ).takeIf { it.id.isNotEmpty() && it.shareUrl.isNotEmpty() && parseTime(it.expiresAt)?.isAfter(now) != false }
    }
}

fun encodeHistory(list: List<HistoryRecord>): String = JSONArray(
    list.map {
        JSONObject().put("id", it.id).put("shareUrl", it.shareUrl).put("burn", it.burn)
            .put("createdAt", it.createdAt).put("expiresAt", it.expiresAt).put("deleteToken", it.deleteToken)
            .put("maxViews", it.maxViews).put("ipLocked", it.ipLocked)
    }
).toString()
