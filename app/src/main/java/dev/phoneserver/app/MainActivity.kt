package dev.phoneserver.app

import android.Manifest
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import android.app.ActivityManager
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.ConnectivityManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.StatFs
import android.os.SystemClock
import android.provider.Settings
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.*
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

private data class Draft(var vmKey: String="",var mode: EngineMode=EngineMode.PROOT,var release: UbuntuRelease?=null,var step: Int=0,var memoryMb: Int=2048)

class MainActivity : ComponentActivity() {
    private val bg=Color.rgb(243,246,239)
    private val ink=Color.rgb(22,46,43)
    private val muted=Color.rgb(92,111,102)
    private val green=Color.rgb(182,241,138)
    private val handler=Handler(Looper.getMainLooper())
    private val work=Executors.newSingleThreadExecutor()
    private lateinit var container: LinearLayout
    private lateinit var body: LinearLayout
    private var draft=Draft()
    private var screen="setup"
    private var loading=false
    private var releases=listOf<UbuntuRelease>()
    private var catalogError=""
    private var password=""
    private var port=8022
    private var statusView: TextView?=null
    private var statsView: TextView?=null
    private var progressView: ProgressBar?=null
    private var logsView: TextView?=null
    private var memoryChoiceMb: Int?=null
    private var memoryInfoView: TextView?=null
    private var memoryAdviceView: TextView?=null
    private var memoryStartButton: Button?=null
    private val metrics=ProcessMetrics()
    private var metricsPending=false
    private var latestMetrics: ProcessMetrics.Sample?=null
    private var web: WebView?=null
    private val terminalCtrl=java.util.concurrent.atomic.AtomicBoolean(false)
    private val link = ServerLink(this, ::writeTerminal) { action("INSTALL") }
    private lateinit var updates: UpdateMenu
    private var historyView: TextView? = null
    private val stateListener: () -> Unit={handler.post { updateState() }}
    private val ticker=object : Runnable {
        override fun run() {
            if(screen=="dashboard") updateStats()
            if(screen=="memory") refreshMemoryAdvice()
            handler.postDelayed(this,3000)
        }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        updates = UpdateMenu(this, work) { link.synchronizedState }
        link.bind()
        onBackPressedDispatcher.addCallback(this,object: OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { navigateBack() }
        })
        @Suppress("DEPRECATION")
        (lastCustomNonConfigurationInstance as? Draft)?.let { draft=it }
        screen=when { ServerState.busy -> "install"; ServerConfig.load(this)!=null -> "dashboard"; else -> "setup" }
        if(screen=="dashboard" && !ServerState.running && ServerState.status=="서버가 설치되지 않았어요") ServerState.status="서버 중지됨"
        window.statusBarColor=bg; window.navigationBarColor=bg
        window.decorView.systemUiVisibility=View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        render()
        if(screen=="setup" && draft.step==1) loadCatalog()
    }
    @Deprecated("Retains non-secret draft only") override fun onRetainCustomNonConfigurationInstance(): Any=draft
    override fun onStart() { super.onStart(); ServerState.listeners.add(stateListener); handler.post(ticker); updateState() }
    override fun onStop() { ServerState.listeners.remove(stateListener); handler.removeCallbacks(ticker); super.onStop() }
    override fun onDestroy() { updates.close(); detachTerminal(); link.close(); work.shutdownNow(); super.onDestroy() }
    private fun dp(v: Int)=(v*resources.displayMetrics.density).toInt()
    private fun rounded(color: Int, radius: Float=12f)=GradientDrawable().apply { setColor(color); cornerRadius=radius * resources.displayMetrics.density }
    private fun text(value: String, size: Float=15f, color: Int=ink, bold: Boolean=false): TextView=TextView(this).apply {
        this.text=value; textSize=size; setTextColor(color); setLineSpacing(dp(4).toFloat(),1f)
        if(bold) setTypeface(typeface,Typeface.BOLD)
    }
    private fun gap(parent: LinearLayout, height: Int=12) { parent.addView(View(this),LinearLayout.LayoutParams(1,dp(height))) }
    private fun button(parent: LinearLayout, label: String, primary: Boolean=true, action: ()->Unit): Button = object: Button(this) {
        override fun setEnabled(enabled: Boolean) {
            super.setEnabled(enabled)
            alpha=if(enabled) 1f else 0.4f
        }
    }.apply {
        text=label; isAllCaps=false; textSize=15f; setTextColor(if(primary) ink else ink)
        background=rounded(if(primary) green else Color.WHITE,9.6f)
        minHeight=dp(52); setPadding(dp(12),dp(8),dp(12),dp(8))
        setOnClickListener { action() }
        parent.addView(this,LinearLayout.LayoutParams(-1,-2).apply { topMargin=dp(10) })
    }
    private fun card(parent: LinearLayout=body, dark: Boolean=false, content: LinearLayout.()->Unit): LinearLayout=LinearLayout(this).apply {
        orientation=LinearLayout.VERTICAL; background=rounded(if(dark) ink else Color.WHITE)
        setPadding(dp(20),dp(20),dp(20),dp(20))
        parent.addView(this,LinearLayout.LayoutParams(-1,-2).apply { bottomMargin=dp(14) }); content()
    }
    private fun header(title: String, subtitle: String) {
        body.addView(text(title,29f,bold=true)); gap(body,8); body.addView(text(subtitle,14f,muted)); gap(body,24)
    }
    private fun input(parent: LinearLayout, title: String, value: String="", numeric: Boolean=false): EditText {
        parent.addView(text(title,13f,muted,true)); gap(parent,4)
        return EditText(this).apply {
            setText(value); setTextColor(ink); textSize=17f; setSingleLine(true)
            inputType=if(numeric) InputType.TYPE_CLASS_NUMBER else InputType.TYPE_CLASS_TEXT
            setPadding(dp(12),dp(12),dp(12),dp(12)); background=rounded(bg,6f)
            parent.addView(this,LinearLayout.LayoutParams(-1,dp(54))); gap(parent,14)
        }
    }
    private fun render() {
        detachTerminal(); statusView=null; statsView=null; progressView=null; logsView=null
        memoryInfoView=null; memoryAdviceView=null; memoryStartButton=null
        container=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setBackgroundColor(bg) }
        container.setOnApplyWindowInsetsListener { view,insets ->
            if(Build.VERSION.SDK_INT>=30) {
                val bars=insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
                view.setPadding(bars.left,bars.top,bars.right,bars.bottom)
            } else { @Suppress("DEPRECATION") view.setPadding(insets.systemWindowInsetLeft,insets.systemWindowInsetTop,insets.systemWindowInsetRight,insets.systemWindowInsetBottom) }
            insets
        }
        setContentView(container)
        val brand=LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL; gravity=Gravity.CENTER_VERTICAL; setPadding(dp(24),dp(16),dp(24),dp(12)) }
        brand.addView(text("▤  Re:Phone",18f,bold=true),LinearLayout.LayoutParams(0,-2,1f))
        brand.addView(text("버전 확인",14f,ink,true).apply {
            gravity=Gravity.CENTER
            background=rounded(Color.WHITE,9.6f)
            setPadding(dp(16),0,dp(16),0)
            setOnClickListener { updates.show() }
        },LinearLayout.LayoutParams(-2,dp(48)))
        container.addView(brand)
        if(screen=="terminal") { terminalScreen(); return }
        body=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(dp(24),dp(12),dp(24),dp(32)) }
        val scroll=ScrollView(this).apply { isFillViewport=true; addView(body) }
        container.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        when(screen) {
            "setup" -> setupScreen()
            "install" -> installScreen()
            "ssh" -> sshScreen()
            "security" -> securityScreen()
            "power" -> powerScreen()
            "compatibility" -> compatibilityScreen()
            "memory" -> memoryScreen()
            else -> dashboard()
        }
        if(screen !in listOf("setup","install")) navigation()
    }
    private fun setupScreen() {
        if(!Validation.arm64()) { header("지원하지 않는 기기", "현재 빌드는 ARM64 전용이에요."); return }
        body.addView(text("SETUP  /  0${draft.step+1}",11f,muted,true)); gap(body,12)
        when(draft.step) {
            0 -> {
                header("잠든 폰을\n나만의 서버로.","명령어 입력 없이 Ubuntu를 설치하고 관리하세요.")
                modeCard(EngineMode.PROOT,"가볍게 시작하기","SSH · Node.js · Python\nAndroid 커널 공유 / Docker Engine 미지원")
                modeCard(EngineMode.VM,"독립적인 Linux 환경","별도 Linux 커널 · Docker 사용 가능 조건 제공\n소프트웨어 에뮬레이션 / 더 느리고 메모리 사용 증가")
                card { addView(text("기기 준비 상태",16f,bold=true)); gap(this,8); addView(text("Android ${Build.VERSION.RELEASE} · ARM64\n저장 공간 ${gib(filesDir.usableSpace)}GB 사용 가능",14f,muted)) }
                button(body,"다음 · Ubuntu 버전 선택") { draft.step=1; releases=emptyList(); render(); loadCatalog() }
                button(body,"지원 버전·스토어 배포 안내",false) { screen="compatibility"; render() }
                if(ServerStorage(filesDir).hasData()) button(body,"남은 서버 데이터 완전 삭제",false) { confirmServerDeletion() }
            }
            1 -> {
                header("Ubuntu 버전 선택", "공식 서버에서 현재 제공하는 ARM64 LTS 이미지를 확인해요.")
                if(loading) { body.addView(ProgressBar(this)); gap(body); body.addView(text("설치 가능한 버전을 확인하고 있어요",14f,muted)) }
                if(catalogError.isNotEmpty()) card { addView(text(catalogError,14f)); button(this,"다시 확인") { loadCatalog() } }
                releases.forEachIndexed { index,release ->
                    card {
                        addView(text("Ubuntu ${release.version} LTS${if(index==0) " · 최신 제공 버전" else ""}",18f,bold=true))
                        gap(this,6); addView(text(release.fileName,12f,muted))
                        button(this,"이 버전 선택") { draft.release=release; draft.step=2; render() }
                    }
                }
                button(body,"이전",false) { draft.step=0; render() }
            }
            2 -> accountScreen()
            else -> confirmScreen()
        }
    }
    private fun modeCard(mode: EngineMode,title: String,description: String) {
        val selected=draft.mode==mode
        card(dark=selected) {
            val color=if(selected) Color.WHITE else ink
            addView(text("${if(selected) "●" else "○"}  ${mode.title}",17f,color,true)); gap(this,8)
            addView(text(title,14f,if(selected) green else muted,true)); gap(this,6)
            addView(text(description,13f,if(selected) Color.rgb(213,227,217) else muted))
            setOnClickListener { draft.mode=mode; draft.release=null; render() }
            contentDescription="${mode.title} 선택"
        }
    }
    private fun loadCatalog() {
        if(loading) return
        loading=true; catalogError=""; render()
        val mode=draft.mode
        work.execute {
            val result=runCatching { UbuntuImages.releases(mode) }
            handler.post {
                if(isDestroyed) return@post
                loading=false
                if(draft.mode==mode) { releases=result.getOrDefault(emptyList()); catalogError=result.exceptionOrNull()?.message ?: "" }
                if(screen=="setup" && draft.step==1) render()
            }
        }
    }
    private fun accountScreen() {
        header("계정과 접속 설정", "Ubuntu ${draft.release?.version} · ${draft.mode.title}")
        card {
            addView(text("Ubuntu 계정: root",18f,bold=true)); gap(this,6)
            addView(text("Ubuntu 내부 관리자 계정이에요. 휴대폰을 루팅하지 않아요.",13f,muted)); gap(this)
            val pass=input(this,"비밀번호 · 12자 이상",password)
            pass.inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            pass.transformationMethod=PasswordTransformationMethod.getInstance()
            pass.importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO
            val show=CheckBox(this@MainActivity).apply { text="입력한 비밀번호 보기"; setTextColor(ink) }
            addView(show); gap(this)
            show.setOnCheckedChangeListener { _,checked -> pass.transformationMethod=if(checked) null else PasswordTransformationMethod.getInstance(); pass.setSelection(pass.length()) }
            val confirm=input(this,"비밀번호 확인")
            confirm.inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            confirm.transformationMethod=PasswordTransformationMethod.getInstance(); confirm.importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO
            val vmKey=if(draft.mode==EngineMode.VM) {
                addView(text("가상머신 원격 SSH용 공개키 · 선택 사항\n건너뛰면 앱 터미널을 사용해요. 나중에 VM 안에서 직접 키를 등록해야 해요.",14f,muted))
                keyField(this).apply { setText(draft.vmKey) }
            } else null
            val portInput=input(this,"SSH 포트",port.toString(),true)
            if(draft.mode==EngineMode.VM) {
                addView(text("가상머신 메모리",13f,muted,true))
                val memory=Spinner(this@MainActivity)
                val guide=memoryGuide()
                val values=guide.options
                if(draft.memoryMb !in values && values.isNotEmpty()) draft.memoryMb=guide.recommendedMb ?: values.first()
                addView(text("휴대폰 전체 RAM ${gib(guide.totalBytes)}GiB · VM 설정 최대 ${guide.maximumMb/1024}GiB\nAndroid용 2GiB를 남기는 앱의 설정 상한이며, 실제 여유 RAM과 달라요. 설치 후 GUI에서 다시 변경할 수 있어요.",13f,muted))
                memory.adapter=ArrayAdapter(this@MainActivity,android.R.layout.simple_spinner_dropdown_item,values.map { "${it}MB · ${it/1024}GiB" })
                if(values.isNotEmpty()) memory.setSelection(values.indexOf(draft.memoryMb).coerceAtLeast(0))
                memory.onItemSelectedListener=object: AdapterView.OnItemSelectedListener {
                    override fun onNothingSelected(parent: AdapterView<*>?) {}
                    override fun onItemSelected(parent: AdapterView<*>?,view: View?,position: Int,id: Long) { draft.memoryMb=values[position] }
                }
                addView(memory)
            }
            button(this,"다음 · 설치 내용 확인") {
                if(draft.mode==EngineMode.VM && draft.memoryMb !in memoryGuide().options) {
                    message("이 기기는 Android용 RAM을 남기면 VM에 할당할 용량이 부족해요. Ubuntu 간편 설치를 선택해 주세요.")
                    return@button
                }
                runCatching {
                    val value=pass.text.toString(); Validation.password(value)
                    require(value==confirm.text.toString()) { "비밀번호가 서로 달라요." }
                    val key=vmKey?.text?.toString().orEmpty()
                    draft.vmKey=if(key.isBlank()) "" else runCatching { SshKeys.parse(key) }.getOrElse {
                        error("Ed25519 공개키(.pub) 한 줄만 입력해 주세요.")
                    }
                    port=Validation.port(portInput.text.toString()); password=value
                    draft.step=3; render()
                }.onFailure { message(it.message ?: "입력값을 확인해 주세요") }
            }
        }
        button(body,"이전",false) { password=""; draft.step=1; render() }
    }
    private fun confirmScreen() {
        header("서버를 설치할까요?","설치 중에는 앱을 강제로 종료하지 마세요.")
        card(dark=true) {
            addView(text("Ubuntu ${draft.release?.version}",25f,Color.WHITE,true)); gap(this)
            addView(text("${draft.mode.title}\n계정 root · SSH 포트 $port\n${if(draft.mode==EngineMode.VM) "메모리 ${draft.memoryMb}MB · 가상 디스크 12GB" else "최소 여유 공간 3GB"}",15f,Color.WHITE))
        }
        card { addView(text("접속은 설치 후에",17f,bold=true)); gap(this,8); addView(text("처음에는 이 폰의 앱 터미널에서만 사용해요. SSH 비밀번호 로그인은 꺼져 있어요. PC 접속은 설치 후 SSH 보안 설정에서 열 수 있어요.",14f,muted)) }
        if(draft.mode==EngineMode.VM) body.addView(text("첫 부팅에서 계정·SSH 설정이 적용돼요. 가속 없는 에뮬레이션이므로 부팅 시간이 길어질 수 있어요.",13f,muted))
        button(body,"Ubuntu 설치 시작") {
            val release=draft.release ?: return@button
            if(password.isEmpty()) { draft.step=2; render(); return@button }
            if (!link.prepare(InstallRequest(release,ServerConfig(draft.mode,release.version,port,draft.memoryMb,publicKey=draft.vmKey),password.toCharArray()))) {
                message("서버 연결을 기다린 후 다시 시도하세요"); return@button
            }
            password=""; ServerState.busy=true; ServerState.status="설치 준비 중"
            // Service owns the install flag once it receives this request.
            ServerState.busy=false
            screen="install"; render()
        }
        button(body,"설정 수정",false) { draft.step=2; render() }
    }
    private fun installScreen() {
        header("서버를 준비하고 있어요","다운로드 → 검증 → 설치 → 계정·SSH 설정")
        card {
            statusView=text(ServerState.status,18f,bold=true); addView(statusView); gap(this,16)
            progressView=ProgressBar(this@MainActivity,null,android.R.attr.progressBarStyleHorizontal).apply { max=100; isIndeterminate=true }; addView(progressView)
            gap(this,14); addView(text("비밀번호나 인증키는 로그에 표시하지 않아요.",12f,muted))
        }
        logsView=text(ServerState.logs(),12f,muted).apply { typeface=Typeface.MONOSPACE }; body.addView(logsView)
        if(!ServerState.busy && ServerState.status=="설치 실패") {
            button(body,"다시 설정하기") { draft.step=2; screen="setup"; render() }
        }
    }
    private fun dashboard() {
        val config=ServerConfig.load(this)
        if(config==null) { screen="setup"; setupScreen(); return }
        header("나의 작은 서버", "Ubuntu ${config.version} · ${config.mode.title}")
        card(dark=true) {
            addView(text(if(ServerState.running) "●  ONLINE" else "○  OFFLINE",12f,green,true)); gap(this,12)
            statusView=text(ServerState.status,23f,Color.WHITE,true); addView(statusView); gap(this,12)
            addView(text("SSH ${if(ServerState.sshReady) "응답 확인됨" else "응답 확인 전"}\n다음 시작 · ${config.access.label}",13f,Color.rgb(213,227,217)))
        }
        card { addView(text("휴대폰 상태",17f,bold=true)); gap(this,10); statsView=text("확인 중",14f,muted); addView(statsView) }
        if(config.mode==EngineMode.VM) card {
            addView(text("가상머신 할당 RAM · ${config.memoryMb}MB",17f,bold=true))
            val guide=memoryGuide()
            gap(this,8); addView(text("휴대폰 전체 RAM ${gib(guide.totalBytes)}GiB · VM 설정 최대 ${guide.maximumMb/1024}GiB\n삭제·재설치 없이 버튼으로 RAM을 변경할 수 있어요. 현재 여유 RAM과 추천값은 변경 화면에서 확인하세요.",14f,muted))
            button(this,"가상머신 메모리 변경",false) { changeVmMemory(config) }.isEnabled=!ServerState.busy
        }
        button(body,if(ServerState.retryPending) "자동 복구 취소" else if(ServerState.running) "서버 안전하게 중지" else "서버 시작") {
            action(if(ServerState.running || ServerState.retryPending) "STOP" else "START"); handler.postDelayed({ render() },300)
        }.isEnabled=!ServerState.busy
        if(ServerState.running) {
            button(body,"터미널 열기 · TUI",false) { screen="terminal"; render() }
            button(body,"강제 중지",false) {
                AlertDialog.Builder(this).setTitle("서버를 강제 중지할까요?").setMessage("실행 중인 DB·파일 쓰기가 중단될 수 있어요. 먼저 안전하게 중지를 사용해 주세요.")
                    .setNegativeButton("취소",null).setPositiveButton("강제 중지") { _,_ -> action("FORCE_STOP") }.show()
            }
        }
        card {
            val toggle = Switch(this@MainActivity).apply {
                text = "24시간 운영 모드"
                textSize = 17f
                isChecked = ServerState.uptimeMode
                isEnabled = !ServerState.busy
                setOnCheckedChangeListener { _, on -> action(if (on) "ENABLE" else "DISABLE") }
            }
            addView(toggle)
            gap(this,8)
            addView(text("서버 시작 후 비정상 종료 시 최대 3회 복구합니다. 재부팅 후 잠금 해제 또는 앱 업데이트 후에도 다시 시작해요. 직접 중지하면 자동으로 켜지지 않아요. VM은 SSH 지연만으로 재시작하지 않아요.",14f,muted))
            historyView = text(ServerState.events,12f,muted)
            addView(historyView)
        }
        button(body,"SSH 보안 설정",false) { screen="security"; render() }
        button(body,"SSH 접속 방법",false) { screen="ssh"; render() }
        button(body,"절전 설정 확인",false) { screen="power"; render() }
        button(body,"${config.mode.title} 완전 삭제",false) { confirmServerDeletion() }.isEnabled=!ServerState.busy
        card { addView(text("작업 기록",16f,bold=true)); gap(this,8); logsView=text(ServerState.logs().ifEmpty { "아직 기록이 없어요." },12f,muted); addView(logsView) }
        updateStats()
    }
    private fun maintenanceReady(): Boolean = runCatching {
        ServerMaintenance.requireStopped(ServerState.busy || ServerState.retryPending,ServerState.running,
            ServerState.enginePid>0,ServerState.shellPid>0)
    }.onFailure { message(it.message ?: "서버를 먼저 중지해 주세요.") }.isSuccess

    private fun confirmServerDeletion() {
        if(!maintenanceReady()) return
        AlertDialog.Builder(this).setTitle("서버를 완전히 삭제할까요?")
            .setMessage("설치된 Ubuntu 또는 가상머신과 그 안의 모든 모듈·프로그램·설정·DB·파일·계정이 완전히 삭제돼요. 삭제 후 복구할 수 없어요.\n\n삭제하기 전에 반드시 필요한 데이터를 외부에 백업해 주세요.\n\n확인을 누르면 완전히 삭제하고, 취소를 누르면 삭제하지 않아요.")
            .setNegativeButton("취소",null)
            .setPositiveButton("확인 · 완전 삭제") { _,_ -> if(maintenanceReady()) action("DELETE") }
            .show()
    }

    private fun changeVmMemory(config: ServerConfig) {
        memoryChoiceMb=config.memoryMb; screen="memory"; render()
    }
    private fun memoryGuide(): VmMemoryGuide {
        val info=ActivityManager.MemoryInfo().also { getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
        return VmMemoryGuide(info.totalMem,info.availMem)
    }
    private fun refreshMemoryAdvice() {
        val guide=memoryGuide()
        memoryInfoView?.text="휴대폰 전체 RAM  ${gib(guide.totalBytes)}GiB\n현재 사용 가능한 RAM  ${gib(guide.availableBytes)}GiB\nVM 설정 최대  ${guide.maximumMb/1024}GiB (${guide.maximumMb}MB)\nAndroid가 보고한 RAM이라 제품 표기 용량과 다를 수 있어요.\nAndroid용 2GiB를 남기고 최대 8GiB까지 선택하는 앱의 설정 상한이에요. 하드웨어의 절대 한계나 안전하게 쓸 수 있는 여유량을 뜻하지 않아요."
        val recommendation=guide.recommendedMb?.let { "현재 여유 기준 시작 추천  ${it/1024}GiB (${it}MB)" }
            ?: "현재 여유 기준 추천값 없음 · 다른 앱을 닫고 서버를 중지한 뒤 다시 확인하세요."
        memoryAdviceView?.text="$recommendation\n선택한 RAM  ${(memoryChoiceMb ?: 0)/1024}GiB\n추천은 현재 여유 RAM에서 1GiB를 더 남기는 최대 2GiB의 시작값이에요. 서버 실행 중 여유량에는 현재 VM 사용량도 반영돼요. 운영 중에는 메모리 상태가 달라질 수 있어요."
        memoryStartButton?.isEnabled=!ServerState.busy && !ServerState.retryPending && !ServerState.running &&
            ServerState.enginePid==0 && ServerState.shellPid==0 &&
            memoryChoiceMb!=null && memoryChoiceMb==ServerConfig.load(this)?.memoryMb
    }
    private fun memoryScreen() {
        val config=ServerConfig.load(this)
        if(config==null || config.mode!=EngineMode.VM) { screen="dashboard"; dashboard(); return }
        val guide=memoryGuide()
        val values=guide.options
        if(memoryChoiceMb !in values) memoryChoiceMb=values.firstOrNull()
        val stopped=!ServerState.busy && !ServerState.retryPending && !ServerState.running && ServerState.enginePid==0 && ServerState.shellPid==0
        header("삭제 없이 RAM 변경","Ubuntu·프로그램·DB·설정은 그대로 유지돼요. 터미널 입력은 필요 없어요.")
        card {
            memoryInfoView=text("",14f); addView(memoryInfoView)
            button(this,"RAM 정보 새로고침",false) { refreshMemoryAdvice() }
        }
        card {
            addView(text("1. 서버를 안전하게 중지",17f,bold=true)); gap(this,8)
            statusView=text(ServerState.status,14f,muted); addView(statusView)
            addView(text("RAM 변경에는 서버 중지가 필요해요. SSH 연결과 실행 중인 서비스는 잠시 끊겨요. 종료가 완료돼야 저장할 수 있어요.",13f,muted))
            if(!stopped) button(this,"서버 안전하게 중지",false) {
                AlertDialog.Builder(this@MainActivity).setTitle("RAM 변경을 위해 서버를 중지할까요?")
                    .setMessage("SSH 연결과 서비스가 잠시 중단돼요. 데이터는 삭제하지 않아요. 종료가 끝나면 이 화면에서 RAM을 저장하고 서버를 다시 시작하세요.")
                    .setNegativeButton("취소",null).setPositiveButton("안전하게 중지") { _,_ -> action("STOP") }.show()
            }.isEnabled=ServerState.running && !ServerState.busy
        }
        card {
            addView(text("2. RAM 선택 후 저장",17f,bold=true)); gap(this,8)
            addView(text("현재 저장된 VM RAM  ${config.memoryMb}MB\n가벼운 SSH·봇은 1~2GiB부터 시작하고, 웹·DB 작업은 실제 사용량을 보며 늘려 보세요. 큰 값이 항상 빠르거나 안정적인 것은 아니에요.",13f,muted))
            if(values.isEmpty()) addView(text("Android용 RAM을 남기면 VM에 할당할 용량이 부족해요. 이 기기에서는 Ubuntu 간편 설치를 이용해 주세요.",14f))
            else {
                val picker=Spinner(this@MainActivity).apply {
                    contentDescription="VM RAM 용량"
                    adapter=ArrayAdapter(this@MainActivity,android.R.layout.simple_spinner_dropdown_item,values.map { "${it}MB · ${it/1024}GiB" })
                    setSelection(values.indexOf(memoryChoiceMb).coerceAtLeast(0))
                    onItemSelectedListener=object: AdapterView.OnItemSelectedListener {
                        override fun onNothingSelected(parent: AdapterView<*>?) {}
                        override fun onItemSelected(parent: AdapterView<*>?,view: View?,position: Int,id: Long) {
                            memoryChoiceMb=values[position]; refreshMemoryAdvice()
                        }
                    }
                }; addView(picker)
                memoryAdviceView=text("",13f,muted); addView(memoryAdviceView)
                button(this,"추천값 선택",false) {
                    val value=memoryGuide().recommendedMb
                    if(value==null) message("지금은 여유 RAM이 부족해요. 다른 앱을 닫고 다시 확인하세요.")
                    else { memoryChoiceMb=value; picker.setSelection(values.indexOf(value)); refreshMemoryAdvice() }
                }
                button(this,"선택한 RAM 저장") {
                    if(!maintenanceReady()) return@button
                    val selected=memoryChoiceMb ?: return@button
                    val latest=memoryGuide()
                    val warning=if(latest.recommendedMb==null || selected>latest.recommendedMb) "\n\n현재 여유 기준 추천보다 큰 값이에요. 메모리 부족으로 Android가 서버를 종료할 수 있어요. 다른 앱을 닫거나 더 작은 값부터 사용해 주세요." else ""
                    AlertDialog.Builder(this@MainActivity).setTitle("RAM 변경 확인")
                        .setMessage("${config.memoryMb}MB → ${selected}MB\n프로그램·DB·설정은 삭제하지 않아요. 저장 후 아래의 서버 시작 버튼을 누르면 적용돼요.$warning")
                        .setNegativeButton("취소",null).setPositiveButton("저장") { _,_ ->
                            if(maintenanceReady()) action("SET_MEMORY",selected)
                        }.show()
                }.isEnabled=stopped
            }
        }
        card {
            addView(text("3. 서버 다시 시작",17f,bold=true)); gap(this,8)
            addView(text("변경한 RAM은 다음 시작부터 적용돼요. 먼저 저장을 완료해 주세요. 이후 서버 상태 화면에서 SSH 응답을 확인할 수 있어요.",13f,muted))
            memoryStartButton=button(this,"서버 시작 · 저장한 RAM 적용") { action("START"); screen="dashboard"; render() }
        }
        button(body,"돌아가기",false) { memoryChoiceMb=null; screen="dashboard"; render() }
        refreshMemoryAdvice()
    }
    private fun updateStats() {
        val info=ActivityManager.MemoryInfo().also { getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
        val battery=registerReceiver(null,IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level=battery?.getIntExtra(BatteryManager.EXTRA_LEVEL,-1) ?: -1
        val scale=battery?.getIntExtra(BatteryManager.EXTRA_SCALE,100) ?: 100
        val temperature=(battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE,0) ?: 0)/10f
        val elapsed=if(ServerState.running) (SystemClock.elapsedRealtime()-ServerState.startedAt)/1000 else 0
        val pss=getSystemService(ActivityManager::class.java).getProcessMemoryInfo(intArrayOf(android.os.Process.myPid())).firstOrNull()?.totalPss ?: 0
        if(ServerState.running && !metricsPending && !work.isShutdown) ServerState.enginePid.takeIf { it > 0 }?.let { pid ->
            metricsPending=true
            val terminalPid=ServerState.shellPid.takeIf { it>0 }
            work.execute {
                val value=metrics.sample(pid,terminalPid)
                handler.post { latestMetrics=value; metricsPending=false }
            }
        }
        val sample=if(ServerState.running) latestMetrics else null
        val cpu=sample?.cpu?.let { String.format(java.util.Locale.KOREA,"%.1f%%",it) } ?: "측정 대기"
        val runtime=sample?.let { "엔진 CPU  $cpu (코어 1개 = 100%)\n엔진 RSS 합계  ${it.rssBytes/1048576}MB · ${it.processCount}개 프로세스" } ?: "엔진 사용량  ${if(ServerState.running) "접근 제한 또는 측정 대기" else "서버 중지됨"}"
        val warning = when {
            info.lowMemory -> "메모리 부족 · 실행 중인 작업을 줄이세요"
            getSystemService(PowerManager::class.java).currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE -> "기기 과열 · 부하를 줄이세요"
            else -> ""
        }
        statsView?.text="전체 RAM  ${gib(info.totalMem-info.availMem)} / ${gib(info.totalMem)}GB\n휴대폰 저장 공간  ${gib(filesDir.usableSpace)}GB 남음\n화면 프로세스  ${pss/1024}MB (게스트 프로세스 제외)\n$runtime\n배터리  ${if(level>=0 && scale>0) level*100/scale else "—"}% · ${temperature}°C\n서버 실행  ${elapsed/3600}시간 ${elapsed%3600/60}분\nRSS는 공유 메모리를 중복 포함할 수 있고, Android 제한으로 수집 범위가 달라져요.\n$warning"
    }
    private var keyTest: java.util.concurrent.Future<*>? = null

    private fun saveSecurity(config: ServerConfig) {
        val details = when {
            config.access==SshAccess.LEGACY -> "이전 설정으로 돌아가면 모든 네트워크에서 비밀번호 접속이 허용될 수 있어요."
            config.access==SshAccess.LOCAL -> "다른 기기에서 새로 접속할 수 없어요. 관리할 때는 앱 터미널을 사용하세요."
            config.mode==EngineMode.VM -> "VM 내부 인증 설정은 유지해요. 이전 VM은 비밀번호 로그인이 가능할 수 있어요."
            else -> "등록한 키 하나로만 root 로그인을 허용해요. 기존 키 파일은 보존하지만 다른 키와 SSH 터널은 사용할 수 없어요."
        }
        AlertDialog.Builder(this).setTitle("다음 시작부터 ${config.access.label}")
            .setMessage("$details\n\n지금은 연결을 끊지 않아요. 자동 복구로 재시작할 때도 새 설정이 적용돼요.")
            .setNegativeButton("취소",null).setPositiveButton("다음 시작에 적용") { _,_ ->
                link.accessResult = { saved ->
                    if(!isDestroyed) {
                        message(if(saved) "저장했어요. 실행 중인 연결은 유지돼요." else "저장하지 못했어요. 서버 상태와 네트워크를 확인하세요.")
                        if(screen=="security") render()
                    }
                }
                if(!link.saveAccess(config)) message("서버 관리 서비스 연결을 기다려 주세요.")
            }.show()
    }

    private fun keyField(parent: LinearLayout): EditText {
        parent.addView(text("PC에서 만든 Ed25519 공개키(.pub) 한 줄을 붙여 넣으세요. 개인키 파일은 휴대폰에 옮기지 마세요.",14f,muted))
        val field=input(parent,"공개키 · ssh-ed25519 로 시작")
        field.isSaveEnabled=false
        field.importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO
        field.inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        button(parent,"PC에서 공개키 찾는 법",false) {
            AlertDialog.Builder(this).setTitle("PC에서 공개키 준비")
                .setMessage("Mac · Linux\ncat ~/.ssh/id_ed25519.pub\n\nWindows PowerShell\nGet-Content ~/.ssh/id_ed25519.pub\n\n파일이 없다면 ssh-keygen -t ed25519 로 만드세요. 기존 키를 덮어쓰지 마세요. 지문 비교는 ssh-keygen -lf ~/.ssh/id_ed25519.pub 로 할 수 있어요.")
                .setPositiveButton("확인",null).show()
        }
        return field
    }

    private fun testKey(config: ServerConfig) {
        if(keyTest?.isDone==false) return
        val port=runCatching { java.net.ServerSocket(0,1,java.net.InetAddress.getByName(config.address)).use { it.localPort } }
            .getOrElse { message("이 주소에서 테스트할 수 없어요. VPN이나 Wi-Fi를 확인하세요."); return }
        val command="ssh -T -o IdentitiesOnly=yes -i ~/.ssh/id_ed25519 -p $port root@${config.address}"
        val dialog=AlertDialog.Builder(this).setTitle("90초 안에 PC에서 접속하세요")
            .setMessage("공개키 지문\n${SshKeys.fingerprint(config.publicKey)}\n\n$command\n\n테스트용 포트예요. 잠시 뒤 실행하세요. 다른 키를 사용하면 파일 경로를 바꾸세요. 인증 후 자동으로 연결이 닫혀요.")
            .setPositiveButton("명령어 복사",null).setNegativeButton("취소",null)
            .setOnDismissListener { keyTest?.cancel(true) }.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("SSH",command))
        }
        keyTest=work.submit {
            val ok=runCatching { Engine(applicationContext).verifyLogin(config.access,config.address,port,config.publicKey) }.getOrDefault(false)
            handler.post {
                if(!isDestroyed && dialog.isShowing) {
                    dialog.dismiss()
                    if(ok) saveSecurity(config) else message("인증을 확인하지 못해 설정을 유지했어요. 주소와 키를 확인하세요.")
                }
            }
        }
    }

    private fun securityScreen() {
        val config=ServerConfig.load(this) ?: return
        header("SSH 보안 설정","이 화면에서는 SSH만 관리해요. 웹 서버와 공유기 설정은 바뀌지 않아요.")
        card {
            addView(text("다음 시작 · ${config.access.label}",17f,bold=true))
            if(ServerState.running) addView(text("현재 수신 주소  ${ServerState.listenAddress.ifEmpty { "확인 중" }}",14f,muted))
            if(config.access==SshAccess.LEGACY) addView(text("이전 설치의 설정을 유지 중이에요. 모든 주소에서 비밀번호 로그인이 가능할 수 있어요.",14f,muted))
            if(config.publicKey.isNotEmpty()) addView(text("등록한 공개키\n"+runCatching { SshKeys.fingerprint(config.publicKey) }.getOrDefault("키 형식을 확인하세요"),13f,muted))
            if(config.mode==EngineMode.PROOT) {
                addView(text("공개키 모드에서는 연결당 3회까지 인증을 시도할 수 있어요. 로그인 성공과 1분 내 실패 3회를 기록해요.",14f,muted))
                if(!getSystemService(android.app.NotificationManager::class.java).areNotificationsEnabled())
                    button(this,"접속 알림 설정 열기",false) {
                        openSettings(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE,packageName))
                    }
            }
            addView(text("공유기 SSH 포트포워딩은 끄고, VPN에서 본인의 관리 기기만 허용하세요. 주소가 바뀌면 이 폰에서만 시작해요.",14f,muted))
            button(this,"이 폰에서만 사용",false) {
                saveSecurity(config.copy(access=SshAccess.LOCAL,address="",publicKey=""))
            }
        }
        card {
            addView(text("내 PC에서 접속",17f,bold=true))
            val vm=config.mode==EngineMode.VM
            if(vm && !config.migrated && config.publicKey.isEmpty()) {
                addView(text("VM에 설치 키가 없어요. 앱 터미널에서 먼저 공개키와 SSH 설정을 직접 구성해야 해요. 이 화면에서 VM 디스크는 수정하지 않아요.",14f,muted))
            }
            val field=if(vm) null else keyField(this)
            if(!vm) button(this,"폰의 호스트키 지문 확인",false) { fingerprint(config) }
            addView(text(if(vm) "가상머신은 VPN 주소로만 추가 연결해요. VM 내부의 키 인증은 별도로 확인하세요." else "아래 주소를 누르면 별도 포트에서 로그인만 시험해요. 새 키를 확인한 뒤 저장할 수 있어요.",14f,muted))
            for(scope in listOf(SshAccess.VPN,SshAccess.LAN)) {
                if(vm && scope==SshAccess.LAN) continue
                val addresses=scope.addresses(this@MainActivity)
                if(scope==SshAccess.VPN && addresses.isEmpty()) addView(text("VPN 주소를 찾지 못했어요. Tailscale 연결 후 새로고침하세요.",14f,muted))
                for(ip in addresses) button(this,if(scope==SshAccess.VPN) "VPN · $ip" else "집 Wi-Fi · $ip",scope==SshAccess.VPN) {
                    val next=config.copy(access=scope,address=ip)
                    if(field==null) {
                        if(!config.migrated && config.publicKey.isEmpty()) {
                            AlertDialog.Builder(this@MainActivity).setTitle("VM 안에 공개키를 등록했나요?")
                                .setMessage("설치할 때 공개키를 건너뛰었어요. VM에 직접 등록한 키가 있어야 접속할 수 있어요.")
                                .setNegativeButton("취소",null).setPositiveButton("등록했어요") { _,_ -> saveSecurity(next) }.show()
                        } else saveSecurity(next)
                    } else {
                        val key=runCatching { SshKeys.parse(field.text.toString()) }.getOrNull()
                        if(key==null) message("올바른 Ed25519 공개키 한 줄을 넣어 주세요.")
                        else testKey(next.copy(publicKey=key))
                    }
                }
            }
            button(this,"주소 새로고침",false) { render() }
        }
        if(config.migrated && config.access!=SshAccess.LEGACY) button(body,"이전 설치의 SSH 설정 복원",false) {
            saveSecurity(config.copy(access=SshAccess.LEGACY,address="",publicKey=""))
        }
        button(body,"서버 상태로 돌아가기",false) { screen="dashboard"; render() }
    }

    private fun sshScreen() {
        val config=ServerConfig.load(this) ?: return
        header("SSH로 연결하기","PC의 터미널·PowerShell에서 실행하세요.")
        val cm=getSystemService(ConnectivityManager::class.java)
        val active=if(ServerState.running) ServerState.listenAddress else when(config.access) {
            SshAccess.LEGACY -> "0.0.0.0"
            SshAccess.LOCAL -> "127.0.0.1"
            else -> config.address
        }
        if(active=="127.0.0.1" || active.isEmpty()) {
            card { addView(text("현재 PC 접속 주소가 없어요. 폰에서 터미널을 열거나 SSH 보안 설정에서 접속을 준비하세요.")) }
            button(body,"SSH 보안 설정") { screen="security"; render() }
            button(body,"절전 설정 이어서 확인",false) { screen="power"; render() }
            return
        }
        val addresses=if(active!="0.0.0.0") listOf(active) else cm.allNetworks.flatMap { network -> cm.getLinkProperties(network)?.linkAddresses.orEmpty() }
            .map { it.address }.filter { it is java.net.Inet4Address && !it.isLoopbackAddress }.mapNotNull { it.hostAddress }.distinct()
        card {
            addView(text("1. PC에서 접속",18f,bold=true)); gap(this)
            if(addresses.isEmpty()) addView(text("네트워크 IPv4 주소가 없어요. Wi-Fi 연결을 확인해 주세요.",14f,muted))
            addresses.forEach { address ->
                val command="ssh -p ${config.port} root@$address"
                addView(text(command,14f).apply { typeface=Typeface.MONOSPACE; setTextIsSelectable(true) })
                button(this,"접속 명령어 복사",false) { getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("SSH",command)); message("복사했어요") }
            }
            gap(this); addView(text("등록한 키를 사용하세요. 이전 설치에서는 기존 인증 방식을 사용하세요. 최초 접속의 호스트키 지문은 아래 값과 비교하세요.",13f,muted))
            button(this,"호스트키 지문 확인",false) { fingerprint(config) }
        }
        card {
            addView(text("2. 외부에서 접속",18f,bold=true)); gap(this)
            addView(text("폰과 PC에서 Tailscale을 연결하고 SSH 보안 설정에서 VPN 주소를 선택하세요. 인터넷 공유기에 SSH 포트를 공개하지 마세요.",14f,muted))
            button(this,"Tailscale 설치 안내",false) { openUrl("https://tailscale.com/download/android") }
        }
        button(body,"절전 설정 이어서 확인") { screen="power"; render() }
    }
    private fun fingerprint(config: ServerConfig) {
        if(config.mode==EngineMode.VM) { message("가상머신 터미널에서 ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub 를 실행하세요."); return }
        runCatching {
            val key=File(filesDir,"ubuntu/etc/ssh/ssh_host_ed25519_key.pub").readText().trim().split(' ')
            val digest=java.security.MessageDigest.getInstance("SHA-256").digest(Base64.decode(key[1],Base64.DEFAULT))
            "SHA256:"+Base64.encodeToString(digest,Base64.NO_WRAP or Base64.NO_PADDING)
        }.onSuccess { AlertDialog.Builder(this).setTitle("SSH 호스트키 지문").setMessage(it).setPositiveButton("확인",null).show() }.onFailure { message("설치 후 호스트키를 확인할 수 있어요") }
    }
    private fun powerScreen() {
        header("화면은 꺼도,\n서버는 계속.","앱 실행 중에는 알림과 CPU 깨우기 잠금을 사용해요. 강제 종료·절전 정책까지 완전히 막지는 못해요.")
        val pm=getSystemService(PowerManager::class.java)
        card {
            addView(text("배터리 최적화 ${if(pm.isIgnoringBatteryOptimizations(packageName)) "예외 적용됨" else "설정 확인 필요"}",18f,bold=true)); gap(this)
            addView(text("설정에서 Re:Phone의 배터리 사용을 ‘제한 없음’으로 설정하세요. 기기에 따라 메뉴 이름이 달라요.",14f,muted))
            button(this,"앱 설정 열기") { openSettings(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:$packageName"))) }
            button(this,"배터리 최적화 목록",false) { openSettings(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        }
        card {
            addView(text("삼성 Galaxy 추가 설정",18f,bold=true)); gap(this)
            addView(text("설정 → 배터리 및 디바이스 케어 → 배터리 → 백그라운드 사용 제한\n\n‘절전 상태로 전환하지 않을 앱’에 Re:Phone과 사용하는 VPN 앱을 추가하세요. 절전 모드도 해제하세요.\n\n화면을 항상 켜 둘 필요는 없어요. 화면을 끈 뒤 다른 기기에서 재접속해 확인하세요.",14f,muted))
        }
        button(body,"권한·상태 다시 확인",false) { render() }
    }
    private fun compatibilityScreen() {
        header("지원 범위와 제한","앱 설치 가능 여부와 Ubuntu 실행 가능 여부는 달라요.")
        card {
            addView(text("Android 10 이상 · ARM64",19f,bold=true)); gap(this)
            addView(text("minSdk 29 / targetSdk 36\n상위 Android 버전 일괄 차단 없음\n\nAndroid 10부터 앱 데이터 폴더의 실행 파일 직접 실행이 제한돼요. PRoot·QEMU는 APK에 포함하고, Ubuntu 실행은 각각의 엔진이 담당해요. PRoot는 기기별 ptrace·SELinux 제한에 따라 실패할 수 있어요.\n\nAndroid 14는 targetSdk 23 미만, Android 15는 targetSdk 24 미만인 오래된 앱의 설치를 차단해요. 이 앱의 targetSdk에는 해당하지 않아요.\n\nPlay 배포: 다운로드 실행 코드 정책·specialUse 포그라운드 서비스 심사·16KB 페이지 호환성 검증이 별도로 필요해요. 현재 빌드가 Play 승인되었다는 의미는 아니에요.",14f,muted))
        }
        button(body,"오픈소스 라이선스",false) {
            val contents=runCatching { assets.open("licenses/THIRD_PARTY_NOTICES.txt").bufferedReader().use { it.readText() } }.getOrDefault("라이선스 정보는 저장소의 THIRD_PARTY_NOTICES.md에서 확인하세요.")
            val notice=text(contents,12f).apply { setTextIsSelectable(true); setPadding(dp(20),dp(12),dp(20),dp(12)) }
            AlertDialog.Builder(this).setTitle("오픈소스 라이선스").setView(ScrollView(this).apply { addView(notice) }).setPositiveButton("닫기",null).show()
        }
        button(body,"돌아가기") { screen=if(ServerConfig.load(this)==null) "setup" else "dashboard"; render() }
    }
    private fun navigation() {
        val row=LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL; setPadding(dp(20),dp(8),dp(20),dp(12)); setBackgroundColor(Color.WHITE) }
        listOf("dashboard" to "서버","ssh" to "접속","power" to "절전","compatibility" to "지원").forEach { (target,label) ->
            val view=text(label,14f,if(screen==target) ink else muted,screen==target).apply {
                gravity=Gravity.CENTER; setPadding(0,dp(12),0,dp(12)); setOnClickListener { screen=target; render() }
            }; row.addView(view,LinearLayout.LayoutParams(0,dp(48),1f))
        }; container.addView(row)
    }
    @Suppress("SetJavaScriptEnabled")
    private fun terminalScreen() {
        val config=ServerConfig.load(this)
        if(config==null || !ServerState.running) { screen="dashboard"; render(); return }
        val top=LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL; setPadding(dp(16),0,dp(16),dp(8)); gravity=Gravity.CENTER_VERTICAL }
        val back=text("‹ 서버",16f,bold=true).apply { setPadding(dp(8),dp(12),dp(20),dp(12)); setOnClickListener { screen="dashboard"; render() } }
        top.addView(back); top.addView(text(if(config.mode==EngineMode.VM) "Ubuntu 시리얼 콘솔" else "Ubuntu 터미널",14f,muted)); container.addView(top)
        var ctrlIndicator: TextView?=null
        fun deliver(value: String) {
            val control=value.length==1 && terminalCtrl.getAndSet(false)
            val data=if(control) (value[0].uppercaseChar().code and 31).toChar().toString() else value
            if(control) handler.post { ctrlIndicator?.setTextColor(if(terminalCtrl.get()) green else Color.WHITE) }
            handler.post { link.send(data.toByteArray()) }
        }
        val view=TerminalWebView(this,::deliver).apply {
            setBackgroundColor(Color.rgb(16,28,32)); settings.javaScriptEnabled=true
            settings.allowFileAccess=false; settings.allowContentAccess=false; settings.domStorageEnabled=false
            settings.setSupportZoom(false); settings.saveFormData=false
            webViewClient=object: WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?)=true
            }
            addJavascriptInterface(object {
                @JavascriptInterface fun input(value: String) { deliver(value) }
                @JavascriptInterface fun resize(cols: Int,rows: Int) { handler.post { link.resize(cols,rows) } }
                @JavascriptInterface fun ready() { handler.post {
                    if(web===this@apply) { link.attach(); evaluateJavascript("fit()",null) }
                } }
            },"PhoneTerminal")
        }
        web=view; container.addView(view,LinearLayout.LayoutParams(-1,0,1f))
        val keys=LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL; setBackgroundColor(ink) }
        listOf("Ctrl" to "CTRL","Esc" to "\u001b","Tab" to "\t","↑" to "\u001b[A","↓" to "\u001b[B","←" to "\u001b[D","→" to "\u001b[C").forEach { (label,key) ->
            val b=text(label,14f,Color.WHITE,true).apply { gravity=Gravity.CENTER; setOnClickListener {
                if(key=="CTRL") { val armed=!terminalCtrl.get(); terminalCtrl.set(armed); setTextColor(if(armed) green else Color.WHITE) }
                else deliver(key)
                view.evaluateJavascript("term.focus()",null)
            } }
            if(key=="CTRL") ctrlIndicator=b
            keys.addView(b,LinearLayout.LayoutParams(0,dp(48),1f))
        }; container.addView(keys)
        view.loadUrl("file:///android_asset/terminal/index.html")
    }
    private fun writeTerminal(bytes: ByteArray) { web?.evaluateJavascript("window.writeBase64('${Base64.encodeToString(bytes,Base64.NO_WRAP)}')",null) }
    private fun detachTerminal() {
        terminalCtrl.set(false)
        link.detach()
        web?.removeJavascriptInterface("PhoneTerminal"); web?.destroy(); web=null
    }
    private fun updateState() {
        if(isDestroyed) return
        if(screen=="dashboard" && !ServerState.busy && ServerConfig.load(this)==null) {
            draft=Draft(); screen="setup"; render(); return
        }
        if(screen=="install" && !ServerState.busy && ServerConfig.load(this)!=null) { screen="dashboard"; render(); return }
        if(screen=="install" && !ServerState.busy && ServerState.status=="설치 실패" && logsView?.text.toString()!=ServerState.logs()) { render(); return }
        if (screen=="terminal" && !ServerState.running) { screen="dashboard"; render(); return }
        if (screen=="setup" && ServerState.busy && !ServerState.status.contains("삭제")) { screen="install"; render(); return }
        historyView?.text=ServerState.events
        statusView?.text=ServerState.status
        progressView?.apply { isIndeterminate=ServerState.progress<0; if(ServerState.progress>=0) progress=ServerState.progress }
        logsView?.text=ServerState.logs()
        if(screen in listOf("dashboard","memory")) {
            val tag="${ServerState.retryPending}:${ServerState.uptimeMode}:${ServerState.running}:${ServerState.sshReady}:${ServerState.busy}:${ServerConfig.load(this)?.memoryMb}"
            if(container.tag!=tag) { render(); container.tag=tag }
        }
    }
    private fun action(value: String, memoryMb: Int? = null) {
        if(value in listOf("START","INSTALL") && Build.VERSION.SDK_INT>=33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS),11)
        runCatching { startForegroundService(Intent(this,ServerService::class.java).setAction(value).apply {
            if(memoryMb!=null) putExtra("memoryMb",memoryMb)
        }) }.onFailure { message(it.message ?: "서비스를 시작할 수 없어요") }
    }
    private fun openSettings(intent: Intent) { runCatching { startActivity(intent) }.onFailure { message("이 기기에서는 해당 설정 화면을 열 수 없어요") } }
    private fun openUrl(url: String) { runCatching { startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(url))) }.onFailure { message("브라우저를 찾지 못했어요") } }
    private fun message(value: String) { Toast.makeText(this,value,Toast.LENGTH_LONG).show() }
    private fun gib(value: Long)=String.format(java.util.Locale.KOREA,"%.1f",value/1073741824.0)
    private fun navigateBack() {
        when {
            screen=="install" && ServerState.busy -> moveTaskToBack(true)
            screen !in listOf("setup","dashboard") -> { screen=if(ServerConfig.load(this)!=null) "dashboard" else "setup"; render() }
            screen=="setup" && draft.step>0 -> { draft.step--; render(); if(draft.step==1 && releases.isEmpty()) loadCatalog() }
            else -> moveTaskToBack(true)
        }
    }
}
