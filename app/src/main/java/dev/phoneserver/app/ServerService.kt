package dev.phoneserver.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.IntentFilter
import android.os.BatteryManager
import android.content.Intent
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import java.io.File
import java.util.concurrent.Executors

class ServerService : Service() {
    private val worker=Executors.newSingleThreadExecutor()
    private val handler=Handler(Looper.getMainLooper())
    private var wake: PowerManager.WakeLock?=null
    @Volatile private var cancelled=false
    private var closing=false
    private val policy by lazy { Recovery(this) }
    private val endpoint by lazy { ServerEndpoint(this, policy) }
    private var pending: Boolean
        get() = ServerState.retryPending
        set(value) { ServerState.retryPending = value }
    private var misses = 0
    private var healthySince = 0L
    private var recoveringListener = false
    private val retry = Runnable {
        pending = false
        if (policy.resume && !closing && !ServerState.running && !ServerState.busy) launchServer()
        else finishIfIdle()
    }
    private fun scheduleRecovery(reason: String) {
        if (pending) return
        val delay = if (policy.resume && !closing) policy.nextDelay() else null
        if (delay == null) {
            if (policy.wanted) {
                policy.want(false)
                ServerState.status = "복구 중단 · 서버를 확인하세요"
                policy.record("$reason · 재시도 한도 도달")
            }
            finishIfIdle()
            return
        }
        pending = true
        acquireWake()
        ServerState.status = "$reason · ${delay/1000}초 후 재시도"
        policy.record(ServerState.status)
        handler.postDelayed(retry, delay)
        updateNotification()
    }
    private fun launchServer() {
        val config = ServerConfig.load(this)
        if (config == null) { policy.want(false); finishIfIdle(); return }
        closing = false
        recoveringListener = false
        misses = 0
        healthySince = 0L
        try {
            acquireWake()
            ServerState.startedAt = android.os.SystemClock.elapsedRealtime()
            ServerState.status = if(config.mode==EngineMode.VM) "Ubuntu 부팅 중 · 최초 부팅은 오래 걸릴 수 있어요" else "SSH 서버 시작 중"
            ServerState.session = Engine(this).start(config) { code -> handler.post {
                if (cancelled) return@post
                handler.removeCallbacks(monitor)
                endpoint.detach()
                ServerState.running=false
                ServerState.sshReady=false
                ServerState.session=null
                ServerState.terminal?.hangup()
                val normal = closing || (config.mode == EngineMode.VM && code == 0)
                ServerState.status = if (normal) "서버 중지됨" else "서버 종료 · 코드 $code"
                policy.record(ServerState.status)
                if (normal) { policy.want(false); finishIfIdle() }
                else scheduleRecovery(if (recoveringListener) "SSH 무응답" else "엔진 종료")
                ServerState.changed()
            } }
            if(config.mode==EngineMode.PROOT) {
                val current=ServerState.session
                val events=LoginEvents { event -> handler.post {
                    if(current===ServerState.session) {
                        policy.record(event)
                        val manager=getSystemService(NotificationManager::class.java)
                        if(manager.areNotificationsEnabled()) {
                            manager.createNotificationChannel(NotificationChannel("ssh-events","SSH 접속 알림",NotificationManager.IMPORTANCE_DEFAULT))
                            val alert=Notification.Builder(this,"ssh-events")
                                .setSmallIcon(dev.phoneserver.app.R.drawable.ic_server)
                                .setVisibility(Notification.VISIBILITY_PRIVATE).setAutoCancel(true)
                                .setContentTitle("Re:Phone · SSH").setContentText(event).build()
                            runCatching { manager.notify(2,alert) }
                        }
                    }
                } }
                current?.listeners?.add { events.consume(it,android.os.SystemClock.elapsedRealtime()) }
            }
            ServerState.running=true
            handler.post(monitor)
            ServerState.changed()
            updateNotification()
        } catch (_: Exception) {
            ServerState.running=false
            ServerState.status="시작 실패"
            policy.record(ServerState.status)
            scheduleRecovery("시작 실패")
        }
    }
    private val monitor = object : Runnable {
        override fun run() {
            val config = ServerConfig.load(this@ServerService) ?: return
            val session = ServerState.session ?: return
            if (!ServerState.running || closing) return
            Thread {
                val ready = Engine(this@ServerService).sshReady(config.port,ServerState.listenAddress)
                handler.post {
                    if (session !== ServerState.session || closing || cancelled) return@post
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (ready) {
                        misses = 0
                        if (healthySince == 0L) healthySince = now
                        if (now - healthySince >= 300000L) policy.stable()
                    } else {
                        healthySince = 0L
                        if (++misses == 6) policy.record("SSH 6회 연속 무응답")
                    }
                    if (ready != ServerState.sshReady) {
                        ServerState.sshReady = ready
                        ServerState.status = if (ready) (if(ServerState.listenAddress=="127.0.0.1") "서버 실행 중 · 이 폰에서만" else "SSH 접속 가능") else "서버 실행 중 · SSH 응답 대기"
                        policy.record(ServerState.status)
                        updateNotification()
                    }
                    if (policy.enabled && RetryPolicy.restartListener(config.mode, misses, closing)) {
                        recoveringListener = true
                        session.terminate()
                        handler.postDelayed({
                            if (session === ServerState.session && session.alive && recoveringListener && !closing) session.kill()
                        }, 5000)
                    } else handler.postDelayed(this, 5000)
                }
            }.start()
        }
    }
    override fun onBind(intent: Intent?): IBinder = endpoint.binder
    override fun onUnbind(intent: Intent?): Boolean { endpoint.disconnect(); return false }
    private val temperatureTask = object : Runnable {
        override fun run() {
            if (ServerState.running && ServerConfig.load(this@ServerService)?.mode == EngineMode.PROOT) {
                runCatching {
                    val battery = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                    val value = battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
                    if (value != null && value in -300..900) {
                        val dir = File(filesDir, "phone-metrics")
                        val temp = File.createTempFile("battery", ".tmp", dir)
                        try {
                            temp.writeText(value.toString())
                            temp.renameTo(File(dir, "battery_temp"))
                        } finally {
                            temp.delete()
                        }
                    }
                }
            }
            handler.postDelayed(this, 30000L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        handler.post(temperatureTask)
        if (ServerConfig.load(this)!=null && !ServerState.running && !ServerState.busy) ServerState.status="서버 중지됨"
        ServerState.listeners.add(endpoint.changed)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("server","개인 서버 실행 상태",NotificationManager.IMPORTANCE_LOW))
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(1,notification())
        when(intent?.action) {
            "INSTALL" -> {
                val request=ServerState.installRequest
                ServerState.installRequest=null
                if(request==null) finishIfIdle()
                else if(ServerState.busy || ServerState.running || pending) { request.password.fill('\u0000'); finishIfIdle() }
                else {
                    cancelled=false; ServerState.busy=true; acquireWake()
                    worker.execute {
                        try { Engine(this).install(request) { cancelled }; ServerState.log("Ubuntu 설치와 계정 설정을 완료했어요.") }
                        catch(e: Exception) { ServerState.status="설치 실패"; ServerState.log(e.message ?: "설치 오류") }
                        finally { request.password.fill('\u0000'); ServerState.busy=false; ServerState.progress=-1; ServerState.changed(); finishIfIdle() }
                    }
                }
            }
            "ENABLE", "DISABLE" -> {
                val on = intent.action == "ENABLE"
                policy.configure(on, ServerState.running && !closing)
                policy.record(if (on) "24시간 운영 켜짐" else "24시간 운영 꺼짐")
                if (!on && pending) { cancelRetry(); ServerState.status="복구 취소됨" }
                finishIfIdle()
            }
            "START" -> if (!ServerState.running && !ServerState.busy) {
                cancelRetry()
                policy.want(true)
                launchServer()
            }
            null, "RESUME" -> if (!ServerState.running && !ServerState.busy && !pending) {
                closing = false
                if (policy.resume) scheduleRecovery(if (intent==null) "서비스 재생성" else "재부팅 또는 앱 업데이트")
                else finishIfIdle()
            }
            "STOP" -> stopServer(false)
            "FORCE_STOP" -> stopServer(true)
            "DELETE", "SET_MEMORY" -> {
                try {
                    ServerMaintenance.requireStopped(ServerState.busy || pending, ServerState.running,
                        ServerState.session?.alive == true, ServerState.terminal?.alive == true)
                    if (intent.action == "SET_MEMORY") {
                        val config = ServerConfig.load(this) ?: error("설치된 서버가 없어요.")
                        check(config.mode == EngineMode.VM) { "가상머신에서만 메모리를 변경할 수 있어요." }
                        val memory = intent.getIntExtra("memoryMb", 0)
                        val info = android.app.ActivityManager.MemoryInfo().also {
                            getSystemService(android.app.ActivityManager::class.java).getMemoryInfo(it)
                        }
                        check(memory in ServerMaintenance.memoryOptions(info.totalMem)) { "이 기기에서 선택할 수 없는 메모리 값이에요." }
                        config.copy(memoryMb = memory).save(this)
                        ServerState.status = "메모리 ${memory}MB 저장됨 · 다음 서버 시작부터 적용"
                        ServerState.log(ServerState.status)
                        finishIfIdle()
                    } else {
                        ServerState.busy = true; acquireWake()
                        ServerState.status = "서버 데이터 완전 삭제 중"
                        worker.execute {
                            try {
                                ServerStorage(filesDir).delete()
                                policy.clear()
                                ServerState.session = null; ServerState.terminal = null
                                ServerState.sshReady = false; ServerState.startedAt = 0
                                ServerState.status = "서버 삭제 완료 · 새로 설치할 수 있어요"
                                ServerState.clearLogs()
                                ServerState.log(ServerState.status)
                            } catch (e: Exception) {
                                ServerState.status = "삭제 실패 · 남은 데이터 삭제를 다시 시도해 주세요"
                                ServerState.log(e.message ?: "삭제 오류")
                            } finally {
                                ServerState.busy = false; ServerState.changed(); finishIfIdle()
                            }
                        }
                    }
                } catch (e: Exception) {
                    ServerState.log(e.message ?: "작업을 진행할 수 없어요."); finishIfIdle()
                }
            }
        }
        ServerState.changed(); updateNotification()
        return if (policy.wanted) START_STICKY else START_NOT_STICKY
    }
    private fun cancelRetry() {
        handler.removeCallbacks(retry)
        pending=false
    }
    private fun stopServer(force: Boolean) {
        policy.want(false)
        cancelRetry()
        ServerState.status="서버 중지됨"
        if(!ServerState.running) { finishIfIdle(); return }
        ServerState.status="서버 중지 중"
        closing=true
        if(force) { ServerState.session?.kill(); return }
        if(ServerConfig.load(this)?.mode==EngineMode.VM) {
            worker.execute {
                runCatching {
                    LocalSocket().use { socket ->
                        socket.connect(LocalSocketAddress(File(filesDir,"qmp.sock").path,LocalSocketAddress.Namespace.FILESYSTEM))
                        socket.soTimeout=3000
                        val input=socket.inputStream.bufferedReader()
                        input.readLine()
                        socket.outputStream.write("{\"execute\":\"qmp_capabilities\"}\n".toByteArray()); socket.outputStream.flush()
                        while(true) { val line=input.readLine() ?: error("QMP 연결 종료"); if(line.contains("return")) break }
                        socket.outputStream.write("{\"execute\":\"system_powerdown\"}\n".toByteArray()); socket.outputStream.flush()
                    }
                    ServerState.status="Ubuntu 종료 요청됨 · 디스크 저장 완료를 기다리는 중"
                }.onFailure { ServerState.status="종료 요청 실패 · 터미널에서 poweroff 실행 또는 강제 중지 선택" }
                ServerState.changed()
            }
        } else { ServerState.terminal?.hangup(); ServerState.session?.terminate() }
    }
    private fun acquireWake() {
        if(wake?.isHeld!=true) wake=getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"PhoneServer:runtime").apply { acquire() }
    }
    private fun finishIfIdle() { handler.post {
        if(!ServerState.running && !ServerState.busy && !pending) {
            handler.removeCallbacks(monitor)
            if(wake?.isHeld==true) wake?.release()
            wake=null; stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
        }
    } }
    private fun notification(): Notification {
        val pending=PendingIntent.getActivity(this,0,Intent(this,MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this,"server").setSmallIcon(dev.phoneserver.app.R.drawable.ic_server)
            .setContentTitle("Re:Phone").setContentText(ServerState.status).setContentIntent(pending).setOngoing(true).build()
    }
    private fun updateNotification() { getSystemService(NotificationManager::class.java).notify(1,notification()) }
    override fun onDestroy() {
        cancelRetry()
        ServerState.listeners.remove(endpoint.changed)
        endpoint.destroy()
        cancelled=true; handler.removeCallbacksAndMessages(null)
        ServerState.terminal?.hangup(); ServerState.session?.terminate()
        if(wake?.isHeld==true) wake?.release()
        worker.shutdownNow(); super.onDestroy()
    }
}
