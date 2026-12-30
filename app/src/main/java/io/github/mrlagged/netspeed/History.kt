package io.github.mrlagged.netspeed

import android.app.AppOpsManager
import android.app.usage.NetworkStatsManager
import android.content.Context
import android.net.ConnectivityManager
import android.os.Handler
import android.os.Looper
import android.os.Process
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZonedDateTime
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** One snapshot per request, never a second sampler alongside Monitor. */
internal class History(context: Context) {
    private val app = context.applicationContext
    private val ops = app.getSystemService(AppOpsManager::class.java)
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var job: Future<*>? = null
    private var generation = 0L

    data class Snapshot(
        val at: ZonedDateTime,
        val start: LocalDate,
        val renewal: LocalDate,
        val today: Long,
        val cycle: Long,
    )

    fun allowed(): Boolean = try {
        ops?.unsafeCheckOpNoThrow(
            AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), app.packageName,
        ) == AppOpsManager.MODE_ALLOWED
    } catch (_: SecurityException) {
        false
    }

    fun watch(listener: AppOpsManager.OnOpChangedListener) {
        try {
            ops?.startWatchingMode(AppOpsManager.OPSTR_GET_USAGE_STATS, app.packageName, listener)
        } catch (_: SecurityException) {
            // Also check on resume and before delivering each snapshot.
        }
    }

    fun unwatch(listener: AppOpsManager.OnOpChangedListener) {
        ops?.stopWatchingMode(listener)
    }

    fun cancel() {
        generation++
        job?.cancel(true)
        job = null
    }

    fun close() {
        cancel()
        worker.shutdownNow()
    }

    // Main-thread entry points. A binder call may finish despite interruption.
    fun request(day: Int, deliver: (Snapshot?) -> Unit) {
        cancel()
        val token = generation
        job = worker.submit {
            val result = try {
                if (allowed()) read(day, ZonedDateTime.now()) else null
            } catch (_: Exception) {
                // Includes binder failures and access revoked between the two queries.
                null
            }
            main.post {
                if (token == generation) {
                    job = null
                    deliver(result.takeIf { allowed() })
                }
            }
        }
    }

    private fun read(day: Int, now: ZonedDateTime): Snapshot {
        val stats = checkNotNull(app.getSystemService(NetworkStatsManager::class.java))
        val today = now.toLocalDate()
        val month = YearMonth.from(today)
        fun boundary(m: YearMonth) = m.atDay(minOf(day, m.lengthOfMonth()))
        // Derive both boundaries from the configured day, not the clamped date.
        val first = if (today < boundary(month)) month.minusMonths(1) else month
        val start = boundary(first)
        val renewal = boundary(first.plusMonths(1))
        val end = now.toInstant().toEpochMilli()

        @Suppress("DEPRECATION")
        fun mobile(from: LocalDate): Long {
            val begin = from.atStartOfDay(now.zone).toInstant().toEpochMilli()
            if (begin == end) return 0L
            val bucket = checkNotNull(stats.querySummaryForDevice(
                ConnectivityManager.TYPE_MOBILE, null, begin, end,
            ))
            check(bucket.rxBytes >= 0 && bucket.txBytes >= 0)
            return Math.addExact(bucket.rxBytes, bucket.txBytes)
        }

        val daily = mobile(today)
        check(!Thread.currentThread().isInterrupted && allowed())
        val cycle = if (start == today) daily else mobile(start)
        return Snapshot(now, start, renewal, daily, cycle)
    }
}
