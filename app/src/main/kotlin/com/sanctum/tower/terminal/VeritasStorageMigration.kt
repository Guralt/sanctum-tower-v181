package com.sanctum.tower.terminal

import android.content.Context
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import android.util.Log
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * Idempotent one-time pre-init migration from legacy `$HOME/.termux` / `termux.properties`
 * to `$HOME/.Veritas` / `veritas.properties` with zero `.termux` compatibility symlinks.
 *
 * Handles:
 * 1. Fresh install (neither `.termux` nor `.Veritas` exists) -> creates `.Veritas` & sets flag.
 * 2. Normal upgrade (`.termux` exists, `.Veritas` does not) -> moves `.termux` -> `.Veritas`,
 *    renames `termux.properties` -> `veritas.properties`, removes any legacy symlink, sets flag.
 * 3. Partial / conflict (`.Veritas` already exists) -> merges non-conflicting files cleanly from
 *    `.termux` into `.Veritas` (without overwriting existing `.Veritas` files), renames
 *    `termux.properties` -> `veritas.properties` if absent, and sets flag.
 */
object VeritasStorageMigration {

    private const val TAG = "VeritasMigration"
    private val migrationLock = Any()

    fun migrateIfNeeded(context: Context) {
        val appCtx = context.applicationContext
        val prefs = PreferenceManager.getDefaultSharedPreferences(appCtx)
        if (prefs.getBoolean(SanctumTermuxConstants.PREF_VERITAS_STORAGE_MIGRATED, false)) {
            val veritasDir = SanctumTermuxConstants.hostVeritasConfigDir(appCtx)
            if (!veritasDir.isDirectory && lstatOrNull(veritasDir) == null) {
                ensureDirWithMode(veritasDir, 0b111_000_000)
            }
            return
        }

        synchronized(migrationLock) {
            if (prefs.getBoolean(SanctumTermuxConstants.PREF_VERITAS_STORAGE_MIGRATED, false)) {
                return
            }

            runCatching {
                val homeDir = SanctumTermuxConstants.hostHomeDir(appCtx)
                ensureDirWithMode(homeDir, 0b111_000_000)

                val legacyDir = SanctumTermuxConstants.hostLegacyTermuxConfigDir(appCtx)
                val veritasDir = SanctumTermuxConstants.hostVeritasConfigDir(appCtx)

                val legacyStat = lstatOrNull(legacyDir)
                val veritasStat = lstatOrNull(veritasDir)

                when {
                    // Case 1: Fresh install — create .Veritas cleanly
                    legacyStat == null && veritasStat == null -> {
                        ensureDirWithMode(veritasDir, 0b111_000_000)
                    }

                    // Case 2: Normal upgrade — move .termux -> .Veritas and rename termux.properties
                    legacyStat != null && veritasStat == null -> {
                        if (OsConstants.S_ISLNK(legacyStat.st_mode)) {
                            // Never preserve or create a .termux compatibility symlink
                            deleteNoFollow(legacyDir)
                            ensureDirWithMode(veritasDir, 0b111_000_000)
                        } else if (OsConstants.S_ISDIR(legacyStat.st_mode)) {
                            if (!legacyDir.renameTo(veritasDir)) {
                                ensureDirWithMode(veritasDir, 0b111_000_000)
                                mergeDirectories(legacyDir, veritasDir, isConfigRoot = true)
                                deleteEmptyOrSymlinkDir(legacyDir)
                            } else {
                                renameLegacyPropertiesInside(veritasDir)
                                runCatching { Os.chmod(veritasDir.absolutePath, 0b111_000_000) }
                            }
                        } else {
                            // Edge case: legacy .termux was a regular file
                            ensureDirWithMode(veritasDir, 0b111_000_000)
                            val fallbackDest = File(veritasDir, "legacy_termux_entry")
                            if (lstatOrNull(fallbackDest) == null) {
                                moveSingleEntry(legacyDir, fallbackDest)
                            }
                        }
                    }

                    // Case 3: Partial / conflict — .Veritas exists; merge non-conflicting files cleanly
                    veritasStat != null -> {
                        if (OsConstants.S_ISLNK(veritasStat.st_mode)) {
                            deleteNoFollow(veritasDir)
                        } else if (!OsConstants.S_ISDIR(veritasStat.st_mode)) {
                            val backupFile = File(homeDir, ".Veritas.backup_entry")
                            if (lstatOrNull(backupFile) == null) {
                                veritasDir.renameTo(backupFile)
                            } else {
                                veritasDir.delete()
                            }
                        }
                        ensureDirWithMode(veritasDir, 0b111_000_000)
                        renameLegacyPropertiesInside(veritasDir)

                        if (legacyStat != null) {
                            if (OsConstants.S_ISLNK(legacyStat.st_mode)) {
                                deleteNoFollow(legacyDir)
                            } else if (OsConstants.S_ISDIR(legacyStat.st_mode)) {
                                mergeDirectories(legacyDir, veritasDir, isConfigRoot = true)
                                deleteEmptyDirsIfPossible(legacyDir)
                            }
                        }
                    }
                }

                prefs.edit(commit = true) {
                    putBoolean(SanctumTermuxConstants.PREF_VERITAS_STORAGE_MIGRATED, true)
                }
            }.onFailure { t ->
                Log.w(TAG, "Veritas config migration encountered an error; will retry next init", t)
            }
        }
    }

    private fun renameLegacyPropertiesInside(veritasDir: File) {
        val legacyProps = File(veritasDir, SanctumTermuxConstants.LEGACY_TERMUX_PROPERTIES_FILE_NAME)
        val veritasProps = File(veritasDir, SanctumTermuxConstants.VERITAS_PROPERTIES_FILE_NAME)
        val legacyStat = lstatOrNull(legacyProps) ?: return
        if (lstatOrNull(veritasProps) == null) {
            if (OsConstants.S_ISLNK(legacyStat.st_mode)) {
                val target = runCatching { Os.readlink(legacyProps.absolutePath) }.getOrNull()
                if (target != null) {
                    runCatching { Os.symlink(target, veritasProps.absolutePath) }
                }
                deleteNoFollow(legacyProps)
            } else {
                if (!legacyProps.renameTo(veritasProps)) {
                    copyRegularFile(legacyProps, veritasProps, legacyStat.st_mode)
                    legacyProps.delete()
                }
            }
        }
    }

    private fun mergeDirectories(srcDir: File, dstDir: File, isConfigRoot: Boolean) {
        ensureDirWithMode(dstDir, 0b111_000_000)
        val children = srcDir.listFiles() ?: return
        for (srcChild in children) {
            val childName = srcChild.name
            val targetName = if (isConfigRoot && childName == SanctumTermuxConstants.LEGACY_TERMUX_PROPERTIES_FILE_NAME) {
                SanctumTermuxConstants.VERITAS_PROPERTIES_FILE_NAME
            } else {
                childName
            }
            val dstChild = File(dstDir, targetName)
            val srcStat = lstatOrNull(srcChild) ?: continue
            val dstStat = lstatOrNull(dstChild)

            if (dstStat == null) {
                moveEntryRecursive(srcChild, dstChild, srcStat)
            } else if (OsConstants.S_ISDIR(srcStat.st_mode) && OsConstants.S_ISDIR(dstStat.st_mode)) {
                mergeDirectories(srcChild, dstChild, isConfigRoot = false)
                deleteEmptyOrSymlinkDir(srcChild)
            } else {
                // Conflict: preserve existing file/symlink in .Veritas untouched
            }
        }
    }

    private fun moveEntryRecursive(src: File, dst: File, srcStat: StructStat) {
        if (!OsConstants.S_ISDIR(srcStat.st_mode)) {
            moveSingleEntry(src, dst, srcStat)
            return
        }
        if (src.renameTo(dst)) return
        ensureDirWithMode(dst, srcStat.st_mode and 0b111_111_111)
        val children = src.listFiles()
        if (children != null) {
            for (child in children) {
                val childStat = lstatOrNull(child) ?: continue
                moveEntryRecursive(child, File(dst, child.name), childStat)
            }
        }
        deleteEmptyOrSymlinkDir(src)
    }

    private fun moveSingleEntry(src: File, dst: File, srcStat: StructStat? = lstatOrNull(src)) {
        if (srcStat == null) return
        if (OsConstants.S_ISLNK(srcStat.st_mode)) {
            val target = runCatching { Os.readlink(src.absolutePath) }.getOrNull()
            if (target != null) {
                runCatching { Os.symlink(target, dst.absolutePath) }
                    .onSuccess { deleteNoFollow(src) }
            }
            return
        }
        if (src.renameTo(dst)) return
        copyRegularFile(src, dst, srcStat.st_mode)
        src.delete()
    }

    private fun copyRegularFile(src: File, dst: File, stMode: Int) {
        val tmp = File(dst.parentFile ?: return, ".${dst.name}.migtmp")
        FileInputStream(src).use { input ->
            FileOutputStream(tmp).use { output ->
                input.copyTo(output)
            }
        }
        runCatching { Os.chmod(tmp.absolutePath, stMode and 0b111_111_111) }
        if (!tmp.renameTo(dst)) {
            tmp.delete()
        }
    }

    private fun deleteEmptyDirsIfPossible(dir: File): Boolean {
        val stat = lstatOrNull(dir) ?: return true
        if (!OsConstants.S_ISDIR(stat.st_mode)) return false
        val children = dir.listFiles()
        var allEmpty = true
        if (children != null) {
            for (child in children) {
                val childStat = lstatOrNull(child) ?: continue
                if (OsConstants.S_ISDIR(childStat.st_mode)) {
                    if (!deleteEmptyDirsIfPossible(child)) {
                        allEmpty = false
                    }
                } else {
                    allEmpty = false
                }
            }
        }
        return if (allEmpty) dir.delete() else false
    }

    private fun deleteEmptyOrSymlinkDir(dir: File) {
        val stat = lstatOrNull(dir) ?: return
        if (OsConstants.S_ISLNK(stat.st_mode) || (OsConstants.S_ISDIR(stat.st_mode) && dir.list()?.isEmpty() == true)) {
            dir.delete()
        }
    }

    private fun deleteNoFollow(target: File) {
        runCatching { target.delete() }
    }

    private fun ensureDirWithMode(dir: File, mode: Int) {
        if (!dir.exists()) {
            dir.mkdirs()
        }
        if (dir.isDirectory) {
            runCatching { Os.chmod(dir.absolutePath, mode) }
        }
    }

    private fun lstatOrNull(file: File): StructStat? = try {
        Os.lstat(file.absolutePath)
    } catch (_: ErrnoException) {
        null
    }
}
