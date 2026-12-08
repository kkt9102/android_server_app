package dev.phoneserver.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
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
    private val monitor=object : Runnable {
        override fun run() {
            val config=ServerConfig.load(this@ServerService)
            if(ServerState.running && config!=null) {
                Thread {
                    val ready=Engine(this@ServerService).sshReady(config.port)
                    if(ready!=ServerState.sshReady) {
                        ServerState.sshReady=ready
                        ServerState.status=if(ready) "SSH 접속 가능" else "서버 실행 중 · SSH 응답 대기"
                        ServerState.changed(); updateNotification()
                    }
                }.start()
                ServerState.changed()
                handler.postDelayed(this,5000)
            }
        }
    }
    override fun onBind(intent: Intent?): IBinder?=null
    override fun onCreate() {
        super.onCreate()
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
                else if(ServerState.busy || ServerState.running) { request.password.fill('\u0000'); finishIfIdle() }
                else {
                    cancelled=false; ServerState.busy=true; acquireWake()
                    worker.execute {
                        try { Engine(this).install(request) { cancelled }; ServerState.log("Ubuntu 설치와 계정 설정을 완료했어요.") }
                        catch(e: Exception) { ServerState.status="설치 실패"; ServerState.log(e.message ?: "설치 오류") }
                        finally { request.password.fill('\u0000'); ServerState.busy=false; ServerState.progress=-1; ServerState.changed(); finishIfIdle() }
                    }
                }
            }
            "START" -> if(!ServerState.running && !ServerState.busy) {
                val config=ServerConfig.load(this)
                if(config==null) { ServerState.status="먼저 Ubuntu를 설치해 주세요"; finishIfIdle() }
                else {
                    try {
                        acquireWake(); closing=false
                        ServerState.running=true; ServerState.startedAt=android.os.SystemClock.elapsedRealtime()
                        ServerState.status=if(config.mode==EngineMode.VM) "Ubuntu 부팅 중 · 최초 부팅은 오래 걸릴 수 있어요" else "SSH 서버 시작 중"
                        ServerState.session=Engine(this).start(config) { code ->
                            ServerState.running=false; ServerState.sshReady=false
                            ServerState.terminal?.hangup(); ServerState.terminal=null
                            ServerState.status=if(closing || code==0) "서버 중지됨" else "서버 종료 · 코드 $code"
                            ServerState.log(ServerState.status)
                            ServerState.changed(); finishIfIdle()
                        }
                        handler.post(monitor)
                    } catch(e: Exception) {
                        ServerState.running=false; ServerState.status="시작 실패"; ServerState.log(e.message ?: "실행 오류"); finishIfIdle()
                    }
                }
            }
            "STOP" -> stopServer(false)
            "FORCE_STOP" -> stopServer(true)
            "DELETE", "SET_MEMORY" -> {
                try {
                    ServerMaintenance.requireStopped(ServerState.busy, ServerState.running,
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
        // No surprise restart after user stops the app; the dashboard shows the actual state.
        return START_NOT_STICKY
    }
    private fun stopServer(force: Boolean) {
        if(!ServerState.running) { finishIfIdle(); return }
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
        if(!ServerState.running && !ServerState.busy) {
            handler.removeCallbacks(monitor)
            if(wake?.isHeld==true) wake?.release()
            wake=null; stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
        }
    } }
    private fun notification(): Notification {
        val pending=PendingIntent.getActivity(this,0,Intent(this,MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this,"server").setSmallIcon(dev.phoneserver.app.R.drawable.ic_server)
            .setContentTitle("폰서버").setContentText(ServerState.status).setContentIntent(pending).setOngoing(true).build()
    }
    private fun updateNotification() { getSystemService(NotificationManager::class.java).notify(1,notification()) }
    override fun onDestroy() {
        cancelled=true; handler.removeCallbacksAndMessages(null)
        ServerState.terminal?.hangup(); ServerState.session?.terminate()
        if(wake?.isHeld==true) wake?.release()
        worker.shutdownNow(); super.onDestroy()
    }
}
