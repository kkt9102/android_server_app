package dev.phoneserver.app

import android.content.Context
import android.os.Build
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

enum class EngineMode(val title: String) {
    PROOT("Ubuntu 간편 설치"), VM("Ubuntu 가상머신")
}

data class UbuntuRelease(val version: String, val fileName: String, val baseUrl: String, val sha256: String)

data class ServerConfig(val mode: EngineMode, val version: String, val port: Int, val memoryMb: Int = 2048,
    val access: SshAccess = SshAccess.LOCAL, val address: String = "", val publicKey: String = "",
    val migrated: Boolean = false) {
    fun save(context: Context) {
        val data = JSONObject().put("mode", mode.name).put("version", version).put("port", port).put("memoryMb", memoryMb)
        data.put("access",access.name).put("address",address).put("publicKey",publicKey).put("migrated",migrated)
        android.util.AtomicFile(File(context.filesDir, "server.json")).let { atomic ->
            val out = atomic.startWrite()
            try { out.write(data.toString().toByteArray()); atomic.finishWrite(out) }
            catch (e: Exception) { atomic.failWrite(out); throw e }
        }
    }
    companion object {
        fun load(context: Context): ServerConfig? = runCatching {
            val j = JSONObject(File(context.filesDir, "server.json").readText())
            ServerConfig(EngineMode.valueOf(j.getString("mode")), j.getString("version"), j.getInt("port"), j.optInt("memoryMb", 2048),
                SshAccess.saved(if(j.has("access")) j.optString("access") else null), j.optString("address"),
                j.optString("publicKey"), j.optBoolean("migrated", !j.has("access")))
        }.getOrNull()
    }
}

data class InstallRequest(val release: UbuntuRelease, val config: ServerConfig, val password: CharArray)

object ServerState {
    @Volatile var listenAddress = ""
    var enginePid = 0
    var shellPid = 0
    var retryPending = false
    var uptimeMode = false
    var events = ""
    var remoteLog: String? = null
    @Volatile var status = "서버가 설치되지 않았어요"
    @Volatile var busy = false
    @Volatile var running = false
    @Volatile var sshReady = false
    @Volatile var progress = -1
    @Volatile var startedAt = 0L
    @Volatile var session: PtySession? = null
    @Volatile var terminal: PtySession? = null
    @Volatile var installRequest: InstallRequest? = null
    val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val messages = ArrayDeque<String>()
    @Synchronized fun log(message: String) {
        messages.addLast(message.take(1500))
        while (messages.size > 100) messages.removeFirst()
        changed()
    }
    @Synchronized fun logs() = remoteLog ?: messages.joinToString("\n")
    @Synchronized fun clearLogs() { messages.clear() }
    fun changed() { listeners.forEach { it() } }
}

object Validation {
    fun port(text: String): Int = text.toIntOrNull()?.takeIf { it in 1024..65535 }
        ?: throw IllegalArgumentException("SSH 포트는 1024~65535 사이 숫자로 입력해 주세요.")
    fun password(value: String) {
        require(value.length >= 12) { "비밀번호는 12자 이상 입력해 주세요." }
        require(value.none { it == '\n' || it == '\r' || it == '\u0000' }) { "비밀번호에는 줄바꿈을 사용할 수 없어요." }
    }
    fun arm64() = Build.SUPPORTED_ABIS.contains("arm64-v8a")
}
