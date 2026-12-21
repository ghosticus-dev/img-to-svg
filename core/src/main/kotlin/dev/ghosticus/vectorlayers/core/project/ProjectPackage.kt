package dev.ghosticus.vectorlayers.core.project

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Moves complete projects between libraries, devices and platforms.
 *
 * A package (`.imgsvg`) is a ZIP file holding a manifest and the project folder's files:
 *
 *     manifest.json            format, schema version, project id, and each file's size and SHA-256
 *     project/source.<ext>     the original image bytes
 *     project/original.json    the immutable first conversion
 *     project/project.json     the current editable state
 *     project/thumbnail.png    optional preview
 *
 * Nothing in a package names a path, device or platform. Reading is strict: only these entry
 * names are accepted, sizes are bounded while decompressing, every file must match the manifest,
 * and the project itself is fully validated before it is added to a library. A plain project
 * folder (for example one copied from an Android device) is accepted through [importFolder].
 */
object ProjectPackage {
    const val FORMAT = "img-to-svg.package"
    const val SCHEMA_VERSION = 1
    const val EXTENSION = "imgsvg"
    private const val MANIFEST = "manifest.json"
    private const val PREFIX = "project/"
    private const val MAX_FILE_BYTES = 96L * 1024 * 1024
    private const val MAX_TOTAL_BYTES = 192L * 1024 * 1024
    private const val MAX_ENTRIES = 8

    private val PROJECT_FILES = setOf(
        "source.png", "source.jpg", "source.webp",
        ProjectStore.ORIGINAL, ProjectStore.STATE, ProjectStore.THUMBNAIL
    )

    @Serializable
    internal class FileDoc(val name: String, val size: Long, val sha256: String)

    @Serializable
    internal class ManifestDoc(
        val format: String,
        val schemaVersion: Int,
        val projectId: String,
        val projectName: String,
        val files: List<FileDoc>
    )

    private val json = Json { prettyPrint = true; encodeDefaults = true }

    /** Writes project [id] from [store] as a package. The project is read and validated first. */
    fun write(store: ProjectStore, id: String, out: OutputStream) {
        val files = store.exportFiles(id)
        val project = ProjectCodec.decodeProject(files.getValue(ProjectStore.STATE), null)
        val manifest = ManifestDoc(FORMAT, SCHEMA_VERSION, project.id, project.name,
            files.map { (name, bytes) -> FileDoc(name, bytes.size.toLong(), ProjectStore.sha256(bytes)) })
        ZipOutputStream(out).use { zip ->
            fun put(name: String, bytes: ByteArray) {
                // A fixed time keeps packages of the same project byte-identical.
                zip.putNextEntry(ZipEntry(name).apply { time = FIXED_TIME })
                zip.write(bytes)
                zip.closeEntry()
            }
            put(MANIFEST, json.encodeToString(ManifestDoc.serializer(), manifest).toByteArray(Charsets.UTF_8))
            for ((name, bytes) in files) put(PREFIX + name, bytes)
        }
    }

    /** Copies project [id] into a new folder [target], which must not exist yet. */
    fun writeFolder(store: ProjectStore, id: String, target: Path) {
        val files = store.exportFiles(id)
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) throw ProjectFormatException("${target.fileName} already exists")
        Files.createDirectories(target)
        try {
            for ((name, bytes) in files) Files.write(target.resolve(name), bytes)
        } catch (e: Throwable) {
            Files.list(target).use { it.toList() }.forEach { Files.deleteIfExists(it) }
            Files.deleteIfExists(target)
            throw e
        }
    }

    /** Reads, checks and adds a package to [store]. Throws [ProjectFormatException] with a readable message. */
    fun read(store: ProjectStore, input: InputStream): ImportedProject {
        val entries = LinkedHashMap<String, ByteArray>()
        var total = 0L
        try {
            ZipInputStream(input).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val name = entry.name
                    if (entry.isDirectory) {
                        if (name == PREFIX) continue
                        fail("Unexpected folder $name in the package")
                    }
                    if (name != MANIFEST && !(name.startsWith(PREFIX) && name.removePrefix(PREFIX) in PROJECT_FILES))
                        fail("Unexpected file $name in the package")
                    if (name in entries) fail("$name appears twice in the package")
                    if (entries.size >= MAX_ENTRIES) fail("The package has too many files")
                    val bytes = readBounded(zip, minOf(MAX_FILE_BYTES, MAX_TOTAL_BYTES - total), name)
                    total += bytes.size
                    entries[name] = bytes
                }
            }
        } catch (e: ZipException) {
            fail("This is not a valid Img-to-SVG package, or it is damaged.")
        }
        val manifestBytes = entries.remove(MANIFEST) ?: fail("This is not an Img-to-SVG package: the manifest is missing.")
        val manifest = try {
            Json { ignoreUnknownKeys = true }.decodeFromString(ManifestDoc.serializer(), manifestBytes.toString(Charsets.UTF_8))
        } catch (e: Exception) {
            fail("The package manifest is unreadable.")
        }
        if (manifest.format != FORMAT) fail("This is not an Img-to-SVG package.")
        if (manifest.schemaVersion > SCHEMA_VERSION) fail("This package was made by a newer version of Img-to-SVG. Update the app to open it.")
        if (manifest.schemaVersion < 1) fail("The package version is invalid.")
        val files = entries.mapKeys { it.key.removePrefix(PREFIX) }
        val listed = manifest.files.associateBy { it.name }
        if (listed.size != manifest.files.size || listed.keys != files.keys) fail("The package contents do not match its manifest.")
        for ((name, bytes) in files) {
            val doc = listed.getValue(name)
            if (doc.size != bytes.size.toLong() || doc.sha256 != ProjectStore.sha256(bytes)) fail("$name is damaged (checksum mismatch).")
        }
        val stateId = ProjectCodec.decodeProject(files[ProjectStore.STATE] ?: fail("project.json is missing"), null).id
        if (stateId != manifest.projectId) fail("The package manifest names a different project.")
        return store.importFiles(files)
    }

    /**
     * Adds a project folder copied from another library. Only the project's own files are read;
     * a leftover backup or temporary file is ignored. Symbolic links are refused.
     */
    fun importFolder(store: ProjectStore, folder: Path): ImportedProject {
        if (!Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)) fail("${folder.fileName} is not a project folder.")
        if (!Files.isRegularFile(folder.resolve(ProjectStore.STATE), LinkOption.NOFOLLOW_LINKS))
            fail("${folder.fileName} is not an Img-to-SVG project folder: project.json is missing.")
        val files = LinkedHashMap<String, ByteArray>()
        var total = 0L
        for (name in PROJECT_FILES) {
            val path = folder.resolve(name)
            if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) continue
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) fail("$name is not a regular file.")
            val size = Files.size(path)
            if (size > MAX_FILE_BYTES || total + size > MAX_TOTAL_BYTES) fail("$name is too large.")
            total += size
            files[name] = Files.readAllBytes(path)
        }
        // Keep only the source the project refers to; a stray source.<other> is not part of it.
        val project = ProjectCodec.decodeProject(files.getValue(ProjectStore.STATE), null)
        files.keys.removeAll { it.startsWith("source.") && it != project.source.fileName }
        return store.importFiles(files)
    }

    private fun readBounded(input: InputStream, limit: Long, name: String): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(1 shl 16)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            if (out.size() + n > limit) fail("$name is too large.")
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    private fun fail(message: String): Nothing = throw ProjectFormatException(message)

    private const val FIXED_TIME = 946_684_800_000L // 2000-01-01 UTC
}
