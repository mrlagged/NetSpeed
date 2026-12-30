package io.github.mrlagged.netspeed

import android.Manifest
import android.app.Activity
import android.app.AppOpsManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings as AndroidSettings
import android.text.format.Formatter
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import io.github.mrlagged.netspeed.databinding.ActivityMainBinding
import java.math.BigDecimal
import java.time.format.DateTimeFormatter

class MainActivity : Activity() {
    private lateinit var ui: ActivityMainBinding
    private lateinit var prefs: Settings
    private lateinit var history: History
    private lateinit var panel: Panel
    private var running = false
    private var started = false
    private var access: Boolean? = null
    private var requested = false
    private var snapshot: History.Snapshot? = null

    // Keep the panel-only session across rotation without retaining the old Activity.
    private class Panel : (Frame) -> Unit {
        var render: ((Frame) -> Unit)? = null
        override fun invoke(frame: Frame) { render?.invoke(frame) }
    }

    private val accessListener = AppOpsManager.OnOpChangedListener { _, _ ->
        runOnUiThread { if (started) checkAccess() }
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase)
        prefs = Settings.load(newBase)
        val night = when (prefs.theme) {
            1 -> Configuration.UI_MODE_NIGHT_NO
            2 -> Configuration.UI_MODE_NIGHT_YES
            else -> return
        }
        applyOverrideConfiguration(Configuration().apply { uiMode = night })
    }

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        panel = lastNonConfigurationInstance as? Panel ?: Panel()
        history = History(this)
        requested = savedInstanceState?.getBoolean("requested") == true
        ui = ActivityMainBinding.inflate(layoutInflater)
        prepareWindow()
        setContentView(ui.root)
        ui.meter.isSaveEnabled = false
        ui.toggle.setOnClickListener { toggleMonitor() }
        ui.notificationLink.setOnClickListener { openNotifications() }
        ui.manageAccess.setOnClickListener { openUsageAccess() }
        ui.query.setOnClickListener { checkAccess(refresh = true) }
        setupEditor()
        showEditor(savedInstanceState?.getBoolean("editing") == true)
        showSpeedLabel()
    }

    @Suppress("DEPRECATION")
    private fun prepareWindow() {
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            ui.root.setOnApplyWindowInsetsListener { view, insets ->
                val safe = insets.getInsets(WindowInsets.Type.systemBars() or
                    WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
                insets
            }
        } else {
            // API 29: the decor already fits system bars and cutouts.
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        val config = resources.configuration
        if (config.screenWidthDp < 360 * config.fontScale) {
            for (row in listOf(ui.header, ui.rates, ui.amounts)) {
                row.orientation = LinearLayout.VERTICAL
                for (i in 0 until row.childCount) {
                    val child = row.getChildAt(i)
                    val params = child.layoutParams as LinearLayout.LayoutParams
                    params.width = LinearLayout.LayoutParams.MATCH_PARENT
                    params.weight = 0f
                    if (i > 0) params.topMargin = (12 * resources.displayMetrics.density).toInt()
                }
            }
        }
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onRetainNonConfigurationInstance(): Any = panel

    override fun onSaveInstanceState(outState: Bundle) {
        // Android saves the identified inputs, selections, focus and scroll position.
        outState.putBoolean("editing", ui.editor.root.visibility == View.VISIBLE)
        outState.putBoolean("requested", requested)
        super.onSaveInstanceState(outState)
    }

    override fun onStart() {
        super.onStart()
        started = true
        panel.render = ::showFrame
        Monitor.attach(this, panel)
        history.watch(accessListener)
    }

    override fun onResume() {
        super.onResume()
        checkNotifications()
        checkAccess()
    }

    override fun onStop() {
        started = false
        history.unwatch(accessListener)
        history.cancel()
        access = null
        snapshot = null
        panel.render = null
        if (!isChangingConfigurations) Monitor.detach(panel)
        super.onStop()
    }

    override fun onDestroy() {
        history.close()
        super.onDestroy()
    }

    private fun showSpeedLabel() {
        val label = if (prefs.downloadOnly) R.string.speed_download else R.string.speed_both
        val network = if (prefs.total) R.string.all_networks else R.string.mobile
        ui.speedLabel.text = getString(label, getString(network))
    }

    private fun TextView.update(value: String) {
        if (text.toString() != value) text = value
    }

    private fun amount(bytes: Long) = Formatter.formatFileSize(this, bytes)

    private fun showFrame(frame: Frame) {
        ui.status.update(frame.status)
        ui.speed.update(frame.speed)
        ui.down.update(frame.down)
        ui.up.update(frame.up)
        ui.session.update(getString(R.string.session, amount(frame.session)))
        if (running != frame.running) {
            running = frame.running
            ui.toggle.setText(if (running) R.string.stop else R.string.start)
            checkNotifications()
        }
    }

    private fun checkNotifications(failed: Boolean = false) {
        val blocked = !Monitor.canNotify(this)
        if (blocked && running) Monitor.stop(this)
        ui.notificationLink.visibility = if (blocked) View.VISIBLE else View.GONE
        ui.notificationNote.visibility = if (blocked || failed) View.VISIBLE else View.GONE
        if (blocked || failed) {
            ui.notificationNote.setText(if (blocked) R.string.notification_blocked else R.string.start_error)
        }
    }

    private fun toggleMonitor() {
        when {
            running -> Monitor.stop(this)
            Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED -> {
                val permission = Manifest.permission.POST_NOTIFICATIONS
                if (getPreferences(MODE_PRIVATE).getBoolean("asked", false) &&
                    !shouldShowRequestPermissionRationale(permission)) {
                    openNotifications()
                } else {
                    getPreferences(MODE_PRIVATE).edit().putBoolean("asked", true).apply()
                    requestPermissions(arrayOf(permission), NOTIFICATIONS)
                }
            }
            !Monitor.canNotify(this) -> openNotifications()
            else -> checkNotifications(failed = !Monitor.start(this))
        }
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (code != NOTIFICATIONS) return
        val granted = results.firstOrNull() == PackageManager.PERMISSION_GRANTED
        // Only the permission result of an explicit start may continue that action.
        checkNotifications(failed = granted && !running && !Monitor.start(this))
    }

    private fun openNotifications() {
        val channel = getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() == true &&
            !Monitor.canNotify(this)
        val action = if (channel) AndroidSettings.ACTION_CHANNEL_NOTIFICATION_SETTINGS
            else AndroidSettings.ACTION_APP_NOTIFICATION_SETTINGS
        openSettings(Intent(action).apply {
            putExtra(AndroidSettings.EXTRA_APP_PACKAGE, packageName)
            if (channel) putExtra(AndroidSettings.EXTRA_CHANNEL_ID, CHANNEL)
        }, Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
    }

    private fun openUsageAccess() {
        val action = AndroidSettings.ACTION_USAGE_ACCESS_SETTINGS
        openSettings(Intent(action, Uri.parse("package:$packageName")), Intent(action))
    }

    private fun openSettings(target: Intent, fallback: Intent) {
        for (intent in listOf(target, fallback)) {
            try {
                startActivity(intent)
                return
            } catch (_: android.content.ActivityNotFoundException) {
                // Some system images expose only the general settings page.
            } catch (_: SecurityException) {
                // The OEM may restrict a settings activity.
            }
        }
        Toast.makeText(this, R.string.settings_error, Toast.LENGTH_LONG).show()
    }

    private fun checkAccess(refresh: Boolean = false) {
        val allowed = history.allowed()
        if (!refresh && allowed == access) return
        access = allowed
        if (allowed && (refresh || requested)) {
            requested = true
            queryHistory()
        } else {
            history.cancel()
            snapshot = null
            requested = refresh
            showHistory()
            if (refresh) openUsageAccess()
        }
    }

    private fun queryHistory() {
        snapshot = null
        showHistory(loading = true)
        // History performs both NetworkStats queries on its worker and delivers on main.
        history.request(prefs.cycleDay) { result ->
            if (!history.allowed()) {
                checkAccess()
            } else {
                snapshot = result
                showHistory(failed = result == null)
            }
        }
    }

    private fun showHistory(loading: Boolean = false, failed: Boolean = false) {
        val data = snapshot
        val allowed = access == true
        ui.manageAccess.visibility = if (allowed) View.VISIBLE else View.GONE
        ui.query.isEnabled = !loading
        ui.query.setText(when {
            !allowed -> R.string.access_action
            failed -> R.string.retry
            data != null -> R.string.refresh
            else -> R.string.query
        })
        ui.historyNote.text = when {
            !allowed -> getString(R.string.access_info)
            loading -> getString(R.string.loading)
            failed -> getString(R.string.usage_error)
            data == null -> getString(R.string.usage_ready)
            else -> getString(R.string.queried_at, data.at.format(DateTimeFormatter.ofPattern("HH:mm")))
        }
        val empty = getString(R.string.empty_value)
        ui.today.text = data?.let { amount(it.today) } ?: empty
        ui.cycle.text = data?.let { amount(it.cycle) } ?: empty
        ui.period.text = if (data == null) getString(R.string.renewal_day, prefs.cycleDay) else {
            val date = DateTimeFormatter.ofPattern("dd/MM/yyyy")
            getString(R.string.period, data.start.format(date), data.renewal.format(date))
        }
        showQuota(data?.cycle)
    }

    private fun showQuota(used: Long?) {
        val limit = prefs.limitBytes
        val reached = limit > 0 && used != null && used >= limit
        val color = getColor(if (reached) R.color.warning else R.color.accent)
        ui.quota.setTextColor(color)
        ui.quota.text = when {
            limit == 0L -> getString(R.string.no_limit)
            used == null -> getString(R.string.limit_amount, amount(limit))
            used < limit -> getString(R.string.remaining, amount(limit - used), amount(limit))
            used > limit -> getString(R.string.excess, amount(limit), amount(used - limit))
            else -> getString(R.string.limit_reached, amount(limit))
        }
        if (used != null && limit > 0) {
            ui.meter.progressTintList = android.content.res.ColorStateList.valueOf(color)
            ui.meter.progress = (used.coerceAtMost(limit).toDouble() / limit * ui.meter.max).toInt()
            ui.meter.visibility = View.VISIBLE
        } else {
            ui.meter.progress = 0
            ui.meter.visibility = View.GONE
        }
    }

    private fun setupEditor() = with(ui.editor) {
        fun Spinner.choices(items: Int) {
            adapter = ArrayAdapter.createFromResource(this@MainActivity, items, R.layout.choice)
        }
        themeChoice.choices(R.array.themes)
        networkChoice.choices(R.array.networks)
        unitChoice.choices(R.array.units)
        modeChoice.choices(R.array.modes)
        ui.settings.setOnClickListener { showEditor(root.visibility != View.VISIBLE) }
        cancel.setOnClickListener { showEditor(false) }
        save.setOnClickListener { saveEditor() }
    }

    private fun showEditor(open: Boolean): Unit = with(ui.editor) {
        ui.settings.setText(if (open) R.string.collapse_settings else R.string.settings)
        if (open) {
            themeChoice.setSelection(prefs.theme)
            networkChoice.setSelection(if (prefs.total) 1 else 0)
            unitChoice.setSelection(if (prefs.bits) 1 else 0)
            modeChoice.setSelection(prefs.mode)
            downloadOnly.isChecked = prefs.downloadOnly
            hideZero.isChecked = prefs.hideZero
            day.setText(prefs.cycleDay.toString())
            limitGb.setText(if (prefs.limitBytes == 0L) "" else
                BigDecimal.valueOf(prefs.limitBytes, 9).stripTrailingZeros().toPlainString().replace('.', ','))
            day.error = null
            limitGb.error = null
            root.visibility = View.VISIBLE
        } else if (root.visibility == View.VISIBLE) {
            getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(root.windowToken, 0)
            root.visibility = View.GONE
            ui.settings.requestFocus()
            ui.root.scrollTo(0, 0)
        }
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        if (ui.editor.root.visibility == View.VISIBLE) showEditor(false) else super.onBackPressed()
    }

    private fun saveEditor() {
        val form = ui.editor
        val day = form.day.text.toString().toIntOrNull()
        val limit = parseLimit(form.limitGb.text.toString())
        form.day.error = if (day == null || day !in 1..31) getString(R.string.bad_day) else null
        form.limitGb.error = if (limit == null) getString(R.string.bad_limit) else null
        if (day == null || day !in 1..31) {
            form.day.requestFocus()
            return
        }
        if (limit == null) {
            form.limitGb.requestFocus()
            return
        }
        val old = prefs
        prefs = Settings(
            total = form.networkChoice.selectedItemPosition == 1,
            downloadOnly = form.downloadOnly.isChecked,
            bits = form.unitChoice.selectedItemPosition == 1,
            mode = form.modeChoice.selectedItemPosition,
            hideZero = form.hideZero.isChecked,
            theme = form.themeChoice.selectedItemPosition,
            cycleDay = day,
            limitBytes = limit,
        )
        prefs.save(this)
        showEditor(false)
        showSpeedLabel()
        Monitor.configure(this)
        when {
            old.theme != prefs.theme -> recreate()
            old.cycleDay != day && requested && access == true -> queryHistory()
            else -> {
                if (snapshot == null) ui.period.text = getString(R.string.renewal_day, day)
                showQuota(snapshot?.cycle)
            }
        }
    }

    private fun parseLimit(value: String): Long? {
        if (value.isBlank()) return 0L
        if (!value.matches(Regex("""[0-9]+([.,][0-9]+)?"""))) return null
        return try {
            BigDecimal(value.replace(',', '.')).movePointRight(9).longValueExact()
        } catch (_: ArithmeticException) {
            null // Overflow or a fraction of a byte.
        }
    }

    private companion object {
        const val NOTIFICATIONS = 1
    }
}
