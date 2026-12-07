package com.sanctum.tower.terminal.filepicker

import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.os.Build
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import android.webkit.MimeTypeMap
import com.sanctum.tower.R
import com.sanctum.tower.terminal.SanctumTermuxConstants
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.nio.file.Files

class VeritasDocumentsProvider : DocumentsProvider() {

    override fun onCreate(): Boolean = true

    override fun queryRoots(projection: Array<out String>?): Cursor {
        val ctx = requireProviderContext()
        val baseDir = ensureBaseDir(ctx)
        val result = MatrixCursor(projection ?: DEFAULT_ROOT_PROJECTION)
        result.newRow().apply {
            add(Root.COLUMN_ROOT_ID, ROOT_ID)
            add(Root.COLUMN_DOCUMENT_ID, ROOT_ID)
            add(Root.COLUMN_ICON, R.mipmap.ic_launcher)
            add(Root.COLUMN_TITLE, ctx.getString(R.string.documents_root_title))
            add(Root.COLUMN_SUMMARY, ctx.getString(R.string.documents_root_summary))
            add(Root.COLUMN_MIME_TYPES, "*/*")
            add(
                Root.COLUMN_FLAGS,
                Root.FLAG_SUPPORTS_CREATE or
                    Root.FLAG_LOCAL_ONLY or
                    Root.FLAG_SUPPORTS_IS_CHILD
            )
            add(Root.COLUMN_AVAILABLE_BYTES, baseDir.usableSpace)
        }
        return result
    }

    override fun queryDocument(documentId: String?, projection: Array<out String>?): Cursor {
        val id = documentId?.takeIf { it.isNotEmpty() } ?: ROOT_ID
        val file = resolveSafeFile(id)
        if (!file.exists()) {
            throw FileNotFoundException("Document does not exist: $id")
        }
        val baseCanonical = ensureBaseDir(requireProviderContext()).canonicalFile
        val canonicalId = getDocIdForCanonical(baseCanonical, file)
        val result = MatrixCursor(projection ?: DEFAULT_DOCUMENT_PROJECTION)
        includeFile(result, canonicalId, file)
        return result
    }

    override fun queryChildDocuments(
        parentDocumentId: String?,
        projection: Array<out String>?,
        sortOrder: String?
    ): Cursor {
        val parentId = parentDocumentId?.takeIf { it.isNotEmpty() } ?: ROOT_ID
        val parent = resolveSafeFile(parentId)
        if (!parent.exists() || !parent.isDirectory) {
            throw FileNotFoundException("Parent directory does not exist: $parentId")
        }
        val baseCanonical = ensureBaseDir(requireProviderContext()).canonicalFile
        val parentCanonical = parent.canonicalFile
        val result = MatrixCursor(projection ?: DEFAULT_DOCUMENT_PROJECTION)
        val children = parent.listFiles() ?: return result
        for (child in children) {
            val childCanonical = runCatching { child.canonicalFile }.getOrNull() ?: continue
            if (!isWithinBase(baseCanonical, childCanonical)) continue
            val childDocId = buildChildDocId(baseCanonical, parentCanonical, child.name)
            includeFile(result, childDocId, child)
        }
        return result
    }

    override fun openDocument(
        documentId: String?,
        mode: String?,
        signal: CancellationSignal?
    ): ParcelFileDescriptor {
        val id = documentId?.takeIf { it.isNotEmpty() }
            ?: throw FileNotFoundException("Missing documentId")
        if (id == ROOT_ID) {
            throw FileNotFoundException("Cannot open directory as stream: $id")
        }
        val ctx = requireProviderContext()
        val baseCanonical = ensureBaseDir(ctx).canonicalFile
        val candidate = validateRelativeCandidate(baseCanonical, stripRootPrefixIfPresent(id))
        val parentCanonical = runCatching { candidate.parentFile?.canonicalFile }.getOrNull()
            ?: throw SecurityException("Path escapes Veritas home: $id")
        if (!isWithinBase(baseCanonical, parentCanonical)) {
            throw SecurityException("Path escapes Veritas home: $id")
        }

        val requestedMode = mode?.takeIf { it.isNotEmpty() } ?: "r"
        val parsedMode = ParcelFileDescriptor.parseMode(requestedMode)
        val isWrite = (parsedMode and ParcelFileDescriptor.MODE_WRITE_ONLY) != 0 ||
            (parsedMode and ParcelFileDescriptor.MODE_READ_WRITE) != 0

        if (isWrite) {
            if (!parentCanonical.isDirectory) {
                throw FileNotFoundException("Parent directory does not exist: $id")
            }
            if (isSymlinkNoFollow(File(parentCanonical, candidate.name))) {
                throw SecurityException("Symlinks are not allowed: $id")
            }
        }

        val file = resolveSafeFile(id)
        if (file.isDirectory) {
            throw FileNotFoundException("Cannot open directory as stream: $id")
        }
        val existedBefore = file.exists()
        if (!existedBefore && !isWrite) {
            throw FileNotFoundException("Document does not exist: $id")
        }

        var effectiveMode = parsedMode
        if (isWrite) {
            if (!existedBefore) {
                effectiveMode = effectiveMode or ParcelFileDescriptor.MODE_CREATE
            }
            if ((parsedMode and ParcelFileDescriptor.MODE_WRITE_ONLY) != 0 &&
                (parsedMode and ParcelFileDescriptor.MODE_APPEND) == 0 &&
                (parsedMode and ParcelFileDescriptor.MODE_READ_WRITE) == 0
            ) {
                effectiveMode = effectiveMode or ParcelFileDescriptor.MODE_TRUNCATE
            }
        }

        val pfd = ParcelFileDescriptor.open(file, effectiveMode)
        if (isWrite && !existedBefore) {
            notifyChildChange(ctx, baseCanonical, parentCanonical)
        }
        return pfd
    }

    override fun createDocument(
        parentDocumentId: String?,
        mimeType: String?,
        displayName: String?
    ): String {
        val parentId = parentDocumentId?.takeIf { it.isNotEmpty() } ?: ROOT_ID
        val parent = resolveSafeFile(parentId)
        if (!parent.exists() || !parent.isDirectory) {
            throw FileNotFoundException("Parent directory does not exist: $parentId")
        }
        val safeName = validateDisplayName(displayName)
        val ctx = requireProviderContext()
        val baseCanonical = ensureBaseDir(ctx).canonicalFile
        val parentCanonical = parent.canonicalFile
        val isDir = Document.MIME_TYPE_DIR == mimeType

        val candidate = allocateNonCollidingTarget(parentCanonical, safeName, isDir)
        if (isSymlinkNoFollow(candidate)) {
            throw SecurityException("Symlinks are not allowed: ${candidate.name}")
        }
        val candidateCanonical = candidate.canonicalFile
        if (!isWithinBase(baseCanonical, candidateCanonical) || candidateCanonical == baseCanonical) {
            throw SecurityException("Target path escapes Veritas home")
        }

        val created = if (isDir) {
            candidate.mkdir()
        } else {
            candidate.createNewFile()
        }
        if (!created) {
            throw FileNotFoundException("Unable to create document: ${candidate.name}")
        }
        notifyChildChange(ctx, baseCanonical, parentCanonical)
        return getDocIdForCanonical(baseCanonical, candidate.canonicalFile)
    }

    override fun deleteDocument(documentId: String?) {
        val id = documentId?.takeIf { it.isNotEmpty() }
            ?: throw FileNotFoundException("Missing documentId")
        if (id == ROOT_ID) {
            throw SecurityException("Cannot delete Veritas home root")
        }
        val target = resolveSafeDirectEntry(id)
        val ctx = requireProviderContext()
        val baseCanonical = ensureBaseDir(ctx).canonicalFile
        if (target.canonicalFile == baseCanonical) {
            throw SecurityException("Cannot delete Veritas home root")
        }
        if (!target.exists()) {
            throw FileNotFoundException("Document does not exist: $id")
        }
        val parentCanonical = target.parentFile?.canonicalFile
        if (!deleteRecursivelyNoFollow(target)) {
            throw FileNotFoundException("Failed to delete document: $id")
        }
        if (parentCanonical != null && isWithinBase(baseCanonical, parentCanonical)) {
            notifyChildChange(ctx, baseCanonical, parentCanonical)
        }
    }

    override fun renameDocument(documentId: String?, displayName: String?): String {
        val id = documentId?.takeIf { it.isNotEmpty() }
            ?: throw FileNotFoundException("Missing documentId")
        if (id == ROOT_ID) {
            throw SecurityException("Cannot rename Veritas home root")
        }
        val source = resolveSafeDirectEntry(id)
        val ctx = requireProviderContext()
        val baseCanonical = ensureBaseDir(ctx).canonicalFile
        if (source.canonicalFile == baseCanonical) {
            throw SecurityException("Cannot rename Veritas home root")
        }
        if (!source.exists()) {
            throw FileNotFoundException("Document does not exist: $id")
        }
        if (isSymlinkNoFollow(source)) {
            throw SecurityException("Symlinks are not allowed: $id")
        }
        val safeName = validateDisplayName(displayName)
        val parent = source.parentFile ?: throw FileNotFoundException("Missing parent directory")
        val target = File(parent, safeName)
        if (isSymlinkNoFollow(target)) {
            throw SecurityException("Symlinks are not allowed: $safeName")
        }
        val targetCanonical = target.canonicalFile
        if (!isWithinBase(baseCanonical, targetCanonical) || targetCanonical == baseCanonical) {
            throw SecurityException("Target path escapes Veritas home")
        }
        if (target.exists()) {
            throw FileNotFoundException("Destination already exists: $safeName")
        }
        if (!source.renameTo(target)) {
            throw FileNotFoundException("Failed to rename document to: $safeName")
        }
        val parentCanonical = parent.canonicalFile
        if (isWithinBase(baseCanonical, parentCanonical)) {
            notifyChildChange(ctx, baseCanonical, parentCanonical)
        }
        return getDocIdForCanonical(baseCanonical, target.canonicalFile)
    }

    override fun copyDocument(sourceDocumentId: String?, targetParentDocumentId: String?): String {
        val sourceId = sourceDocumentId?.takeIf { it.isNotEmpty() }
            ?: throw FileNotFoundException("Missing sourceDocumentId")
        val targetParentId = targetParentDocumentId?.takeIf { it.isNotEmpty() } ?: ROOT_ID
        if (sourceId == ROOT_ID) {
            throw SecurityException("Cannot copy Veritas home root")
        }
        val ctx = requireProviderContext()
        val baseCanonical = ensureBaseDir(ctx).canonicalFile
        val source = resolveSafeFile(sourceId)
        if (!source.exists()) {
            throw FileNotFoundException("Source document does not exist: $sourceId")
        }
        if (source == baseCanonical) {
            throw SecurityException("Cannot copy Veritas home root")
        }
        if (isSymlinkNoFollow(source)) {
            throw SecurityException("Symlinks are not allowed: $sourceId")
        }
        val targetParent = resolveSafeFile(targetParentId)
        if (!targetParent.exists() || !targetParent.isDirectory) {
            throw FileNotFoundException("Target parent directory does not exist: $targetParentId")
        }
        val sourceCanonical = source.canonicalFile
        val targetParentCanonical = targetParent.canonicalFile
        if (sourceCanonical.isDirectory && isWithinBase(sourceCanonical, targetParentCanonical)) {
            throw SecurityException("Cannot copy directory into itself")
        }

        val target = allocateNonCollidingTarget(targetParentCanonical, source.name, source.isDirectory)
        if (isSymlinkNoFollow(target)) {
            throw SecurityException("Symlinks are not allowed: ${target.name}")
        }
        val targetCanonical = target.canonicalFile
        if (!isWithinBase(baseCanonical, targetCanonical) || targetCanonical == baseCanonical) {
            throw SecurityException("Target path escapes Veritas home")
        }
        if (!copyRecursivelyNoFollow(sourceCanonical, target)) {
            deleteRecursivelyNoFollow(target)
            throw FileNotFoundException("Failed to copy document: $sourceId")
        }
        notifyChildChange(ctx, baseCanonical, targetParentCanonical)
        return getDocIdForCanonical(baseCanonical, target.canonicalFile)
    }

    override fun moveDocument(
        sourceDocumentId: String?,
        sourceParentDocumentId: String?,
        targetParentDocumentId: String?
    ): String {
        val sourceId = sourceDocumentId?.takeIf { it.isNotEmpty() }
            ?: throw FileNotFoundException("Missing sourceDocumentId")
        val targetParentId = targetParentDocumentId?.takeIf { it.isNotEmpty() } ?: ROOT_ID
        if (sourceId == ROOT_ID) {
            throw SecurityException("Cannot move Veritas home root")
        }
        val ctx = requireProviderContext()
        val baseCanonical = ensureBaseDir(ctx).canonicalFile
        val source = resolveSafeDirectEntry(sourceId)
        if (!source.exists()) {
            throw FileNotFoundException("Source document does not exist: $sourceId")
        }
        val sourceCanonical = source.canonicalFile
        if (sourceCanonical == baseCanonical) {
            throw SecurityException("Cannot move Veritas home root")
        }
        if (isSymlinkNoFollow(source)) {
            throw SecurityException("Symlinks are not allowed: $sourceId")
        }
        val targetParent = resolveSafeFile(targetParentId)
        if (!targetParent.exists() || !targetParent.isDirectory) {
            throw FileNotFoundException("Target parent directory does not exist: $targetParentId")
        }
        val targetParentCanonical = targetParent.canonicalFile
        val sourceParentCanonical = source.parentFile?.canonicalFile
        if (targetParentCanonical == sourceParentCanonical) {
            return getDocIdForCanonical(baseCanonical, sourceCanonical)
        }
        if (sourceCanonical.isDirectory && isWithinBase(sourceCanonical, targetParentCanonical)) {
            throw SecurityException("Cannot move directory into itself")
        }

        val target = allocateNonCollidingTarget(targetParentCanonical, source.name, source.isDirectory)
        if (isSymlinkNoFollow(target)) {
            throw SecurityException("Symlinks are not allowed: ${target.name}")
        }
        val targetCanonical = target.canonicalFile
        if (!isWithinBase(baseCanonical, targetCanonical) || targetCanonical == baseCanonical) {
            throw SecurityException("Target path escapes Veritas home")
        }
        if (!source.renameTo(target)) {
            if (!copyRecursivelyNoFollow(sourceCanonical, target)) {
                deleteRecursivelyNoFollow(target)
                throw FileNotFoundException("Failed to move document: $sourceId")
            }
            if (!deleteRecursivelyNoFollow(source)) {
                throw FileNotFoundException("Failed to remove moved source: $sourceId")
            }
        }
        if (sourceParentCanonical != null && isWithinBase(baseCanonical, sourceParentCanonical)) {
            notifyChildChange(ctx, baseCanonical, sourceParentCanonical)
        }
        notifyChildChange(ctx, baseCanonical, targetParentCanonical)
        return getDocIdForCanonical(baseCanonical, target.canonicalFile)
    }

    override fun isChildDocument(parentDocumentId: String?, documentId: String?): Boolean {
        val parentId = parentDocumentId?.takeIf { it.isNotEmpty() } ?: ROOT_ID
        val docId = documentId?.takeIf { it.isNotEmpty() } ?: return false
        return runCatching {
            val baseCanonical = ensureBaseDir(requireProviderContext()).canonicalFile
            val parent = resolveSafeFile(parentId)
            val child = resolveSafeFile(docId)
            if (!isWithinBase(baseCanonical, parent) || !isWithinBase(baseCanonical, child)) {
                return false
            }
            if (child == parent) return true
            val parentPrefix = withTrailingSeparator(parent.path)
            child.path.startsWith(parentPrefix)
        }.getOrDefault(false)
    }

    private fun includeFile(cursor: MatrixCursor, docId: String, file: File) {
        val ctx = requireProviderContext()
        val baseCanonical = ensureBaseDir(ctx).canonicalFile
        val isRoot = docId == ROOT_ID || runCatching { file.canonicalFile == baseCanonical }.getOrDefault(false)
        val isDir = file.isDirectory

        var flags = 0
        if (isDir) {
            if (file.canWrite()) {
                flags = flags or Document.FLAG_DIR_SUPPORTS_CREATE
            }
        } else {
            if (file.canWrite()) {
                flags = flags or Document.FLAG_SUPPORTS_WRITE
            }
        }
        if (!isRoot) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                flags = flags or Document.FLAG_SUPPORTS_COPY
            }
            if (file.parentFile?.canWrite() == true) {
                flags = flags or Document.FLAG_SUPPORTS_DELETE or Document.FLAG_SUPPORTS_RENAME
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    flags = flags or Document.FLAG_SUPPORTS_MOVE
                }
            }
        }

        val mimeType = if (isDir) {
            Document.MIME_TYPE_DIR
        } else {
            resolveMimeType(file.name)
        }
        val displayName = if (isRoot) {
            ctx.getString(R.string.documents_root_title)
        } else {
            file.name
        }

        cursor.newRow().apply {
            add(Document.COLUMN_DOCUMENT_ID, docId)
            add(Document.COLUMN_MIME_TYPE, mimeType)
            add(Document.COLUMN_DISPLAY_NAME, displayName)
            add(Document.COLUMN_LAST_MODIFIED, file.lastModified())
            add(Document.COLUMN_FLAGS, flags)
            add(Document.COLUMN_SIZE, if (isDir) null else file.length())
        }
    }

    private fun resolveSafeFile(documentId: String): File {
        val ctx = requireProviderContext()
        val baseCanonical = ensureBaseDir(ctx).canonicalFile
        if (documentId == ROOT_ID) {
            return baseCanonical
        }
        val candidate = validateRelativeCandidate(baseCanonical, stripRootPrefixIfPresent(documentId))
        val canonical = runCatching { candidate.canonicalFile }.getOrElse {
            throw FileNotFoundException("Unable to resolve document: $documentId")
        }
        if (!isWithinBase(baseCanonical, canonical)) {
            throw SecurityException("Path escapes Veritas home: $documentId")
        }
        return canonical
    }

    private fun resolveSafeDirectEntry(documentId: String): File {
        val ctx = requireProviderContext()
        val baseCanonical = ensureBaseDir(ctx).canonicalFile
        val candidate = validateRelativeCandidate(baseCanonical, stripRootPrefixIfPresent(documentId))
        val parentCanonical = runCatching { candidate.parentFile?.canonicalFile }.getOrNull()
            ?: throw SecurityException("Path escapes Veritas home: $documentId")
        val canonical = runCatching { candidate.canonicalFile }.getOrElse {
            throw FileNotFoundException("Unable to resolve document: $documentId")
        }
        if (!isWithinBase(baseCanonical, parentCanonical) || !isWithinBase(baseCanonical, canonical)) {
            throw SecurityException("Path escapes Veritas home: $documentId")
        }
        return File(parentCanonical, candidate.name)
    }

    private fun stripRootPrefixIfPresent(documentId: String): String =
        if (documentId.startsWith("$ROOT_ID/")) {
            documentId.removePrefix("$ROOT_ID/")
        } else {
            documentId
        }

    private fun validateRelativeCandidate(baseCanonical: File, relativePath: String): File {
        if (relativePath.contains('\u0000') ||
            relativePath.contains('\\') ||
            relativePath.startsWith("/")
        ) {
            throw SecurityException("Invalid document path: $relativePath")
        }
        val segments = relativePath.split('/')
        if (segments.any { it.isEmpty() || it == "." || it == ".." }) {
            throw SecurityException("Path traversal not allowed: $relativePath")
        }
        return File(baseCanonical, relativePath)
    }

    private fun buildChildDocId(baseCanonical: File, parentCanonical: File, childName: String): String {
        if (parentCanonical == baseCanonical) return "$ROOT_ID/$childName"
        val parentRel = getDocIdForCanonical(baseCanonical, parentCanonical)
        return "$parentRel/$childName"
    }

    private fun getDocIdForCanonical(baseCanonical: File, canonicalFile: File): String {
        if (canonicalFile == baseCanonical) return ROOT_ID
        val basePrefix = withTrailingSeparator(baseCanonical.path)
        if (!canonicalFile.path.startsWith(basePrefix)) {
            throw SecurityException("Path escapes Veritas home")
        }
        return "$ROOT_ID/${canonicalFile.path.removePrefix(basePrefix)}"
    }

    private fun isWithinBase(baseCanonical: File, targetCanonical: File): Boolean {
        if (targetCanonical.path == baseCanonical.path) return true
        val basePrefix = withTrailingSeparator(baseCanonical.path)
        return targetCanonical.path.startsWith(basePrefix)
    }

    private fun validateDisplayName(displayName: String?): String {
        val trimmed = displayName?.trim().orEmpty()
        if (trimmed.isEmpty() ||
            trimmed == "." ||
            trimmed == ".." ||
            trimmed.contains('/') ||
            trimmed.contains('\\') ||
            trimmed.contains('\u0000')
        ) {
            throw SecurityException("Invalid document name: $displayName")
        }
        return trimmed
    }

    private fun allocateNonCollidingTarget(parent: File, name: String, isDir: Boolean): File {
        var candidate = File(parent, name)
        if (!candidate.exists() && !isSymlinkNoFollow(candidate)) return candidate
        val dotIdx = if (isDir) -1 else name.lastIndexOf('.')
        val base = if (dotIdx > 0) name.substring(0, dotIdx) else name
        val ext = if (dotIdx > 0) name.substring(dotIdx) else ""
        var counter = 1
        while ((candidate.exists() || isSymlinkNoFollow(candidate)) && counter < 10_000) {
            candidate = File(parent, "$base ($counter)$ext")
            counter++
        }
        return candidate
    }

    private fun copyRecursivelyNoFollow(source: File, target: File): Boolean {
        if (isSymlinkNoFollow(source)) return false
        if (source.isDirectory) {
            if (!target.exists() && !target.mkdir()) return false
            val children = source.listFiles() ?: return false
            for (child in children) {
                if (!copyRecursivelyNoFollow(child, File(target, child.name))) {
                    return false
                }
            }
            return true
        }
        return runCatching {
            FileInputStream(source).use { input ->
                FileOutputStream(target).use { output ->
                    input.copyTo(output)
                }
            }
            true
        }.getOrDefault(false)
    }

    private fun deleteRecursivelyNoFollow(file: File): Boolean {
        val isSymlink = isSymlinkNoFollow(file)

        if (!isSymlink && file.isDirectory) {
            val children = file.listFiles()
            if (children != null) {
                for (child in children) {
                    if (!deleteRecursivelyNoFollow(child)) return false
                }
            }
        }
        return file.delete()
    }

    private fun isSymlinkNoFollow(file: File): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Files.isSymbolicLink(file.toPath())
        } else {
            val parent = file.parentFile?.canonicalFile
            val canonicalTarget = file.canonicalFile
            if (parent == null) {
                canonicalTarget != file.absoluteFile
            } else {
                canonicalTarget != File(parent, file.name)
            }
        }
    }.getOrDefault(false)

    private fun notifyChildChange(ctx: Context, baseCanonical: File, parentCanonical: File) {
        runCatching {
            val parentDocId = getDocIdForCanonical(baseCanonical, parentCanonical)
            val authority = "${ctx.packageName}.documents"
            val childrenUri = DocumentsContract.buildChildDocumentsUri(authority, parentDocId)
            ctx.contentResolver.notifyChange(childrenUri, null)
        }
    }

    private fun ensureBaseDir(ctx: Context): File =
        SanctumTermuxConstants.hostHomeDir(ctx).apply {
            if (!exists()) mkdirs()
        }

    private fun requireProviderContext(): Context =
        context ?: throw FileNotFoundException("Provider context unavailable")

    private fun resolveMimeType(fileName: String): String {
        val dotIdx = fileName.lastIndexOf('.')
        if (dotIdx >= 0 && dotIdx < fileName.length - 1) {
            val ext = fileName.substring(dotIdx + 1).lowercase()
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)?.let { return it }
        }
        return "application/octet-stream"
    }

    private fun withTrailingSeparator(path: String): String =
        if (path.endsWith(File.separator)) path else path + File.separator

    companion object {
        const val ROOT_ID = "veritas_home"

        private val DEFAULT_ROOT_PROJECTION = arrayOf(
            Root.COLUMN_ROOT_ID,
            Root.COLUMN_MIME_TYPES,
            Root.COLUMN_FLAGS,
            Root.COLUMN_ICON,
            Root.COLUMN_TITLE,
            Root.COLUMN_SUMMARY,
            Root.COLUMN_DOCUMENT_ID,
            Root.COLUMN_AVAILABLE_BYTES
        )

        private val DEFAULT_DOCUMENT_PROJECTION = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_LAST_MODIFIED,
            Document.COLUMN_FLAGS,
            Document.COLUMN_SIZE
        )
    }
}
