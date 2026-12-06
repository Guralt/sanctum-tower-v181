package com.sanctum.tower.terminal

import android.content.Context
import java.io.File
import java.io.FileInputStream

object TermuxShellUtils {
    private val LOGIN_SHELL_CANDIDATES = listOf("login", "bash", "zsh", "fish", "sh")

    fun detectGuestShellCommand(context: Context): List<String> {
        val hostBinDir = SanctumTermuxConstants.hostBinDir(context)
        val selected = LOGIN_SHELL_CANDIDATES.firstOrNull { candidate ->
            val f = File(hostBinDir, candidate)
            f.exists() && f.canExecute()
        } ?: "bash"

        val guestExec = "${SanctumTermuxConstants.GUEST_BIN_DIR_PATH}/$selected"
        return when (selected) {
            "login" -> listOf(guestExec)
            "sh" -> listOf(guestExec, "-l")
            else -> listOf(guestExec, "--login")
        }
    }

    fun setupShellCommandArguments(executable: String, arguments: Array<String>?): Array<String> {
        var interpreter: String? = null
        try {
            val file = File(executable)
            FileInputStream(file).use { input ->
                val buffer = ByteArray(256)
                val bytesRead = input.read(buffer)
                if (bytesRead > 4) {
                    val isElf = buffer[0] == 0x7F.toByte() &&
                        buffer[1] == 'E'.code.toByte() &&
                        buffer[2] == 'L'.code.toByte() &&
                        buffer[3] == 'F'.code.toByte()
                    if (!isElf) {
                        if (buffer[0] == '#'.code.toByte() && buffer[1] == '!'.code.toByte()) {
                            val builder = StringBuilder()
                            for (i in 2 until bytesRead) {
                                val c = buffer[i].toInt().toChar()
                                if (c == ' ' || c == '\n') {
                                    if (builder.isNotEmpty()) {
                                        val shebangExecutable = builder.toString()
                                        if (shebangExecutable.startsWith("/usr") || shebangExecutable.startsWith("/bin")) {
                                            val binary = shebangExecutable.substringAfterLast('/')
                                            interpreter = "${SanctumTermuxConstants.GUEST_BIN_DIR_PATH}/$binary"
                                        }
                                        break
                                    }
                                } else {
                                    builder.append(c)
                                }
                            }
                        } else {
                            interpreter = "${SanctumTermuxConstants.GUEST_BIN_DIR_PATH}/sh"
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }

        val result = ArrayList<String>()
        if (interpreter != null) result.add(interpreter!!)
        result.add(executable)
        if (arguments != null) result.addAll(arguments)
        return result.toTypedArray()
    }
}
