package com.v2ray.ang.core

import android.content.Context
import com.v2ray.ang.AppConfig
import com.v2ray.ang.handler.CamoManager
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch
import java.io.File

/**
 * Siberia Connect CAMO: the CAMO client (libcamo.so, built from camo/ by compile-camo.sh) as a child process of the
 * core's process, for the CAMO profile that is about to run. It listens on 127.0.0.1:<profile port>; Xray's SOCKS
 * outbound goes there. Owned by [CoreServiceManager] (shared by VPN, proxy-only and root modes), started with the core
 * and stopped with it. The app's own package is excluded from the VPN, so the child's connections to the CAMO node do
 * not loop through the tunnel.
 *
 * [start] only spawns the process (no waiting for the port): Xray dials the SOCKS port lazily and the Go client binds it
 * within tens of milliseconds; the client itself retries the bind while a previous instance is still exiting.
 */
class CamoSidecar {
    private var process: Process? = null
    private val outputScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Starts the client for CAMO profile [guid]. False if its config or the binary is missing or the spawn failed. */
    fun start(context: Context, guid: String): Boolean {
        stop()
        val config = CamoManager.configFile(context, guid)
        val bin = File(context.applicationInfo.nativeLibraryDir, "libcamo.so")
        if (!config.isFile || !bin.canExecute()) {
            LogUtil.e(AppConfig.TAG, "CAMO: start skipped, config=${config.isFile} binary=${bin.canExecute()}")
            return false
        }
        return try {
            val p = ProcessBuilder(bin.absolutePath, "--config", config.absolutePath, "--watch-stdin")
                .redirectErrorStream(true)
                .directory(context.filesDir)
                .start()
            process = p
            outputScope.launch {
                // Only lifecycle lines go to the log: per-connection lines carry the sites the user opens.
                runCatching {
                    p.inputStream.bufferedReader().forEachLine { line ->
                        if (KEEP.any { line.contains(it) }) LogUtil.i(AppConfig.TAG, "CAMO: ${line.substringAfter(' ').substringAfter(' ')}")
                    }
                }
            }
            LogUtil.i(AppConfig.TAG, "CAMO: client started")
            true
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "CAMO: failed to start the client", e)
            process = null
            false
        }
    }

    /** Stops the client if running; repeated calls are no-ops. Closing stdin makes it exit (--watch-stdin). */
    fun stop() {
        val p = process ?: return
        process = null
        runCatching { p.outputStream.close() }
        p.destroy()
        outputScope.coroutineContext.cancelChildren()
        LogUtil.i(AppConfig.TAG, "CAMO: client stopped")
    }

    private companion object {
        val KEEP = listOf("SOCKS5 on", "switching", "exiting", "error")
    }
}
