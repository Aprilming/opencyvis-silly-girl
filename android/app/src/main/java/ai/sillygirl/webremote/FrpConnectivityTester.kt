package ai.sillygirl.webremote

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.Socket
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Verifies end-to-end FRP connectivity:
 * 1. DNS resolution & TCP reachability to `serverAddr:serverPort` (measuring RTT).
 * 2. Real `frpc` login/auth + proxy registration handshake against `frps`.
 */
class FrpConnectivityTester(
    private val context: Context,
    private val tcpProbe: (host: String, port: Int, timeoutMs: Int) -> Long = ::defaultTcpProbe,
    private val frpHandshakeProbe: ((FrpConfig, Int) -> HandshakeResult)? = null,
) {

    data class HandshakeResult(
        val success: Boolean,
        val errorMessage: String? = null,
    )

    data class Result(
        val success: Boolean,
        val tcpReachable: Boolean,
        val tcpLatencyMs: Long?,
        val handshakeVerified: Boolean,
        val validationError: FrpConfig.ValidationError? = null,
        val errorMessage: String? = null,
    )

    companion object {
        private const val TCP_TIMEOUT_MS = 5000
        private const val HANDSHAKE_TIMEOUT_MS = 8000

        fun defaultTcpProbe(host: String, port: Int, timeoutMs: Int): Long {
            val startNs = System.nanoTime()
            Socket().use { socket ->
                socket.connect(InetSocketAddress(host, port), timeoutMs)
            }
            return ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
        }
    }

    suspend fun test(
        config: FrpConfig,
        alreadyConnectedSameConfig: Boolean = false,
    ): Result = withContext(Dispatchers.IO) {
        val validation = config.validate()
        if (validation != null) {
            return@withContext Result(
                success = false,
                tcpReachable = false,
                tcpLatencyMs = null,
                handshakeVerified = false,
                validationError = validation,
            )
        }

        val latencyMs = try {
            tcpProbe(config.serverAddr.trim(), config.serverPort, TCP_TIMEOUT_MS)
        } catch (e: Exception) {
            return@withContext Result(
                success = false,
                tcpReachable = false,
                tcpLatencyMs = null,
                handshakeVerified = false,
                errorMessage = e.message ?: e.javaClass.simpleName,
            )
        }

        if (alreadyConnectedSameConfig) {
            return@withContext Result(
                success = true,
                tcpReachable = true,
                tcpLatencyMs = latencyMs,
                handshakeVerified = true,
            )
        }

        val handshake = frpHandshakeProbe?.invoke(config, HANDSHAKE_TIMEOUT_MS)
            ?: runFrpcHandshake(config, HANDSHAKE_TIMEOUT_MS)

        Result(
            success = handshake.success,
            tcpReachable = true,
            tcpLatencyMs = latencyMs,
            handshakeVerified = handshake.success,
            errorMessage = handshake.errorMessage,
        )
    }

    private fun runFrpcHandshake(config: FrpConfig, timeoutMs: Int): HandshakeResult {
        val binary = FrpClientManager.resolveBinary(context)
            ?: return HandshakeResult(
                success = false,
                errorMessage = "frpc binary not found",
            )

        val tempConfig = File(
            context.cacheDir,
            "frpc-test-${UUID.randomUUID()}.toml"
        )
        var proc: Process? = null
        try {
            tempConfig.writeText(config.toToml(loginFailExit = true), Charsets.UTF_8)
            proc = ProcessBuilder(binary.absolutePath, "-c", tempConfig.absolutePath)
                .redirectErrorStream(true)
                .start()

            var matchedSuccess = false
            var extractedError: String? = null
            val lastLines = ArrayDeque<String>(8)

            val readerThread = Thread {
                try {
                    BufferedReader(InputStreamReader(proc.inputStream, Charsets.UTF_8)).use { reader ->
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (lastLines.size >= 8) lastLines.removeFirst()
                            lastLines.addLast(line)

                            val lower = line.lowercase()
                            if ("start proxy success" in lower) {
                                matchedSuccess = true
                                proc.destroy()
                                break
                            }
                            val err = FrpClientManager.extractErrorFromLog(line)
                            if (err != null && extractedError == null) {
                                extractedError = err
                            }
                        }
                    }
                } catch (_: Exception) {
                }
            }.apply {
                isDaemon = true
                start()
            }

            val finished = proc.waitFor(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
            if (!finished) {
                proc.destroyForcibly()
                readerThread.join(500)
                return if (matchedSuccess) {
                    HandshakeResult(success = true)
                } else {
                    HandshakeResult(
                        success = false,
                        errorMessage = extractedError ?: "FRP handshake timed out",
                    )
                }
            }

            readerThread.join(500)
            if (matchedSuccess) {
                return HandshakeResult(success = true)
            }
            val fallback = extractedError
                ?: lastLines.lastOrNull { it.isNotBlank() }?.trim()
                ?: "FRP handshake failed (exit=${proc.exitValue()})"
            return HandshakeResult(success = false, errorMessage = fallback)
        } catch (e: Exception) {
            return HandshakeResult(
                success = false,
                errorMessage = e.message ?: e.javaClass.simpleName,
            )
        } finally {
            runCatching { proc?.destroyForcibly() }
            runCatching { tempConfig.delete() }
        }
    }
}
