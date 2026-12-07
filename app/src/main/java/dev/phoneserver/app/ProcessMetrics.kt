package dev.phoneserver.app

import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.util.concurrent.TimeUnit

/** Measures only app-owned runtime processes; no device-wide /proc enumeration. */
class ProcessMetrics {
    private var previousTicks=0L
    private var previousTime=0L
    private var previousRoot=-1
    data class Sample(val cpu: Double?,val rssBytes: Long,val processCount: Int)
    @Synchronized fun sample(rootPid: Int, terminalPid: Int?): Sample? = runCatching {
        val ids=linkedSetOf<Int>()
        fun visit(pid: Int) {
            if(pid<=0 || !ids.add(pid) || ids.size>256) return
            runCatching { File("/proc/$pid/task/$pid/children").readText().trim().split(Regex("\\s+")).mapNotNull { it.toIntOrNull() }.forEach { visit(it) } }
        }
        visit(rootPid); terminalPid?.let { visit(it) }
        // Some Android kernels omit /proc/.../children. ps can still report
        // this UID's processes without exposing other apps' command lines.
        if(!File("/proc/$rootPid/task/$rootPid/children").exists()) {
            val ps=ProcessBuilder("/system/bin/ps","-A","-o","PID,PPID,UID").start()
            try {
                if(ps.waitFor(1500,TimeUnit.MILLISECONDS)) {
                    val rows=ps.inputStream.bufferedReader().readLines().mapNotNull { line ->
                        val values=line.trim().split(Regex("\\s+")).mapNotNull { it.toIntOrNull() }
                        values.takeIf { it.size==3 && it[2]==Os.getuid() }
                    }
                    var expanded=true
                    while(expanded && ids.size<256) {
                        expanded=false
                        rows.forEach { if(it[1] in ids && ids.add(it[0])) expanded=true }
                    }
                }
            } finally { if(ps.isAlive) ps.destroyForcibly() }
        }
        val stats=ids.mapNotNull { pid -> runCatching { parse(File("/proc/$pid/stat").readText()) }.getOrNull() }
        check(stats.isNotEmpty())
        val ticks=stats.sumOf { it.first }
        val rss=stats.sumOf { it.second }*Os.sysconf(OsConstants._SC_PAGESIZE)
        val now=SystemClock.elapsedRealtime()
        val hz=Os.sysconf(OsConstants._SC_CLK_TCK)
        val cpu=if(previousTime>0 && previousRoot==rootPid && ticks>=previousTicks && now>previousTime)
            (ticks-previousTicks)*100000.0/(hz*(now-previousTime)) else null
        previousTime=now; previousTicks=ticks; previousRoot=rootPid
        Sample(cpu,rss,stats.size)
    }.getOrNull()
    companion object {
        fun parse(stat: String): Pair<Long,Long> {
            val fields=stat.substringAfterLast(") ").trim().split(Regex("\\s+"))
            return (fields[11].toLong()+fields[12].toLong()) to fields[21].toLong()
        }
    }
}
