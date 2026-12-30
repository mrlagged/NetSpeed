package io.github.mrlagged.netspeed

import android.app.*
import android.content.Intent
import android.graphics.*
import android.graphics.drawable.Icon
import android.os.IBinder

internal const val CHANNEL = "speed"
private const val ID = 40

class SpeedService : Service() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }
    private var previous: String? = null
    private var lastLabel: String? = null
    private var lastIcon: Icon? = null
    private val builder by lazy {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, SpeedService::class.java)
            .setAction("stop"), PendingIntent.FLAG_IMMUTABLE)
        Notification.Builder(this, CHANNEL)
            .setContentIntent(open).setShowWhen(false).setOngoing(true).setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE).setVisibility(Notification.VISIBILITY_PRIVATE)
            .addAction(Notification.Action.Builder(null as Icon?, "Parar", stop).build())
            .apply { if (android.os.Build.VERSION.SDK_INT >= 31)
                setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE) }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop" || !Monitor.canNotify(this)) {
            stopSelf()
        } else if (previous == null) {
            try {
                startForeground(ID, builder.setSmallIcon(R.drawable.ic_stat)
                    .setContentTitle("NetSpeed").setContentText("Iniciando…").build())
                Monitor.connect(this)
            } catch (_: SecurityException) { stopSelf() }
        }
        return START_NOT_STICKY
    }

    internal fun display(frame: Frame, label: String?, total: Boolean) {
        val title = frame.speed + if (total) " • Todas as redes" else " • Dados móveis"
        val text = if (frame.speed == "—") frame.status else "↓ ${frame.down}    ↑ ${frame.up}"
        val key = "$title|$text|$label"
        if (key == previous) return
        if (lastIcon == null || lastLabel != label) {
            lastIcon = if (label == null) Icon.createWithResource(this, R.drawable.ic_stat) else numeric(label)
            lastLabel = label
        }
        val notification = builder.setSmallIcon(lastIcon!!).setContentTitle(title).setContentText(text).build()
        try {
            getSystemService(NotificationManager::class.java)!!.notify(ID, notification)
            previous = key
        } catch (_: SecurityException) { stopSelf() }
    }

    private fun numeric(label: String): Icon {
        // Each notification owns an immutable snapshot, never redraw a submitted icon in place.
        val bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        fun line(s: String, size: Float, y: Float) {
            paint.textSize = size
            paint.textScaleX = 1f
            paint.textScaleX = minOf(1f, 92f / paint.measureText(s))
            canvas.drawText(s, 48f, y, paint)
        }
        line(label.substringBefore('\n'), 62f, 49f)
        line(label.substringAfter('\n'), 35f, 85f)
        return Icon.createWithBitmap(bitmap)
    }

    override fun onDestroy() {
        Monitor.disconnect(this)
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}
