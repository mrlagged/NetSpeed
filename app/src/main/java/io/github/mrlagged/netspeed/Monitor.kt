package io.github.mrlagged.netspeed

import android.app.*
import android.content.*
import android.net.TrafficStats
import android.os.*
import java.util.Locale

data class Frame(val running: Boolean, val speed: String, val down: String, val up: String,
                 val session: Long, val status: String)

// Confined to the main looper. The dashboard and service lease the same sampler.
object Monitor {
    private val main = Handler(Looper.getMainLooper())
    private val views = mutableSetOf<(Frame) -> Unit>()
    private var service: SpeedService? = null
    private lateinit var app: Context
    private lateinit var prefs: Settings
    private var engine: Engine? = null
    private var session = 0L
    private var last: Frame? = null
    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = rebase()
    }

    fun attach(context: Context, listener: (Frame) -> Unit) {
        views.add(listener)
        acquire(context)
        last?.let(listener)
    }

    fun detach(listener: (Frame) -> Unit) {
        views.remove(listener)
        releaseIfIdle()
    }

    fun canNotify(context: Context): Boolean {
        val nm = context.getSystemService(NotificationManager::class.java)!!
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Velocidade",
                NotificationManager.IMPORTANCE_LOW).apply {
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            })
        }
        return nm.areNotificationsEnabled() &&
            (nm.getNotificationChannel(CHANNEL)?.importance ?: 0) >= NotificationManager.IMPORTANCE_LOW
    }

    fun start(context: Context): Boolean {
        if (!canNotify(context)) return false
        return try {
            context.startForegroundService(Intent(context, SpeedService::class.java)) != null
        } catch (_: RuntimeException) { false }
    }

    fun stop(context: Context) { context.stopService(Intent(context, SpeedService::class.java)) }

    internal fun connect(owner: SpeedService) {
        service = owner
        acquire(owner)
        rebase()
    }

    internal fun disconnect(owner: SpeedService) {
        if (service !== owner) return
        service = null
        releaseIfIdle()
        if (views.isNotEmpty()) rebase()
    }

    private fun acquire(context: Context) {
        if (engine != null) return
        app = context.applicationContext
        prefs = Settings.load(app)
        engine = Engine()
        val filter = IntentFilter(Intent.ACTION_SCREEN_OFF).apply { addAction(Intent.ACTION_SCREEN_ON) }
        if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(screen, filter, Context.RECEIVER_NOT_EXPORTED)
        else app.registerReceiver(screen, filter)
        main.post(tick)
    }

    private fun releaseIfIdle() {
        if (views.isNotEmpty() || service != null || engine == null) return
        main.removeCallbacks(tick)
        app.unregisterReceiver(screen)
        engine = null
        session = 0
        last = null
    }

    fun configure(context: Context) {
        if (engine == null) return
        val next = Settings.load(context)
        if (next.total != prefs.total) {
            engine = Engine()
            session = 0
        }
        prefs = next
        rebase()
    }

    private fun rebase() {
        main.removeCallbacks(tick)
        engine?.reset() ?: return
        tick.run()
    }

    private fun publish(frame: Frame, icon: String? = null) {
        if (last == frame) return
        last = frame
        views.toList().forEach { it(frame) }
        service?.display(frame, icon, prefs.total)
    }

    private val tick = object : Runnable {
        override fun run() {
            val core = engine ?: return
            val active = service != null
            if (active && !canNotify(app)) stop(app)
            if (!app.getSystemService(PowerManager::class.java)!!.isInteractive) {
                core.reset()
                publish(Frame(active, "—", "—", "—", session, "Pausado • tela apagada"))
                return
            }
            val rx = if (prefs.total) TrafficStats.getTotalRxBytes() else TrafficStats.getMobileRxBytes()
            val tx = if (prefs.total) TrafficStats.getTotalTxBytes() else TrafficStats.getMobileTxBytes()
            val out = core.sample(rx, tx, SystemClock.elapsedRealtime(), prefs.mode)
            session = out[2]
            if (out[4] == 1L) {
                val rate = if (prefs.downloadOnly) out[0] else out[5]
                val speed = format(rate)
                val icon = if (rate == 0L && prefs.hideZero) null else compact(speed)
                publish(Frame(active, speed, if (prefs.downloadOnly) speed else format(out[0]),
                    format(out[1]), session, if (active) "Monitor ativo" else "Somente no painel"), icon)
            } else {
                publish(Frame(active, "—", "—", "—", session,
                    if (out[4] == 0L) "Medindo…" else "Contadores indisponíveis"))
            }
            if (engine === core) main.postDelayed(this, out[3].coerceIn(1000L, 5000L))
        }
    }

    private fun format(bytes: Long): String {
        val units = Engine.scale(bytes, prefs.bits)
        val mega = !prefs.bits && units >= 100_000
        val symbol = if (prefs.bits) "Mbps" else if (mega) "MB/s" else "kB/s"
        val hundredths = if (mega) (units + 500) / 1000 else units
        return "${hundredths / 100},${(hundredths % 100).toString().padStart(2, '0')} $symbol"
    }

    internal fun compact(speed: String): String {
        val value = speed.substringBefore(' ').replace(',', '.').toDouble()
        val label = when {
            value >= 999.5 -> "999+"
            value >= 9.95 -> String.format(Locale.ROOT, "%.0f", value)
            value > 0 && value < 0.05 -> "<.1"
            value == 0.0 -> "0"
            else -> String.format(Locale.ROOT, "%.1f", value)
        }
        return label + "\n" + speed.substringAfter(' ')
    }
}
