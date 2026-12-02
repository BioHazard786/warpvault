package info.warplabs.warpvault.ui

import info.warplabs.warpvault.parseTime
import java.time.Duration
import java.time.Instant

private val units = listOf("B", "KB", "MB", "GB", "TB")

fun formatBytes(bytes: Long): String {
    var v = bytes.toDouble()
    var i = 0
    while (v >= 1024 && i < units.lastIndex) { v /= 1024; i++ }
    if (i == 0) return "$bytes B"
    val tenths = (v * 10).toLong()
    val text = if (tenths % 10 == 0L) "${tenths / 10}" else "${tenths / 10}.${tenths % 10}"
    return "$text ${units[i]}"
}

/** "3h 5m left" for an ISO time, "expired" once past, "" when the time is missing or invalid (like the web app). */
fun expiresIn(iso: String, now: Instant = Instant.now()): String {
    val s = Duration.between(now, parseTime(iso) ?: return "").seconds
    return when {
        s <= 0 -> "expired"
        s >= 86400 -> "${s / 86400}d ${s % 86400 / 3600}h left"
        s >= 3600 -> "${s / 3600}h ${s % 3600 / 60}m left"
        s >= 60 -> "${s / 60}m ${s % 60}s left"
        else -> "${s}s left"
    }
}

/** Joins the non-empty parts with " · ". */
fun dotted(vararg parts: String) = parts.filter { it.isNotEmpty() }.joinToString(" · ")

/** "1 line", "2 lines". */
fun plural(n: Int, noun: String) = "$n $noun" + if (n == 1) "" else "s"
