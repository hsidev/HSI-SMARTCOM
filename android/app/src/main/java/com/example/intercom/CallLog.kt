package com.example.intercom

/**
 * In-memory call log. Newest first. Survives configuration changes but
 * not process death — promote to SharedPreferences/Room when persistence matters.
 */
object CallLog {
    enum class Direction { OUTGOING, INCOMING, MISSED }

    data class Entry(
        val peer: String,
        val timestampMs: Long,
        val durationSec: Long,
        val direction: Direction,
    )

    private val entriesMutable = mutableListOf<Entry>()

    val entries: List<Entry> get() = entriesMutable.toList()

    fun add(entry: Entry) {
        entriesMutable.add(0, entry)
        if (entriesMutable.size > 200) {
            entriesMutable.subList(200, entriesMutable.size).clear()
        }
    }

    fun clear() = entriesMutable.clear()
}
