package ir.onlywolf.vpn.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File

/** Supervised child process for a native core (Aether / Xray). */
class CoreProcess(
    private val source: LogSource,
    private val command: List<String>,
    private val workDir: File,
    private val env: Map<String, String> = emptyMap(),
) {
    @Volatile
    private var process: Process? = null

    val isAlive: Boolean get() = process?.isAlive == true

    fun start(scope: CoroutineScope) {
        workDir.mkdirs()
        val pb = ProcessBuilder(command)
            .directory(workDir)
            .redirectErrorStream(true)
            // Never leave a core waiting on an interactive prompt: stdin
            // is /dev/null, so any unanswered question fails fast and
            // visibly in the log instead of hanging the attempt forever.
            .redirectInput(ProcessBuilder.Redirect.from(java.io.File("/dev/null")))
        pb.environment().putAll(env)
        val p = pb.start()
        process = p
        LogBus.log(source, "started: ${command.joinToString(" ")}")
        scope.launch(Dispatchers.IO) {
            runCatching {
                p.inputStream.bufferedReader().forEachLine { line ->
                    LogBus.log(source, line)
                    // Surface Tor bootstrap progress clearly.
                    Regex("Bootstrapped (\\d+)%").find(line)?.let {
                        LogBus.log(source, "⏳ پیشرفت اتصال تور: ${it.groupValues[1]}%")
                    }
                }
            }
            val code = runCatching { p.waitFor() }.getOrNull()
            LogBus.log(source, "process exited (code=$code)")
        }
    }

    suspend fun awaitExit(timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (!isAlive) return true
            kotlinx.coroutines.delay(500)
        }
        return !isAlive
    }

    fun stop() {
        val p = process ?: return
        process = null
        runCatching { p.destroy() }
        // Wait briefly for the process to actually exit and free
        // its local SOCKS port. The old asynchronous kill let the
        // next Aether/Xray/Tor attempt start while the previous
        // core still held 1819/10808/9050, so the new core failed
        // to bind and the whole chain looked dead.
        runCatching {
            if (!p.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)) {
                p.destroyForcibly()
                p.waitFor(1, java.util.concurrent.TimeUnit.SECONDS)
            }
        }
    }
}
