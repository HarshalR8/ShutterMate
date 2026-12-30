package dev.shuttermate.model

import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import java.io.File

/** Finds .litertlm files in shared storage. Models are used in place (needs All files access). */
object ModelStore {
    private val searchDirs = listOf("Documents", "Download", "Models")

    fun hasAllFilesAccess(): Boolean = Environment.isExternalStorageManager()

    fun scan(): List<File> {
        val root = Environment.getExternalStorageDirectory()
        return searchDirs
            .map { File(root, it) }
            .flatMap { dir -> dir.walkTopDown().maxDepth(2).filter { it.isFile && it.name.endsWith(".litertlm") }.toList() }
            .distinctBy { it.absolutePath }
            .sortedBy { it.name }
    }

    /**
     * Turns a file-picker Uri into a real path. Works for the external storage provider
     * ("primary:Documents/x.litertlm") and raw Downloads ids; returns null otherwise.
     */
    fun pathFromUri(uri: Uri): String? {
        val docId = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull() ?: return null
        val root = Environment.getExternalStorageDirectory().absolutePath
        return when {
            docId.startsWith("primary:") -> "$root/${docId.removePrefix("primary:")}"
            docId.startsWith("raw:") -> docId.removePrefix("raw:")
            else -> null
        }?.takeIf { File(it).isFile }
    }
}
