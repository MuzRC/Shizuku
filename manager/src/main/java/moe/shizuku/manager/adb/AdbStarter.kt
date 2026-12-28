package moe.shizuku.manager.adb

import android.Manifest.permission.WRITE_SECURE_SETTINGS
import android.content.pm.PackageManager
import android.content.Context
import android.provider.Settings
import android.widget.Toast
import java.io.EOFException
import java.net.SocketException
import java.net.SocketTimeoutException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.adb.AdbClient
import moe.shizuku.manager.adb.AdbKey
import moe.shizuku.manager.adb.PreferenceAdbKeyStore
import moe.shizuku.manager.starter.Starter
import moe.shizuku.manager.utils.ConnectionLogManager
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.utils.ShizukuStateMachine

object AdbStarter {
    suspend fun startAdb(context: Context, port: Int, log: ((String) -> Unit)? = null) {
        suspend fun AdbClient.runCommand(cmd: String) {
            command(cmd) {
                val out = String(it)
                ConnectionLogManager.logStarterOutput(ConnectionLogManager.lastStartTrigger, out)
                log?.invoke(out)
            }
        }

        try {
            ConnectionLogManager.logStart(
                ConnectionLogManager.lastStartTrigger,
                "AdbStarter.startAdb(port=$port, tcpMode=${ShizukuSettings.getTcpMode()}, tcpPort=${ShizukuSettings.getTcpPort()})"
            )
            ShizukuStateMachine.set(ShizukuStateMachine.State.STARTING)
            log?.invoke("Starting with wireless adb...\n")
        
            withContext(Dispatchers.IO) {
                val key = runCatching { AdbKey(PreferenceAdbKeyStore(ShizukuSettings.getPreferences()), "shizuku") }
                    .getOrElse {
                        if (it is CancellationException) throw it
                        else {
                            ConnectionLogManager.logError("ADB_KEY_ERROR", ConnectionLogManager.lastStartTrigger, it.message ?: it.javaClass.simpleName)
                            throw AdbKeyException(it)
                        }
                    }

                var activePort = port
                val tcpMode = ShizukuSettings.getTcpMode()
                val tcpPort = ShizukuSettings.getTcpPort()
                if (tcpMode && activePort != tcpPort) {
                    log?.invoke("Connecting on port $activePort...")

                    AdbClient("127.0.0.1", activePort, key).use { client ->
                        client.connect()

                        log?.invoke("Successfully connected on port $activePort...")
                        log?.invoke("\nRestarting in TCP mode port: $tcpPort")

                        activePort = tcpPort
                        ConnectionLogManager.logStart(ConnectionLogManager.lastStartTrigger, "Connected port $port; switching ADB to tcpip:$activePort")
                        runCatching {
                            client.command("tcpip:$activePort")
                        }.onFailure { if (it !is EOFException && it !is SocketException) throw it } // Expected when ADB restarts in TCP mode
                    }
                }
        
                log?.invoke("Connecting on port $activePort...")

                AdbClient("127.0.0.1", activePort, key).use { client ->
                    connectWithRetry(client)
                    ConnectionLogManager.logStart(ConnectionLogManager.lastStartTrigger, "Connected 127.0.0.1:$activePort; executing starter command")
                    log?.invoke("Successfully connected on port $activePort...\n")
                    client.runCommand("shell:${Starter.internalCommand}")
                }
            }
        } catch (e: Throwable) {
            if (e is CancellationException) {
                ConnectionLogManager.logError("ADB_CANCELLED", ConnectionLogManager.lastStartTrigger, "startAdb cancelled: ${e.message ?: "cancelled"}")
            } else {
                ConnectionLogManager.logError("ADB_CONNECT_FAIL", ConnectionLogManager.lastStartTrigger, "${e.javaClass.simpleName}: ${e.message ?: "no message"}")
            }
            throw e
        } finally {
            if (context.checkSelfPermission(WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED)
                Settings.Global.putInt(context.contentResolver, "adb_wifi_enabled", 0)
        }
    }

    suspend fun stopTcp(context: Context, port: Int) {
        ConnectionLogManager.recordStopTrigger("STOP_TCP", "Closing TCP port $port (switching to usb:)")
        runCatching {
            val cr = context.contentResolver
            if (context.checkSelfPermission(WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED) {
                Settings.Global.putInt(cr, Settings.Global.ADB_ENABLED, 1)
                Settings.Global.putLong(cr, "adb_allowed_connection_time", 0L)
            }
        
            val adbEnabled = Settings.Global.getInt(cr, Settings.Global.ADB_ENABLED, 0)
            if (adbEnabled == 0) {
                ConnectionLogManager.logError("STOP_TCP_FAIL", "STOP_TCP", "ADB_ENABLED is 0")
                throw IllegalStateException("ADB is not enabled")
            }

            ShizukuStateMachine.set(ShizukuStateMachine.State.STOPPING)
            val key = AdbKey(PreferenceAdbKeyStore(ShizukuSettings.getPreferences()), "shizuku")
            withContext(Dispatchers.IO) {
                AdbClient("127.0.0.1", port, key).use { client ->
                    connectWithRetry(client)
                    client.command("usb:")
                }
            }
        }.onFailure {
            ConnectionLogManager.logError("STOP_TCP_FAIL", "STOP_TCP", "${it.javaClass.simpleName}: ${it.message ?: "no message"}")
            if (EnvironmentUtils.getAdbTcpPort() > 0) {
                ShizukuStateMachine.update()
                withContext(Dispatchers.Main) {
                    val errorMsg = when (it) {
                        is AdbKeyException -> context.getString(R.string.adb_error_key_store)
                        else -> it.message
                    }
                    Toast.makeText(context, context.getString(R.string.adb_error_stop_tcp) + ". ${errorMsg}", Toast.LENGTH_LONG)
                        .show()
                }
            }
        }
    }

    private suspend fun connectWithRetry(client: AdbClient) {
        var delayTime = 0L
        val maxAttempts = 5
        for (attempt in 1..maxAttempts) {
            try {
                delay(delayTime)
                client.connect()
                break
            } catch (e: Exception) {
                if (e !is CancellationException) {
                    ConnectionLogManager.logError("ADB_RETRY", ConnectionLogManager.lastStartTrigger, "Connect attempt $attempt/$maxAttempts failed: ${e.javaClass.simpleName}: ${e.message ?: "no message"}")
                }
                if (
                    attempt == maxAttempts ||
                    e is CancellationException ||
                    e is SocketTimeoutException
                ) throw e
                delayTime += 1000
            }
        }
    }
}