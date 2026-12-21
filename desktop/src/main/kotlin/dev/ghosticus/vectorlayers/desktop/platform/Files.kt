package dev.ghosticus.vectorlayers.desktop.platform

import dev.ghosticus.vectorlayers.core.project.ExportFile
import dev.ghosticus.vectorlayers.core.project.ProjectPackage
import dev.ghosticus.vectorlayers.core.workflow.ImageImport
import dev.ghosticus.vectorlayers.core.workflow.ImportException
import java.awt.FileDialog
import java.awt.Frame
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/** File choices the app asks for. The real implementation uses native dialogs; tests supply their own. */
interface DesktopDialogs {
    /** An image to import, or null when canceled. */
    fun openImage(startDir: Path?): Path?
    /** A project package (.imgsvg) or a project folder's project.json, or null. */
    fun openProject(startDir: Path?): Path?
    /** Where to save one file; the dialog asks before replacing an existing file. */
    fun saveFile(startDir: Path?, suggestedName: String, extension: String): Path?
    /** Location and name for a new folder of exported files. */
    fun saveFolder(startDir: Path?, suggestedName: String): Path?
}

/** Native file dialogs through AWT's FileDialog. */
class NativeDialogs(private val owner: () -> Frame?) : DesktopDialogs {
    private fun show(title: String, mode: Int, dir: Path?, file: String?): Path? {
        val dialog = FileDialog(owner(), title, mode)
        dir?.takeIf { Files.isDirectory(it) }?.let { dialog.directory = it.toString() }
        // Windows accepts semicolon-separated wildcards. Cocoa treats them as a literal name.
        if (mode == FileDialog.SAVE || !isMac) dialog.file = file
        return try {
            dialog.isVisible = true
            dialog.files.firstOrNull()?.toPath()
        } finally {
            dialog.dispose()
        }
    }

    override fun openImage(startDir: Path?) =
        show("Open image (PNG, JPEG or WebP)", FileDialog.LOAD, startDir, ImageImport.EXTENSIONS.joinToString(";") { "*.$it" })

    override fun openProject(startDir: Path?) =
        show("Import project (.${ProjectPackage.EXTENSION} or project.json)", FileDialog.LOAD, startDir,
            "*.${ProjectPackage.EXTENSION};project.json")

    override fun saveFile(startDir: Path?, suggestedName: String, extension: String): Path? {
        val chosen = show("Save $extension", FileDialog.SAVE, startDir, suggestedName) ?: return null
        val name = chosen.fileName.toString()
        return if (name.endsWith(".$extension", ignoreCase = true)) chosen else chosen.resolveSibling("$name.$extension")
    }

    override fun saveFolder(startDir: Path?, suggestedName: String) =
        show("Name the new folder for the exported files", FileDialog.SAVE, startDir, suggestedName)
}

/** Reads and writes user-chosen files. Writes are complete or absent: never a partial file or folder. */
object DesktopFiles {
    class WriteException(message: String) : Exception(message)

    /** Reads a chosen image with the same limits and messages as Android. */
    fun readImage(path: Path): ByteArray {
        val name = path.fileName?.toString() ?: "image"
        val extension = name.substringAfterLast('.', "").lowercase()
        if (Files.isDirectory(path)) throw ImportException("$name is a folder. Choose a PNG, JPEG or WebP image.")
        try {
            ImageImport.checkDeclared(Files.size(path), mimeFor(extension))
            val bytes = Files.readAllBytes(path)
            if (bytes.size > ImageImport.MAX_BYTES) throw ImportException("This file is larger than the 32 MB limit.")
            return bytes
        } catch (e: NoSuchFileException) {
            throw ImportException("The file is no longer available.")
        } catch (e: AccessDeniedException) {
            throw ImportException("Permission to read this file was denied.")
        } catch (e: IOException) {
            throw ImportException("The file could not be read.")
        }
    }

    /** A type hint from the extension, used only to reject obviously unsupported files early. */
    fun mimeFor(extension: String): String? = when (extension) {
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        "bmp" -> "image/bmp"
        "tif", "tiff" -> "image/tiff"
        "heic", "heif" -> "image/heic"
        "avif" -> "image/avif"
        "svg" -> "image/svg+xml"
        else -> null
    }

    /** Writes [file] to [target] through a temporary file, replacing it only when complete. */
    fun writeSingle(target: Path, file: ExportFile): Path {
        val tmp = target.resolveSibling(".${target.fileName}.${System.nanoTime()}.tmp")
        try {
            Files.write(tmp, file.text.toByteArray(Charsets.UTF_8))
            move(tmp, target)
            return target
        } catch (e: Exception) {
            runCatching { Files.deleteIfExists(tmp) }
            throw WriteException("Could not write ${target.fileName}: ${e.message ?: "write failed"}")
        }
    }

    /**
     * Creates a new folder at [requested] (or "name (2)" and so on if that exists) and writes every
     * file into it. If anything fails, the folder is removed again. Returns the folder created.
     */
    fun writeFolder(requested: Path, files: List<ExportFile>): Path {
        val folder = createUnique(requested)
        try {
            for (file in files) Files.write(folder.resolve(file.name), file.text.toByteArray(Charsets.UTF_8))
            return folder
        } catch (e: Exception) {
            runCatching { deleteTree(folder) }
            throw WriteException("Export stopped: ${e.message ?: "write failed"}. No partial folder was kept.")
        }
    }

    fun createUnique(requested: Path): Path {
        val parent = requested.toAbsolutePath().parent ?: throw WriteException("Choose a folder location.")
        val base = requested.fileName.toString().trim().ifEmpty { "export" }
        var n = 1
        while (true) {
            val candidate = parent.resolve(if (n == 1) base else "$base ($n)")
            try {
                return Files.createDirectory(candidate)
            } catch (e: FileAlreadyExistsException) {
                n++
                if (n > 999) throw WriteException("Could not find a free folder name next to $base.")
            } catch (e: IOException) {
                throw WriteException("Could not create the folder: ${e.message}")
            }
        }
    }

    fun deleteTree(path: Path) {
        if (!Files.exists(path)) return
        Files.walk(path).use { it.sorted(Comparator.reverseOrder()).toList() }.forEach { Files.deleteIfExists(it) }
    }

    private fun move(from: Path, to: Path) {
        try {
            Files.move(from, to, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (e: AtomicMoveNotSupportedException) {
            Files.move(from, to, StandardCopyOption.REPLACE_EXISTING)
        }
    }
}
