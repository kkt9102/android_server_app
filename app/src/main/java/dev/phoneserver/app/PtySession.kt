package dev.phoneserver.app

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

object NativePty {
    init { System.loadLibrary("phoneserver") }
    external fun spawn(args: Array<String>, env: Array<String>, cwd: String): IntArray
    external fun read(fd: Int): ByteArray?
    external fun write(fd: Int, bytes: ByteArray)
    external fun resize(fd: Int, cols: Int, rows: Int)
    external fun waitFor(pid: Int): Int
    external fun signal(pid: Int, signal: Int)
    external fun close(fd: Int)
}

class PtySession(args: List<String>, env: Map<String, String>, cwd: String, private val onExit: (Int) -> Unit) {
    private val handle = NativePty.spawn(args.toTypedArray(), env.map { "${it.key}=${it.value}" }.toTypedArray(), cwd)
    val pid = handle[1]
    private val fd = handle[0]
    @Volatile var alive = true; private set
    private val chunks = ArrayDeque<ByteArray>()
    private var retained = 0
    private val input = Executors.newSingleThreadExecutor()
    val listeners = CopyOnWriteArrayList<(ByteArray) -> Unit>()
    init {
        check(pid > 0 && fd >= 0) { "터미널 프로세스를 시작할 수 없어요." }
        NativePty.resize(fd, 90, 28)
        Thread({
            try {
                while (alive) {
                    val data = NativePty.read(fd) ?: break
                    synchronized(chunks) {
                        chunks.addLast(data); retained += data.size
                        while (retained > 128*1024 && chunks.size > 1) retained -= chunks.removeFirst().size
                    }
                    listeners.forEach { it(data) }
                }
            } finally {
                val code = NativePty.waitFor(pid)
                synchronized(this) { alive = false; NativePty.close(fd) }
                input.shutdownNow()
                onExit(code)
            }
        }, "server-pty-$pid").start()
    }
    fun history(): List<ByteArray> = synchronized(chunks) { chunks.toList() }
    fun send(bytes: ByteArray) { if (alive && !input.isShutdown) runCatching { input.execute { synchronized(this) { if (alive) NativePty.write(fd, bytes) } } } }
    fun resize(cols: Int, rows: Int) { synchronized(this) { if (alive) NativePty.resize(fd, cols.coerceIn(10,300), rows.coerceIn(5,150)) } }
    fun terminate() { if (alive) NativePty.signal(pid, 15) }
    fun hangup() {
        if(alive) NativePty.signal(pid,1)
        Thread({ Thread.sleep(1500); if(alive) kill() },"terminal-close").start()
    }
    fun kill() { if (alive) NativePty.signal(pid, 9) }
}
