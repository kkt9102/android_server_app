package dev.phoneserver.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object RetryPolicy {
    fun delay(attempt: Int): Long? = listOf(5000L, 15000L, 60000L).getOrNull(attempt)
    fun shouldResume(enabled: Boolean, wanted: Boolean, installed: Boolean) = enabled && wanted && installed
    fun restartListener(mode: EngineMode, misses: Int, closing: Boolean) =
        mode == EngineMode.PROOT && misses >= 6 && !closing
}

// Only :server accesses these preferences. Never persist shell output or credentials.
class Recovery(private val context: Context) {
    private val prefs = context.getSharedPreferences("uptime", Context.MODE_PRIVATE)
    val enabled get() = prefs.getBoolean("enabled", false)
    val wanted get() = prefs.getBoolean("wanted", false)
    val history get() = prefs.getString("history", "").orEmpty()
    val resume get() = RetryPolicy.shouldResume(enabled, wanted, ServerConfig.load(context) != null)
    fun configure(on: Boolean, running: Boolean) {
        prefs.edit().putBoolean("enabled", on).putBoolean("wanted", on && running).remove("attempt").commit()
    }
    fun want(value: Boolean) {
        prefs.edit().putBoolean("wanted", value && enabled).remove("attempt").commit()
    }
    fun clear() { prefs.edit().clear().commit() }
    fun record(event: String) {
        val time = SimpleDateFormat("MM-dd HH:mm:ss", Locale.KOREA).format(Date())
        prefs.edit().putString("history", ("$time  $event\n" + history).lines().take(20).joinToString("\n")).apply()
        ServerState.log(event)
    }
    fun nextDelay(): Long? {
        val attempt = prefs.getInt("attempt", 0)
        val delay = RetryPolicy.delay(attempt) ?: return null
        prefs.edit().putInt("attempt", attempt + 1).commit()
        return delay
    }
    fun stable() { if (prefs.contains("attempt")) prefs.edit().remove("attempt").apply() }
}

class ResumeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in listOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)) return
        val policy = Recovery(context)
        if (policy.resume) {
            runCatching {
                context.startForegroundService(Intent(context, ServerService::class.java).setAction("RESUME"))
            }.onFailure { policy.record("자동 실행 제한 · 앱에서 서버를 시작하세요") }
        }
    }
}
