package com.example.intercom

enum class CallType {
    AUDIO, VIDEO;

    val wireValue: String get() = name.lowercase()
    val includesVideo: Boolean get() = this == VIDEO

    companion object {
        fun fromWire(s: String?): CallType =
            if (s.equals("audio", ignoreCase = true)) AUDIO else VIDEO
    }
}
