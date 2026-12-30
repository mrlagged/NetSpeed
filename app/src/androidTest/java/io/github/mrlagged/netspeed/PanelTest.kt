package io.github.mrlagged.netspeed

import android.app.AppOpsManager
import android.content.Context
import android.os.Process
import android.text.format.Formatter
import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.mrlagged.netspeed.databinding.ActivityMainBinding
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PanelTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun MainActivity.dashboard() =
        ActivityMainBinding.bind(requireViewById<View>(R.id.dashboard))

    @Test
    fun panelWorksWithoutUsageAccess() {
        val ops = context.getSystemService(AppOpsManager::class.java)!!
        val mode = ops.unsafeCheckOpNoThrow(
            AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName,
        )
        assumeFalse("Acesso ao uso já concedido", mode == AppOpsManager.MODE_ALLOWED)

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val ui = activity.dashboard()
                assertEquals(activity.getString(R.string.access_info), ui.historyNote.text.toString())
                assertEquals(activity.getString(R.string.access_action), ui.query.text.toString())
                assertTrue(ui.query.isEnabled)
                assertEquals(View.GONE, ui.manageAccess.visibility)
                assertEquals(View.GONE, ui.meter.visibility)
                val empty = activity.getString(R.string.empty_value)
                assertEquals(empty, ui.today.text.toString())
                assertEquals(empty, ui.cycle.text.toString())
                assertTrue(ui.toggle.isEnabled)
                assertTrue(ui.settings.performClick())
                assertEquals(View.VISIBLE, ui.editor.root.visibility)
            }
        }
    }

    @Test
    fun invalidDayDoesNotSaveAndValidSettingsSurviveRecreation() {
        val prefs = context.getSharedPreferences("netspeed_settings", Context.MODE_PRIVATE)
        val original = prefs.all.toMap()
        val expected = Settings(
            total = true, downloadOnly = true, bits = true, mode = 2, hideZero = true,
            cycleDay = 31, limitBytes = 12_500_000_000L,
        )
        try {
            assertTrue(prefs.edit().clear().commit())
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    val ui = activity.dashboard()
                    assertEquals(View.GONE, ui.editor.root.visibility)
                    assertTrue(ui.settings.performClick())
                    with(ui.editor) {
                        day.setText("32")
                        limitGb.setText("12,5")
                        assertTrue(save.performClick())
                        assertEquals(activity.getString(R.string.bad_day), day.error?.toString())
                        assertNull(limitGb.error)
                        assertEquals(View.VISIBLE, root.visibility)
                        assertTrue(prefs.all.isEmpty())

                        day.setText("31")
                        networkChoice.setSelection(1)
                        unitChoice.setSelection(1)
                        modeChoice.setSelection(2)
                        downloadOnly.isChecked = true
                        hideZero.isChecked = true
                        assertTrue(save.performClick())
                        assertNull(day.error)
                        assertNull(limitGb.error)
                        assertEquals(View.GONE, root.visibility)
                    }
                    assertEquals(expected, Settings.load(activity))
                }

                scenario.recreate()
                scenario.onActivity { activity ->
                    val ui = activity.dashboard()
                    assertEquals(expected, Settings.load(activity))
                    assertEquals(View.GONE, ui.editor.root.visibility)
                    val network = activity.getString(R.string.all_networks)
                    assertEquals(activity.getString(R.string.speed_download, network), ui.speedLabel.text.toString())
                    assertEquals(activity.getString(R.string.renewal_day, 31), ui.period.text.toString())
                    val amount = Formatter.formatFileSize(activity, expected.limitBytes)
                    assertEquals(activity.getString(R.string.limit_amount, amount), ui.quota.text.toString())
                    assertTrue(ui.settings.performClick())
                    with(ui.editor) {
                        assertEquals(View.VISIBLE, root.visibility)
                        assertEquals("31", day.text.toString())
                        assertEquals("12,5", limitGb.text.toString())
                        assertEquals(1, networkChoice.selectedItemPosition)
                        assertEquals(1, unitChoice.selectedItemPosition)
                        assertEquals(2, modeChoice.selectedItemPosition)
                        assertTrue(downloadOnly.isChecked)
                        assertTrue(hideZero.isChecked)
                    }
                }
            }
        } finally {
            // Restaurar também chaves não reconhecidas e a ausência de valores padrão.
            val restore = prefs.edit().clear()
            for ((key, value) in original) {
                when (value) {
                    is Boolean -> restore.putBoolean(key, value)
                    is Int -> restore.putInt(key, value)
                    is Long -> restore.putLong(key, value)
                    is Float -> restore.putFloat(key, value)
                    is String -> restore.putString(key, value)
                    is Set<*> -> restore.putStringSet(key, value.filterIsInstance<String>().toSet())
                }
            }
            assertTrue(restore.commit())
            assertEquals(original, prefs.all)
        }
    }
}
