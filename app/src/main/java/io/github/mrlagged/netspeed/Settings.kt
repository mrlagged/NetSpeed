package io.github.mrlagged.netspeed

import android.content.Context

/** mode: 0 adaptativo, 1 rápido, 2 econômico. theme: 0 sistema, 1 claro, 2 escuro. */
data class Settings(
    val total: Boolean = false,
    val downloadOnly: Boolean = false,
    val bits: Boolean = false,
    val mode: Int = 0,
    val hideZero: Boolean = false,
    val theme: Int = 0,
    val cycleDay: Int = 1,
    val limitBytes: Long = 0L,
) {
    fun save(context: Context) {
        preferences(context).edit()
            .putBoolean("total", total)
            .putBoolean("downloadOnly", downloadOnly)
            .putBoolean("bits", bits)
            .putInt("mode", mode)
            .putBoolean("hideZero", hideZero)
            .putInt("theme", theme)
            .putInt("cycleDay", cycleDay)
            .putLong("limitBytes", limitBytes)
            .apply()
    }

    companion object {
        private fun preferences(context: Context) =
            context.getSharedPreferences("netspeed_settings", Context.MODE_PRIVATE)

        fun load(context: Context): Settings = with(preferences(context)) {
            Settings(
                total = getBoolean("total", false),
                downloadOnly = getBoolean("downloadOnly", false),
                bits = getBoolean("bits", false),
                mode = getInt("mode", 0).takeIf { it in 0..2 } ?: 0,
                hideZero = getBoolean("hideZero", false),
                theme = getInt("theme", 0).takeIf { it in 0..2 } ?: 0,
                cycleDay = getInt("cycleDay", 1).coerceIn(1, 31),
                limitBytes = getLong("limitBytes", 0L).coerceAtLeast(0L),
            )
        }
    }
}
