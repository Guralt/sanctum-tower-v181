package com.sanctum.tower.autoclick.storage

import android.content.Context
import android.net.Uri
import com.sanctum.tower.autoclick.model.AutoClickScenario
import com.sanctum.tower.autoclick.model.SmartCondition
import com.sanctum.tower.autoclick.model.newId
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

object AutoClickBackupManager {

    private const val ENTRY_SCENARIOS = "scenarios.json"
    private const val ENTRY_TEMPLATES_PREFIX = "templates/"

    fun exportScenariosToUri(
        context: Context,
        uri: Uri,
        scenarios: List<AutoClickScenario>
    ) {
        val pathMap = HashMap<String, String>()
        val relScenarios = scenarios.map { sc ->
            when (sc) {
                is AutoClickScenario.RegularScenario -> sc
                is AutoClickScenario.SmartScenario -> sc.copy(
                    events = sc.events.map { ev ->
                        ev.copy(
                            conditions = ev.conditions.map { cond ->
                                if (cond is SmartCondition.ImageCondition && cond.templatePath.isNotBlank()) {
                                    val file = File(cond.templatePath)
                                    if (file.isFile) {
                                        val entryName = ENTRY_TEMPLATES_PREFIX + file.name
                                        pathMap[cond.templatePath] = entryName
                                        cond.copy(templatePath = entryName)
                                    } else {
                                        cond
                                    }
                                } else {
                                    cond
                                }
                            }
                        )
                    }
                )
            }
        }

        val jsonBytes = AutoClickRepository.encodeScenariosJson(relScenarios).toByteArray(Charsets.UTF_8)
        val os = context.contentResolver.openOutputStream(uri)
            ?: throw IllegalStateException("Unable to open output stream")

        ZipOutputStream(os).use { zos ->
            zos.putNextEntry(ZipEntry(ENTRY_SCENARIOS))
            zos.write(jsonBytes)
            zos.closeEntry()

            val writtenEntries = HashSet<String>()
            pathMap.forEach { (absPath, entryName) ->
                if (writtenEntries.add(entryName)) {
                    val file = File(absPath)
                    if (file.isFile) {
                        zos.putNextEntry(ZipEntry(entryName))
                        file.inputStream().use { it.copyTo(zos) }
                        zos.closeEntry()
                    }
                }
            }
        }
    }

    fun importFromUri(context: Context, uri: Uri): Int {
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw IllegalStateException("Unable to open input stream")
        if (bytes.isEmpty()) throw IllegalArgumentException("Empty backup file")

        val isZip = bytes.size >= 4 &&
            bytes[0] == 'P'.code.toByte() &&
            bytes[1] == 'K'.code.toByte()

        val scenarios: List<AutoClickScenario> = if (isZip) {
            var jsonString: String? = null
            val extractedPaths = HashMap<String, String>()
            val tplDir = AutoClickRepository.templatesDir(context)

            ZipInputStream(bytes.inputStream()).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory) {
                        val safeName = entry.name.trimStart('/')
                        if (safeName == ENTRY_SCENARIOS || safeName.endsWith("/$ENTRY_SCENARIOS")) {
                            val baos = ByteArrayOutputStream()
                            zis.copyTo(baos)
                            jsonString = baos.toString(Charsets.UTF_8.name())
                        } else if (safeName.startsWith(ENTRY_TEMPLATES_PREFIX) || safeName.endsWith(".png")) {
                            val outFile = File(tplDir, "tpl_${newId()}.png")
                            FileOutputStream(outFile).use { fos -> zis.copyTo(fos) }
                            extractedPaths[safeName] = outFile.absolutePath
                            val leaf = File(safeName).name
                            if (leaf.isNotEmpty() && !extractedPaths.containsKey(leaf)) {
                                extractedPaths[leaf] = outFile.absolutePath
                            }
                        }
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
            val raw = jsonString ?: throw IllegalArgumentException("Missing scenarios.json in archive")
            AutoClickRepository.decodeScenariosJson(raw) { ref ->
                extractedPaths[ref]
                    ?: extractedPaths[ref.trimStart('/')]
                    ?: extractedPaths[File(ref).name]
                    ?: ""
            }
        } else {
            AutoClickRepository.decodeScenariosJson(String(bytes, Charsets.UTF_8)) { ref ->
                if (ref.isNotBlank() && File(ref).isFile) ref else ""
            }
        }

        if (scenarios.isEmpty()) {
            throw IllegalArgumentException("No valid scenarios found in backup")
        }
        return AutoClickRepository.mergeImported(scenarios, context)
    }
}
