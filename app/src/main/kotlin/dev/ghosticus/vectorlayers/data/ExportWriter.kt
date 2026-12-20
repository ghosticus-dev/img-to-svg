package dev.ghosticus.vectorlayers.data

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import dev.ghosticus.vectorlayers.core.project.ExportFile
import java.io.IOException

/**
 * Writes rendered exports to locations chosen in the system file dialogs.
 * Files are rendered and validated in memory first; a failed write removes
 * the partial document. The saved project is never touched.
 */
object ExportWriter {
    class WriteException(message: String) : Exception(message)

    fun writeSingle(resolver: ContentResolver, uri: Uri, file: ExportFile) {
        try {
            write(resolver, uri, file)
        } catch (e: Exception) {
            runCatching { DocumentsContract.deleteDocument(resolver, uri) }
            throw WriteException("Could not write ${file.name}: ${e.message ?: "write failed"}")
        }
    }

    /**
     * Creates a folder inside the chosen tree and writes each file into it.
     * Returns the folder name. Providers rename on collision rather than overwrite.
     */
    fun writeAll(resolver: ContentResolver, tree: Uri, folderName: String, files: List<ExportFile>): String {
        val root = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val folder = try {
            DocumentsContract.createDocument(resolver, root, DocumentsContract.Document.MIME_TYPE_DIR, folderName)
        } catch (e: Exception) { null } ?: throw WriteException("Could not create a folder in the chosen location.")
        val written = mutableListOf<Uri>()
        try {
            for (file in files) {
                val doc = DocumentsContract.createDocument(resolver, folder, file.mime, file.name)
                    ?: throw IOException("could not create ${file.name}")
                written += doc
                write(resolver, doc, file)
            }
        } catch (e: Exception) {
            runCatching { DocumentsContract.deleteDocument(resolver, folder) }
            throw WriteException("Export stopped: ${e.message ?: "write failed"}. No partial folder was kept.")
        }
        return queryName(resolver, folder) ?: folderName
    }

    fun queryName(resolver: ContentResolver, uri: Uri): String? = runCatching {
        resolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    }.getOrNull()

    private fun write(resolver: ContentResolver, uri: Uri, file: ExportFile) {
        val stream = resolver.openOutputStream(uri, "wt") ?: throw IOException("no output stream")
        stream.use {
            it.write(file.text.toByteArray(Charsets.UTF_8))
            it.flush()
        }
    }
}
