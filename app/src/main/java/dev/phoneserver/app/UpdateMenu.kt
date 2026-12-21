package dev.phoneserver.app

import android.app.AlertDialog
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import android.widget.LinearLayout
import android.widget.Button
import android.widget.TextView
import android.widget.ScrollView
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import java.util.concurrent.Executor

data class UpdateOffer(val message: String, val label: String = "", val open: (() -> Unit)? = null)

object UpdateSafety {
    fun canInstall(connected: Boolean, busy: Boolean, running: Boolean, retry: Boolean, shell: Boolean) =
        connected && !busy && !running && !retry && !shell
}

class UpdateMenu(private val activity: MainActivity, worker: Executor, private val connected: () -> Boolean) {
    private val channel = UpdateChannel(activity, worker)
    private val main = Handler(Looper.getMainLooper())
    private val pkg = activity.packageManager.getPackageInfo(activity.packageName, 0)
    private var active: AlertDialog? = null
    private fun ready() = with(ServerState) {
        UpdateSafety.canInstall(connected(), busy, running, retryPending, shellPid > 0)
    }

    fun show() {
        if (active != null) return
        val current = "설치 버전  v${pkg.versionName} · 빌드 ${pkg.longVersionCode}\n${channel.title}"
        var result = UpdateOffer(channel.notice)
        var checking = false
        fun dp(size: Int) = (size * activity.resources.displayMetrics.density).toInt()
        val panel = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22),dp(12),dp(22),dp(4))
        }
        val ink = Color.rgb(22,46,43)
        fun paragraph(size: Float) = TextView(activity).apply {
            textSize = size
            setTextColor(ink)
            setLineSpacing(dp(3).toFloat(),1f)
            setPadding(0,dp(5),0,dp(6))
            panel.addView(this)
        }
        fun action(label: String, primary: Boolean = false) = Button(activity).apply {
            text = label
            textSize = 15f
            isAllCaps = false
            setTextColor(ink)
            background = GradientDrawable().apply {
                cornerRadius = 8.4f * activity.resources.displayMetrics.density
                setColor(if (primary) Color.rgb(182,241,138) else Color.rgb(239,244,238))
            }
            panel.addView(this,LinearLayout.LayoutParams(-1,dp(48)).apply { topMargin=dp(8) })
        }
        paragraph(17f).apply { text = current; setTypeface(typeface, android.graphics.Typeface.BOLD) }
        val status = paragraph(14f)
        val check = action("새 버전 확인",true)
        val update = action("APK 받기")
        action("GitHub 릴리즈 보기").setOnClickListener {
            runCatching { channel.openReleases() }.onFailure {
                Toast.makeText(activity,"브라우저를 열 수 없어요.",Toast.LENGTH_LONG).show()
            }
        }
        action("앱 스토어 · 준비 중").apply { isEnabled = false; alpha = 0.6f }
        val help = paragraph(13f)
        val dialog = AlertDialog.Builder(activity)
            .setTitle("버전 및 업데이트")
            .setView(ScrollView(activity).apply { addView(panel) })
            .setNegativeButton("닫기", null)
            .create()
        active = dialog
        dialog.show()
        fun refresh() {
            if (active !== dialog || !dialog.isShowing) return
            val guidance = when {
                !connected() -> "서버 상태를 확인하고 있어요."
                ServerState.busy -> "설치·삭제가 끝나면 업데이트할 수 있어요."
                !ready() -> "버전 확인은 가능해요. 업데이트하려면 서버 화면에서 복구 대기를 취소하거나 서버를 안전하게 중지하세요."
                else -> "같은 앱 위에 업데이트하면 프로젝트와 서버 설정이 유지돼요. 앱을 삭제하거나 데이터를 지우지 마세요. 중요한 자료는 먼저 백업하세요."
            }
            status.text = result.message
            help.text = guidance
            check.isEnabled = !checking
            update.visibility = if (result.open == null) android.view.View.GONE else android.view.View.VISIBLE
            update.text = result.label
            update.isEnabled = ready() && !checking
            update.alpha = if (update.isEnabled) 1f else 0.5f
        }
        val listener: () -> Unit = { main.post { refresh() } }
        ServerState.listeners.add(listener)
        dialog.setOnDismissListener {
            ServerState.listeners.remove(listener)
            active = null
        }
        check.setOnClickListener {
            checking = true
            result = UpdateOffer("새 버전을 확인하고 있어요…")
            refresh()
            channel.check(pkg.versionName.orEmpty()) {
                if (active === dialog) {
                    checking = false
                    result = it
                    refresh()
                }
            }
        }
        update.setOnClickListener {
            if (!ready()) { refresh(); return@setOnClickListener }
            val launch = result.open ?: return@setOnClickListener
            dialog.dismiss()
            runCatching { launch() }.onFailure {
                Toast.makeText(activity, "업데이트 화면을 열지 못했어요. 다시 확인하세요.", Toast.LENGTH_LONG).show()
            }
        }
        refresh()
    }
    fun close() { active?.dismiss() }
}
