package com.asterlike.zapret2ui.vpn

import com.asterlike.zapret2ui.engine.QuicProfileFiles
import kotlinx.coroutines.delay
import com.asterlike.zapret2ui.engine.VpnProfile
import java.io.Closeable
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.TimeUnit

/** A separate native process isolates engine crashes and resets native state for every strategy. */
class NativeDpiProxy(
    private val executable: File,
    private val logFile: File,
    private val log: (String) -> Unit
) : Closeable {
    private var child: Process? = null
    private var reader: Thread? = null
    @Volatile private var closing = false
    val isRunning: Boolean get() = child?.isAlive == true

    suspend fun start(directory: File, profile: VpnProfile, readAsset: (String) -> ByteArray): Int {
        check(executable.canExecute()) { "Native DPI engine is missing or not executable" }
        val address = InetAddress.getByName("127.0.0.1")
        val port = ServerSocket(0, 1, address).use { it.localPort }
        logFile.parentFile?.mkdirs()
        logFile.writeText("")
        val arguments = QuicProfileFiles.command(port, directory, profile, readAsset)
        val process = ProcessBuilder(listOf(executable.absolutePath) + arguments).redirectErrorStream(true).start()
        child = process
        reader = Thread({
            try { process.inputStream.bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    if (logFile.length() < 1_048_576) logFile.appendText(line + "\n")
                }
            } } catch (error: Exception) { if (!closing) log("ByeDPI log: ${error.message}") }
        }, "byedpi-log").apply { isDaemon = true; start() }
        repeat(60) {
            check(process.isAlive) { "Native DPI engine exited: ${logFile.readText().takeLast(600)}" }
            val ready = runCatching {
                Socket(address, port).use { socket ->
                    socket.soTimeout = 500
                    socket.getOutputStream().write(byteArrayOf(5, 1, 0))
                    socket.getInputStream().read() == 5 && socket.getInputStream().read() == 0
                }
            }.getOrDefault(false)
            if (ready && process.isAlive) { log("ByeDPI 17.3 ready: ${profile.id}"); return port }
            delay(50)
        }
        error("Native DPI proxy did not become ready")
    }

    override fun close() {
        closing = true
        child?.let {
            it.destroy()
            if (!it.waitFor(1500, TimeUnit.MILLISECONDS)) {
                it.destroyForcibly()
                it.waitFor(1500, TimeUnit.MILLISECONDS)
            }
        }
        child = null
        reader?.join(1000)
        reader = null
    }
}
