package com.sanctum.tower.terminal.shizuku

import android.content.Context
import android.system.Os
import android.util.Base64
import android.util.Log
import com.sanctum.tower.terminal.SanctumTermuxConstants
import com.sanctum.tower.utils.HShizuku
import moe.shizuku.server.IShizukuService
import rikka.shizuku.Shizuku
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.Executors

object ShizukuRishBridge {
    private const val TAG = "ShizukuRishBridge"
    private const val MAX_HEADER_BYTES = 64 * 1024
    private const val MAX_BODY_BYTES = 8 * 1024 * 1024
    private const val SOCKET_TIMEOUT_MS = 30_000

    private val lock = Any()
    private val executor = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "ShizukuRishWorker").apply { isDaemon = true }
    }

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var bridgePort: Int = -1

    private val bridgeToken: String by lazy {
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        bytes.joinToString("") { "%02x".format(it) }
    }

    fun ensureStartedAndInstalled(context: Context) {
        val appContext = context.applicationContext
        val port = ensureServerRunning(appContext)
        if (port <= 0) return

        val prefixDir = SanctumTermuxConstants.hostPrefixDir(appContext)
        if (!prefixDir.isDirectory) return

        runCatching {
            writeBridgeDescriptor(appContext, port, bridgeToken)
            installRishWrapper(appContext)
        }.onFailure { t ->
            Log.w(TAG, "Failed to install Veritas rish bridge files", t)
        }
    }

    private fun ensureServerRunning(appContext: Context): Int {
        synchronized(lock) {
            val current = serverSocket
            if (current != null && !current.isClosed && bridgePort > 0) {
                return bridgePort
            }
            return runCatching {
                val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
                val socket = ServerSocket(0, 16, loopback)
                serverSocket = socket
                bridgePort = socket.localPort
                Thread({
                    acceptLoop(socket, appContext)
                }, "ShizukuRishAccept").apply {
                    isDaemon = true
                    start()
                }
                bridgePort
            }.onFailure { t ->
                Log.e(TAG, "Failed to bind loopback rish bridge socket", t)
            }.getOrDefault(-1)
        }
    }

    private fun acceptLoop(socket: ServerSocket, appContext: Context) {
        while (!socket.isClosed) {
            try {
                val client = socket.accept()
                executor.execute {
                    handleClient(client, appContext)
                }
            } catch (_: Throwable) {
                if (socket.isClosed) break
            }
        }
    }

    private fun writeBridgeDescriptor(context: Context, port: Int, token: String) {
        val tmpDir = SanctumTermuxConstants.hostTmpDir(context)
        if (!tmpDir.exists()) {
            tmpDir.mkdirs()
        }
        runCatching { Os.chmod(tmpDir.absolutePath, 0b111_000_000) } // 0700

        val target = SanctumTermuxConstants.hostRishBridgeFile(context)
        val content = "BRIDGE_PORT=$port\nBRIDGE_TOKEN=\"$token\"\n"
        val existing = if (target.isFile) runCatching { target.readText(Charsets.UTF_8) }.getOrNull() else null
        if (existing == content) {
            runCatching { Os.chmod(target.absolutePath, 0b110_000_000) } // 0600
            return
        }

        val tmpFile = File(tmpDir, ".sanctum-rish-bridge.tmp")
        tmpFile.writeText(content, Charsets.UTF_8)
        runCatching { Os.chmod(tmpFile.absolutePath, 0b110_000_000) } // 0600
        if (!tmpFile.renameTo(target)) {
            tmpFile.delete()
        }
    }

    private fun installRishWrapper(context: Context) {
        val binDir = SanctumTermuxConstants.hostBinDir(context)
        if (!binDir.exists()) {
            binDir.mkdirs()
        }

        // UPSTREAM_PLACEHOLDER: If assets/rish_shizuku.dex from Shizuku-Next 14.0.43-next is bundled
        // at sync time, extract it alongside the rish wrapper so external rish DEX callers work too.
        val dexTarget = SanctumTermuxConstants.hostRishDexFile(context)
        runCatching {
            context.assets.open("rish_shizuku.dex").use { input ->
                val tmpDex = File(binDir, ".rish_shizuku.dex.tmp")
                tmpDex.outputStream().use { out -> input.copyTo(out) }
                runCatching { Os.chmod(tmpDex.absolutePath, 0b100_000_000) } // 0400
                if (!tmpDex.renameTo(dexTarget)) {
                    tmpDex.delete()
                }
            }
        }

        val target = SanctumTermuxConstants.hostRishFile(context)
        val script = buildRishScript()
        val existing = if (target.isFile) runCatching { target.readText(Charsets.UTF_8) }.getOrNull() else null
        if (existing == script && target.canExecute()) {
            return
        }

        val tmpFile = File(binDir, ".rish.tmp")
        tmpFile.writeText(script, Charsets.UTF_8)
        runCatching { Os.chmod(tmpFile.absolutePath, 0b111_000_000) } // 0700
        if (!tmpFile.renameTo(target)) {
            tmpFile.delete()
        } else {
            runCatching { Os.chmod(target.absolutePath, 0b111_000_000) } // 0700
        }
    }

    private fun handleClient(client: Socket, appContext: Context) {
        client.use { socket ->
            runCatching {
                socket.soTimeout = SOCKET_TIMEOUT_MS
                val input = BufferedInputStream(socket.getInputStream())
                val output = socket.getOutputStream()

                val headerText = readHttpHeaders(input) ?: return
                val lines = headerText.split("\r\n")
                if (lines.isEmpty()) return
                val requestParts = lines[0].split(' ')
                if (requestParts.size < 2) {
                    writeResponse(output, 400, "Bad Request", emptyMap(), ByteArray(0))
                    return
                }
                val method = requestParts[0].uppercase(Locale.ROOT)
                val targetPath = requestParts[1].substringBefore('?')

                val headers = LinkedHashMap<String, String>()
                for (i in 1 until lines.size) {
                    val line = lines[i]
                    if (line.isEmpty()) continue
                    val colon = line.indexOf(':')
                    if (colon > 0) {
                        val name = line.substring(0, colon).trim().lowercase(Locale.ROOT)
                        val value = line.substring(colon + 1).trim()
                        headers[name] = value
                    }
                }

                if (!isAuthorized(headers["authorization"])) {
                    writeResponse(
                        output,
                        401,
                        "Unauthorized",
                        mapOf("X-Rish-Exit" to "1", "X-Rish-Stdout-Len" to "0"),
                        "Unauthorized\n".toByteArray(Charsets.UTF_8)
                    )
                    return
                }

                if (headers["expect"]?.equals("100-continue", ignoreCase = true) == true) {
                    output.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray(Charsets.US_ASCII))
                    output.flush()
                }

                val bodyBytes = if (method == "POST") {
                    readRequestBody(input, headers)
                        ?: run {
                            writeResponse(
                                output,
                                413,
                                "Payload Too Large",
                                mapOf("X-Rish-Exit" to "1", "X-Rish-Stdout-Len" to "0"),
                                "Input exceeds maximum size.\n".toByteArray(Charsets.UTF_8)
                            )
                            return
                        }
                } else {
                    ByteArray(0)
                }

                when {
                    method == "GET" && targetPath == "/status-line" -> {
                        val (exitCode, text) = buildStatusLine(appContext)
                        val bytes = text.toByteArray(Charsets.UTF_8)
                        writeResponse(
                            output,
                            200,
                            "OK",
                            mapOf("X-Rish-Exit" to exitCode.toString(), "X-Rish-Stdout-Len" to bytes.size.toString()),
                            bytes
                        )
                    }

                    method == "GET" && targetPath == "/status" -> {
                        val (exitCode, text) = buildStatusReport(appContext)
                        val bytes = text.toByteArray(Charsets.UTF_8)
                        writeResponse(
                            output,
                            200,
                            "OK",
                            mapOf("X-Rish-Exit" to exitCode.toString(), "X-Rish-Stdout-Len" to bytes.size.toString()),
                            bytes
                        )
                    }

                    method == "POST" && targetPath == "/exec" -> {
                        handleExec(appContext, headers, bodyBytes, output)
                    }

                    else -> {
                        val bytes = "Not Found\n".toByteArray(Charsets.UTF_8)
                        writeResponse(
                            output,
                            404,
                            "Not Found",
                            mapOf("X-Rish-Exit" to "1", "X-Rish-Stdout-Len" to "0"),
                            bytes
                        )
                    }
                }
            }
        }
    }

    private fun buildStatusLine(appContext: Context): Pair<Int, String> {
        HShizuku.refreshReadiness()
        val rishPath = SanctumTermuxConstants.GUEST_RISH_PATH
        return when (HShizuku.getStatus(appContext)) {
            HShizuku.ShizukuStatus.READY -> {
                val priv = if (HShizuku.isRoot) "root" else "adb"
                0 to "[Veritas] Sanctum Shizuku: active ($priv) | rish: $rishPath\n"
            }
            HShizuku.ShizukuStatus.NOT_INSTALLED,
            HShizuku.ShizukuStatus.SERVER_NOT_RUNNING ->
                1 to "[Veritas] Sanctum Shizuku: server not running — pull up dock to start | rish: $rishPath\n"
            HShizuku.ShizukuStatus.PERMISSION_DENIED ->
                13 to "[Veritas] Sanctum Shizuku: permission denied — grant in Sanctum Shizuku | rish: $rishPath\n"
        }
    }

    private fun buildStatusReport(appContext: Context): Pair<Int, String> {
        HShizuku.refreshReadiness()
        val rishPath = SanctumTermuxConstants.GUEST_RISH_PATH
        return when (HShizuku.getStatus(appContext)) {
            HShizuku.ShizukuStatus.READY -> {
                val priv = if (HShizuku.isRoot) "root" else "adb"
                val uid = runCatching { Shizuku.getUid() }.getOrDefault(-1)
                0 to "Sanctum Shizuku is active ($priv, uid=$uid, RISH_PRESERVE_ENV=1). rish path: $rishPath\n"
            }
            HShizuku.ShizukuStatus.NOT_INSTALLED,
            HShizuku.ShizukuStatus.SERVER_NOT_RUNNING ->
                1 to "Sanctum Shizuku server not running — start it from the Sanctum Shizuku screen.\n"
            HShizuku.ShizukuStatus.PERMISSION_DENIED ->
                13 to "Sanctum Shizuku permission not granted.\n"
        }
    }

    private fun handleExec(
        appContext: Context,
        headers: Map<String, String>,
        stdinBytes: ByteArray,
        output: OutputStream
    ) {
        HShizuku.refreshReadiness()
        val status = HShizuku.getStatus(appContext)
        if (status != HShizuku.ShizukuStatus.READY) {
            val (exitCode, msg) = when (status) {
                HShizuku.ShizukuStatus.NOT_INSTALLED,
                HShizuku.ShizukuStatus.SERVER_NOT_RUNNING -> 1 to "Sanctum Shizuku server not running.\n"
                HShizuku.ShizukuStatus.PERMISSION_DENIED -> 13 to "Sanctum Shizuku permission denied.\n"
                HShizuku.ShizukuStatus.READY -> 1 to "Sanctum Shizuku unavailable.\n"
            }
            writeResponse(
                output,
                200,
                "OK",
                mapOf("X-Rish-Exit" to exitCode.toString(), "X-Rish-Stdout-Len" to "0"),
                msg.toByteArray(Charsets.UTF_8)
            )
            return
        }

        val argc = headers["x-rish-argc"]?.toIntOrNull() ?: 0
        val argv = if (argc > 0) {
            val rawHeader = headers["x-rish-argv-b64"].orEmpty()
            val encodedParts = if (rawHeader.isEmpty()) List(argc) { "" } else rawHeader.split(',')
            val decoded = runCatching {
                encodedParts.map { part ->
                    String(Base64.decode(part, Base64.DEFAULT), Charsets.UTF_8)
                }
            }.getOrNull() ?: run {
                val err = "Invalid rish arguments.\n".toByteArray(Charsets.UTF_8)
                writeResponse(
                    output,
                    200,
                    "OK",
                    mapOf("X-Rish-Exit" to "2", "X-Rish-Stdout-Len" to "0"),
                    err
                )
                return
            }
            decoded
        } else {
            emptyList()
        }

        val preservedEnv: Array<String>? = if (headers["x-rish-preserve-env"] == "1") {
            val envB64 = headers["x-rish-env-b64"].orEmpty()
            runCatching {
                if (envB64.isEmpty()) null
                else String(Base64.decode(envB64, Base64.DEFAULT), Charsets.UTF_8)
                    .lineSequence()
                    .filter { it.contains('=') && !it.startsWith("LD_LIBRARY_PATH=") && !it.startsWith("LD_PRELOAD=") }
                    .toList()
                    .takeIf { it.isNotEmpty() }
                    ?.toTypedArray()
            }.getOrNull()
        } else null

        val shellBin = if (HShizuku.isRoot) "su" else "sh"
        val cmdArray = when {
            argv.isEmpty() -> arrayOf(shellBin)
            argv[0] == "-c" || argv[0] == "-s" || argv[0] == "-l" ->
                arrayOf(shellBin, *argv.toTypedArray())
            else -> arrayOf(shellBin, "-c", argv.joinToString(" ") { shellQuote(it) })
        }

        val binder = Shizuku.getBinder()
        if (binder == null || !Shizuku.pingBinder()) {
            val err = "Sanctum Shizuku server not running.\n".toByteArray(Charsets.UTF_8)
            writeResponse(
                output,
                200,
                "OK",
                mapOf("X-Rish-Exit" to "1", "X-Rish-Stdout-Len" to "0"),
                err
            )
            return
        }

        val result = runCatching {
            val proc = IShizukuService.Stub.asInterface(binder).newProcess(cmdArray, preservedEnv, null)
            try {
                val stdoutBuf = ByteArrayOutputStream()
                val stderrBuf = ByteArrayOutputStream()

                val outReader = Thread({
                    runCatching {
                        android.os.ParcelFileDescriptor.AutoCloseInputStream(proc.inputStream).use {
                            it.copyTo(stdoutBuf)
                        }
                    }
                }, "RishStdout").apply { isDaemon = true; start() }

                val errReader = Thread({
                    runCatching {
                        android.os.ParcelFileDescriptor.AutoCloseInputStream(proc.errorStream).use {
                            it.copyTo(stderrBuf)
                        }
                    }
                }, "RishStderr").apply { isDaemon = true; start() }

                runCatching {
                    android.os.ParcelFileDescriptor.AutoCloseOutputStream(proc.outputStream).use { out ->
                        if (stdinBytes.isNotEmpty()) {
                            out.write(stdinBytes)
                        }
                        out.flush()
                    }
                }

                val exitCode = proc.waitFor()
                outReader.join(5_000L)
                errReader.join(5_000L)
                Triple(exitCode, stdoutBuf.toByteArray(), stderrBuf.toByteArray())
            } finally {
                runCatching { proc.destroy() }
            }
        }

        result.onSuccess { (exitCode, stdoutBytes, stderrBytes) ->
            val combined = ByteArray(stdoutBytes.size + stderrBytes.size)
            System.arraycopy(stdoutBytes, 0, combined, 0, stdoutBytes.size)
            System.arraycopy(stderrBytes, 0, combined, stdoutBytes.size, stderrBytes.size)
            writeResponse(
                output,
                200,
                "OK",
                mapOf(
                    "X-Rish-Exit" to exitCode.toString(),
                    "X-Rish-Stdout-Len" to stdoutBytes.size.toString()
                ),
                combined
            )
        }.onFailure { t ->
            HShizuku.refreshReadiness()
            val reason = HShizuku.getUnavailableReason(appContext)
                ?: t.message
                ?: t.javaClass.simpleName
            val err = "$reason\n".toByteArray(Charsets.UTF_8)
            writeResponse(
                output,
                200,
                "OK",
                mapOf("X-Rish-Exit" to "1", "X-Rish-Stdout-Len" to "0"),
                err
            )
        }
    }

    private fun isAuthorized(authHeader: String?): Boolean {
        if (authHeader == null || !authHeader.startsWith("Bearer ", ignoreCase = true)) {
            return false
        }
        val provided = authHeader.substring(7).trim().toByteArray(Charsets.UTF_8)
        val expected = bridgeToken.toByteArray(Charsets.UTF_8)
        return MessageDigest.isEqual(provided, expected)
    }

    private fun readHttpHeaders(input: InputStream): String? {
        val baos = ByteArrayOutputStream()
        var state = 0
        while (baos.size() < MAX_HEADER_BYTES) {
            val b = input.read()
            if (b == -1) return null
            baos.write(b)
            state = when (state) {
                0 -> if (b == '\r'.code) 1 else 0
                1 -> if (b == '\n'.code) 2 else if (b == '\r'.code) 1 else 0
                2 -> if (b == '\r'.code) 3 else 0
                3 -> if (b == '\n'.code) {
                    val raw = baos.toString(Charsets.US_ASCII.name())
                    return raw.removeSuffix("\r\n\r\n")
                } else if (b == '\r'.code) 1 else 0
                else -> 0
            }
        }
        return null
    }

    private fun readRequestBody(input: InputStream, headers: Map<String, String>): ByteArray? {
        val transferEncoding = headers["transfer-encoding"].orEmpty().lowercase(Locale.ROOT)
        if (transferEncoding.contains("chunked")) {
            val out = ByteArrayOutputStream()
            while (true) {
                val sizeLine = readCrLfLine(input) ?: break
                val hexLen = sizeLine.substringBefore(';').trim()
                val chunkSize = hexLen.toIntOrNull(16) ?: return null
                if (chunkSize == 0) {
                    // consume trailing CRLF after last chunk
                    readCrLfLine(input)
                    break
                }
                if (out.size() + chunkSize > MAX_BODY_BYTES) return null
                val chunk = readExact(input, chunkSize) ?: return null
                out.write(chunk)
                readCrLfLine(input)
            }
            return out.toByteArray()
        }

        val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
        if (contentLength <= 0) return ByteArray(0)
        if (contentLength > MAX_BODY_BYTES) return null
        return readExact(input, contentLength)
    }

    private fun readCrLfLine(input: InputStream): String? {
        val baos = ByteArrayOutputStream()
        while (baos.size() < 4096) {
            val b = input.read()
            if (b == -1) return if (baos.size() == 0) null else baos.toString(Charsets.US_ASCII.name())
            if (b == '\n'.code) {
                val bytes = baos.toByteArray()
                val end = if (bytes.isNotEmpty() && bytes[bytes.lastIndex] == '\r'.code.toByte()) {
                    bytes.size - 1
                } else {
                    bytes.size
                }
                return String(bytes, 0, end, Charsets.US_ASCII)
            }
            baos.write(b)
        }
        return null
    }

    private fun readExact(input: InputStream, count: Int): ByteArray? {
        val buf = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val read = input.read(buf, offset, count - offset)
            if (read == -1) return null
            offset += read
        }
        return buf
    }

    private fun writeResponse(
        output: OutputStream,
        statusCode: Int,
        reasonPhrase: String,
        headers: Map<String, String>,
        body: ByteArray
    ) {
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(statusCode).append(' ').append(reasonPhrase).append("\r\n")
        sb.append("Content-Length: ").append(body.size).append("\r\n")
        sb.append("Connection: close\r\n")
        for ((k, v) in headers) {
            sb.append(k).append(": ").append(v).append("\r\n")
        }
        sb.append("\r\n")
        output.write(sb.toString().toByteArray(Charsets.US_ASCII))
        if (body.isNotEmpty()) {
            output.write(body)
        }
        output.flush()
    }

    private fun shellQuote(arg: String): String {
        if (arg.isEmpty()) return "''"
        return "'" + arg.replace("'", "'\"'\"'") + "'"
    }

    private fun buildRishScript(): String = """
        #!${SanctumTermuxConstants.GUEST_BIN_DIR_PATH}/sh
        unset LD_LIBRARY_PATH

        export RISH_APPLICATION_ID="${'$'}{RISH_APPLICATION_ID:-com.sanctum.tower}"
        export RISH_PRESERVE_ENV="${'$'}{RISH_PRESERVE_ENV:-1}"

        PREFIX_DIR="${'$'}{PREFIX:-${SanctumTermuxConstants.GUEST_PREFIX_DIR_PATH}}"
        BRIDGE_FILE="${'$'}PREFIX_DIR/tmp/.sanctum-rish-bridge"
        SELF_PATH="${SanctumTermuxConstants.GUEST_RISH_PATH}"

        if [ ! -r "${'$'}BRIDGE_FILE" ]; then
            echo "Error: Veritas Sanctum Shizuku bridge is not active. Reopen Veritas terminal and try again." >&2
            exit 1
        fi

        BRIDGE_PORT=""
        BRIDGE_TOKEN=""
        . "${'$'}BRIDGE_FILE"

        if [ -z "${'$'}BRIDGE_PORT" ] || [ -z "${'$'}BRIDGE_TOKEN" ]; then
            echo "Error: Veritas Sanctum Shizuku bridge configuration is incomplete." >&2
            exit 1
        fi

        if ! command -v curl >/dev/null 2>&1; then
            echo "Error: curl is required in PATH for rish." >&2
            exit 1
        fi

        if [ "${'$'}1" = "--status-line" ]; then
            curl --noproxy 127.0.0.1 -sS --max-time 2 \
                -H "Authorization: Bearer ${'$'}BRIDGE_TOKEN" \
                "http://127.0.0.1:${'$'}BRIDGE_PORT/status-line" 2>/dev/null || true
            exit 0
        fi

        if [ "${'$'}1" = "--status" ]; then
            HDR_FILE="${'$'}(mktemp "${'$'}PREFIX_DIR/tmp/.rish_hdr.XXXXXX")"
            BODY_FILE="${'$'}(mktemp "${'$'}PREFIX_DIR/tmp/.rish_body.XXXXXX")"
            trap 'rm -f "${'$'}HDR_FILE" "${'$'}BODY_FILE"' EXIT HUP INT TERM
            if ! curl --noproxy 127.0.0.1 -sS --max-time 5 \
                -D "${'$'}HDR_FILE" -o "${'$'}BODY_FILE" \
                -H "Authorization: Bearer ${'$'}BRIDGE_TOKEN" \
                "http://127.0.0.1:${'$'}BRIDGE_PORT/status"; then
                echo "Error: failed to reach Veritas Sanctum Shizuku bridge." >&2
                exit 1
            fi
            cat "${'$'}BODY_FILE"
            EXIT_CODE="${'$'}(awk -F': *' 'tolower(${'$'}1)=="x-rish-exit"{gsub(/\r/,"",${'$'}2); print ${'$'}2}' "${'$'}HDR_FILE")"
            exit "${'$'}{EXIT_CODE:-1}"
        fi

        if [ "${'$'}#" -eq 0 ] && [ -t 0 ]; then
            "${'$'}0" --status
            exit ${'$'}?
        fi

        ARGC="${'$'}#"
        ARG_B64_LIST=""
        if [ "${'$'}ARGC" -gt 0 ]; then
            for _arg in "${'$'}@"; do
                _enc="${'$'}(printf '%s' "${'$'}_arg" | base64 | tr -d '\r\n')"
                if [ -z "${'$'}ARG_B64_LIST" ]; then
                    ARG_B64_LIST="${'$'}_enc"
                else
                    ARG_B64_LIST="${'$'}ARG_B64_LIST,${'$'}_enc"
                fi
            done
        fi

        ENV_B64=""
        if [ "${'$'}RISH_PRESERVE_ENV" = "1" ]; then
            ENV_B64="${'$'}(env | base64 | tr -d '\r\n')"
        fi

        HDR_FILE="${'$'}(mktemp "${'$'}PREFIX_DIR/tmp/.rish_hdr.XXXXXX")"
        BODY_FILE="${'$'}(mktemp "${'$'}PREFIX_DIR/tmp/.rish_body.XXXXXX")"
        trap 'rm -f "${'$'}HDR_FILE" "${'$'}BODY_FILE"' EXIT HUP INT TERM

        if [ -t 0 ]; then
            curl --noproxy 127.0.0.1 -sS --max-time 300 \
                -D "${'$'}HDR_FILE" -o "${'$'}BODY_FILE" \
                -X POST \
                -H "Authorization: Bearer ${'$'}BRIDGE_TOKEN" \
                -H "X-Rish-Argc: ${'$'}ARGC" \
                -H "X-Rish-Argv-B64: ${'$'}ARG_B64_LIST" \
                -H "X-Rish-Preserve-Env: ${'$'}RISH_PRESERVE_ENV" \
                -H "X-Rish-Env-B64: ${'$'}ENV_B64" \
                --data-binary "" \
                "http://127.0.0.1:${'$'}BRIDGE_PORT/exec"
        else
            curl --noproxy 127.0.0.1 -sS --max-time 300 \
                -D "${'$'}HDR_FILE" -o "${'$'}BODY_FILE" \
                -X POST \
                -H "Authorization: Bearer ${'$'}BRIDGE_TOKEN" \
                -H "X-Rish-Argc: ${'$'}ARGC" \
                -H "X-Rish-Argv-B64: ${'$'}ARG_B64_LIST" \
                -H "X-Rish-Preserve-Env: ${'$'}RISH_PRESERVE_ENV" \
                -H "X-Rish-Env-B64: ${'$'}ENV_B64" \
                --data-binary @- \
                "http://127.0.0.1:${'$'}BRIDGE_PORT/exec"
        fi
        CURL_RC=${'$'}?
        if [ "${'$'}CURL_RC" -ne 0 ]; then
            echo "Error: failed to communicate with Veritas Shizuku bridge (exit ${'$'}CURL_RC)." >&2
            exit 1
        fi

        EXIT_CODE="${'$'}(awk -F': *' 'tolower(${'$'}1)=="x-rish-exit"{gsub(/\r/,"",${'$'}2); print ${'$'}2}' "${'$'}HDR_FILE")"
        OUT_LEN="${'$'}(awk -F': *' 'tolower(${'$'}1)=="x-rish-stdout-len"{gsub(/\r/,"",${'$'}2); print ${'$'}2}' "${'$'}HDR_FILE")"

        case "${'$'}OUT_LEN" in
            ''|*[!0-9]*) OUT_LEN=0 ;;
        esac

        if [ "${'$'}OUT_LEN" -gt 0 ]; then
            head -c "${'$'}OUT_LEN" "${'$'}BODY_FILE"
        fi
        BODY_SIZE="${'$'}(wc -c < "${'$'}BODY_FILE" | tr -d ' ')"
        if [ "${'$'}{BODY_SIZE:-0}" -gt "${'$'}OUT_LEN" ]; then
            tail -c +"${'$'}((OUT_LEN + 1))" "${'$'}BODY_FILE" >&2
        fi

        exit "${'$'}{EXIT_CODE:-1}"
    """.trimIndent() + "\n"
}
