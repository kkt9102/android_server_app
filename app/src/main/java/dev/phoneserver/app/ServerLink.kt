package dev.phoneserver.app

import android.content.*
import android.os.*

private const val WATCH = 1
private const val STATE = 2
private const val ATTACH = 3
private const val DETACH = 4
private const val OUTPUT = 5
private const val INPUT = 6
private const val SIZE = 7
private const val PREPARE = 8
private const val ACCEPTED = 9
private const val SAVE_ACCESS = 10
private const val ACCESS_RESULT = 11

private fun Messenger?.postMessage(kind: Int, body: Bundle = Bundle(), reply: Messenger? = null) =
    runCatching {
        requireNotNull(this).send(Message.obtain(null, kind).also { it.data = body; it.replyTo = reply })
    }.isSuccess

// Private Binder channel. The Activity owns WebView and never owns the engine.
class ServerLink(private val activity: MainActivity, private val output: (ByteArray) -> Unit,
                 private val install: () -> Unit) : ServiceConnection {
    var synchronizedState = false
        private set
    private var remote: Messenger? = null
    private var attached = false
    private var cols = 90
    private var rows = 28
    var accessResult: ((Boolean) -> Unit)? = null
    fun saveAccess(config: ServerConfig) = remote.postMessage(SAVE_ACCESS, Bundle().apply {
        putString("access",config.access.name)
        putString("address",config.address)
        putString("publicKey",config.publicKey)
        putString("engine",config.mode.name)
    },inbox)

    private val inbox = Messenger(Handler(Looper.getMainLooper()) { msg ->
        val b = msg.data
        when (msg.what) {
            STATE -> with(ServerState) {
                synchronizedState = true
                status = b.getString("status").orEmpty()
                running = b.getBoolean("running")
                busy = b.getBoolean("busy")
                listenAddress = b.getString("listen").orEmpty()
                sshReady = b.getBoolean("ssh")
                startedAt = b.getLong("since")
                progress = b.getInt("progress")
                enginePid = b.getInt("pid")
                shellPid = b.getInt("shell")
                retryPending = b.getBoolean("retry")
                uptimeMode = b.getBoolean("mode")
                events = b.getString("events").orEmpty()
                remoteLog = b.getString("log").orEmpty()
                changed()
            }
            OUTPUT -> if (attached) b.getByteArray("bytes")?.let(output)
            ACCESS_RESULT -> accessResult?.invoke(b.getBoolean("saved"))
            ACCEPTED -> if (!activity.isDestroyed) install()
        }
        true
    })
    fun bind() { activity.bindService(Intent(activity, ServerService::class.java), this, Context.BIND_AUTO_CREATE) }
    fun close() { detach(); activity.unbindService(this); remote = null }
    override fun onServiceConnected(name: ComponentName, binder: IBinder) {
        remote = Messenger(binder)
        remote.postMessage(WATCH, reply = inbox)
        if (attached) attach()
    }
    override fun onServiceDisconnected(name: ComponentName) {
        remote = null
        synchronizedState = false
        ServerState.status = "서버 상태 다시 확인 중"
        ServerState.running = false
        ServerState.sshReady = false
        ServerState.changed()
    }
    fun attach() { attached = true; remote.postMessage(ATTACH, reply = inbox); resize(cols, rows) }
    fun detach() { if (attached) remote.postMessage(DETACH, reply = inbox); attached = false }
    fun send(bytes: ByteArray) {
        for (offset in bytes.indices step 8192)
            remote.postMessage(INPUT, Bundle().apply { putByteArray("bytes", bytes.copyOfRange(offset, minOf(offset+8192, bytes.size))) }, inbox)
    }
    fun resize(cols: Int, rows: Int) {
        this.cols = cols; this.rows = rows
        remote.postMessage(SIZE, Bundle().apply { putInt("cols", cols); putInt("rows", rows) }, inbox)
    }
    fun prepare(r: InstallRequest): Boolean = try {
        remote.postMessage(PREPARE, Bundle().apply {
            putString("version", r.release.version); putString("file", r.release.fileName)
            putString("url", r.release.baseUrl); putString("sha", r.release.sha256)
            putString("mode", r.config.mode.name); putInt("port", r.config.port)
            putString("key",r.config.publicKey); putInt("memory", r.config.memoryMb); putCharArray("password", r.password)
        }, inbox)
    } finally { r.password.fill(0.toChar()) }
}

class ServerEndpoint(private val service: ServerService, private val policy: Recovery) {
    private val main = Handler(Looper.getMainLooper())
    private var client: Messenger? = null
    private var terminal: PtySession? = null
    private var listener: ((ByteArray) -> Unit)? = null
    private val publish = Runnable {
        with(ServerState) {
            client.postMessage(STATE, Bundle().apply {
                putString("status", status); putBoolean("running", running); putBoolean("busy", busy)
                putString("listen", listenAddress); putBoolean("ssh", sshReady); putLong("since", startedAt); putInt("progress", progress)
                putInt("pid", session?.pid ?: 0); putInt("shell", ServerState.terminal?.takeIf { it.alive }?.pid ?: 0)
                putBoolean("retry", retryPending)
                putBoolean("mode", policy.enabled); putString("events", policy.history)
                putString("log", logs().takeLast(24000))
            })
        }
    }
    val changed: () -> Unit = { if (!main.hasCallbacks(publish)) main.post(publish) }
    fun detach() {
        listener?.let { terminal?.listeners?.remove(it) }
        listener = null; terminal = null
    }
    fun disconnect() { detach(); client = null }
    fun destroy() {
        disconnect()
        main.removeCallbacksAndMessages(null)
        ServerState.installRequest?.password?.fill(0.toChar())
        ServerState.installRequest = null
    }
    private fun attach(target: Messenger) {
        detach()
        if (!ServerState.running) return
        val session = if (ServerConfig.load(service)?.mode == EngineMode.VM) ServerState.session else {
            if (ServerState.terminal?.alive != true) {
                ServerState.terminal = runCatching {
                    Engine(service).openTerminal { ServerState.log("터미널 종료") }
                }.getOrNull()
            }
            ServerState.terminal
        }
        if (session == null) { ServerState.log("터미널 시작 실패"); return }
        terminal = session
        changed()
        val send: (ByteArray) -> Unit = { bytes ->
            if (!target.postMessage(OUTPUT, Bundle().apply { putByteArray("bytes", bytes) }))
                main.post { if (client == target && !target.binder.isBinderAlive) disconnect() }
        }
        listener = send
        session.listeners.add(send)
        session.history().forEach(send)
    }
    val binder = Messenger(Handler(Looper.getMainLooper()) { msg ->
        val target = msg.replyTo ?: return@Handler true
        if (msg.what == WATCH) { disconnect(); client = target; changed() }
        if (target != client) return@Handler true
        val b = msg.data
        when (msg.what) {
            ATTACH -> attach(target)
            DETACH -> detach()
            INPUT -> b.getByteArray("bytes")?.let { terminal?.send(it) }
            SIZE -> terminal?.resize(b.getInt("cols"), b.getInt("rows"))
            SAVE_ACCESS -> {
                val saved = runCatching {
                    check(!ServerState.busy && !ServerState.retryPending)
                    val config = requireNotNull(ServerConfig.load(service))
                    check(config.mode.name == b.getString("engine"))
                    val scope = SshAccess.valueOf(requireNotNull(b.getString("access")))
                    val address = b.getString("address").orEmpty()
                    val key = b.getString("publicKey").orEmpty()
                    when(scope) {
                        SshAccess.LEGACY -> check(config.migrated)
                        SshAccess.LOCAL -> check(address.isEmpty())
                        else -> {
                            check(address in scope.addresses(service))
                            if(config.mode == EngineMode.PROOT) check(SshKeys.parse(key) == key)
                            else check(scope == SshAccess.VPN)
                        }
                    }
                    config.copy(access=scope,address=address,
                        publicKey=if(config.mode==EngineMode.VM) config.publicKey else key).save(service)
                    ServerState.log("SSH 설정 저장 · 다음 시작부터 ${scope.label}")
                }.isSuccess
                target.postMessage(ACCESS_RESULT,Bundle().apply { putBoolean("saved",saved) })
            }
            PREPARE -> {
                val release = UbuntuRelease(b.getString("version")!!, b.getString("file")!!, b.getString("url")!!, b.getString("sha")!!)
                val config = ServerConfig(EngineMode.valueOf(b.getString("mode")!!), release.version, b.getInt("port"), b.getInt("memory"), publicKey=b.getString("key").orEmpty())
                val request = InstallRequest(release, config, b.getCharArray("password")!!)
                ServerState.installRequest?.password?.fill(0.toChar())
                ServerState.installRequest = request
                main.postDelayed({
                    if (ServerState.installRequest === request) {
                        request.password.fill(0.toChar()); ServerState.installRequest = null
                    }
                }, 15000)
                target.postMessage(ACCEPTED)
            }
        }
        true
    }).binder
}
