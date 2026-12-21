package dev.ghosticus.vectorlayers.core.project

import dev.ghosticus.vectorlayers.core.Snapshot
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.TRUNCATE_EXISTING
import java.nio.file.StandardOpenOption.WRITE
import java.security.MessageDigest
import java.util.UUID

data class ProjectSummary(
    val id: String,
    val name: String,
    val createdAt: Long,
    val modifiedAt: Long,
    val width: Int,
    val height: Int,
    val layerCount: Int,
    val hasBacking: Boolean,
    val thumbnail: Path?
)

/** A project directory that could not be read. It is listed so the user can delete it. */
data class DamagedProject(val id: String, val reason: String)

data class ProjectListing(val projects: List<ProjectSummary>, val damaged: List<DamagedProject>)

/** A project added from a package or folder. [newId] is true when its id was already in the library. */
data class ImportedProject(val project: Project, val newId: Boolean)

/** [recoveredFromBackup] is true when the latest save was unreadable and the previous one was used. */
data class LoadedProject(val project: Project, val recoveredFromBackup: Boolean)

/**
 * Local, private project storage. Each project is a directory:
 *
 *     <id>/source.<ext>       imported bytes, unchanged
 *     <id>/original.json      immutable first conversion, written once
 *     <id>/project.json       current editable state, replaced atomically
 *     <id>/project.json.bak   the previous valid state
 *     <id>/thumbnail.png      optional preview
 *
 * New and duplicated projects are assembled in a staging directory and moved
 * into place in one step, so a partial project is never listed.
 */
class ProjectStore(val root: Path, private val clock: () -> Long = System::currentTimeMillis) {
    private val staging = root.resolve(".staging")
    private val trash = root.resolve(".trash")

    /** Test hook: called between save steps to simulate an interruption. */
    internal var interruptAfter: ((String) -> Unit)? = null

    init {
        Files.createDirectories(root)
    }

    /** Removes leftovers from interrupted operations. Safe to call on every start. */
    @Synchronized
    fun recover(): Int {
        var removed = 0
        for (dir in listOf(staging, trash)) if (Files.isDirectory(dir)) {
            Files.list(dir).use { entries -> entries.toList() }.forEach { deleteTree(it); removed++ }
        }
        projectDirs().forEach { dir ->
            Files.list(dir).use { it.toList() }.filter { it.fileName.toString().endsWith(".tmp") }
                .forEach { Files.deleteIfExists(it); removed++ }
        }
        return removed
    }

    @Synchronized
    fun list(): ProjectListing {
        val projects = mutableListOf<ProjectSummary>()
        val damaged = mutableListOf<DamagedProject>()
        for (dir in projectDirs()) {
            val id = dir.fileName.toString()
            try {
                val (project, _) = readState(dir, null)
                val thumb = dir.resolve(THUMBNAIL).takeIf { Files.isRegularFile(it) }
                projects += ProjectSummary(project.id, project.name, project.createdAt, project.modifiedAt,
                    project.source.width, project.source.height, project.state.layers.size,
                    project.state.backing != null, thumb)
            } catch (e: Exception) {
                damaged += DamagedProject(id, e.message ?: "Unreadable project")
            }
        }
        return ProjectListing(projects.sortedByDescending { it.modifiedAt }, damaged)
    }

    /** Saves a new project: source bytes, immutable original, and the initial editable state. */
    @Synchronized
    fun create(
        name: String, importedSource: SourceImage, sourceBytes: ByteArray, conversion: Snapshot,
        export: ExportPrefs = ExportPrefs()
    ): Project {
        // Only a bare display name is stored; a desktop file path must never reach the project file.
        val source = importedSource.copy(displayName = SourceImage.cleanDisplayName(importedSource.displayName))
        require(sourceBytes.size.toLong() == source.byteSize && sha256(sourceBytes) == source.sha256) {
            "Source bytes do not match their metadata"
        }
        require(conversion.metadata.size.width == source.width && conversion.metadata.size.height == source.height)
        val now = clock()
        val id = UUID.randomUUID().toString()
        val project = Project(id, Project.cleanName(name), now, now, 0, source, conversion,
            EditState.initial(conversion), export)
        val work = staging.resolve(id)
        Files.createDirectories(work)
        try {
            writeDurable(work.resolve(source.fileName), sourceBytes)
            writeDurable(work.resolve(ORIGINAL), ProjectCodec.encodeOriginal(id, now, source, conversion))
            writeDurable(work.resolve(STATE), ProjectCodec.encodeProject(project))
            interruptAfter?.invoke("create")
            move(work, root.resolve(id))
        } catch (e: Throwable) {
            deleteTree(work)
            throw e
        }
        return project
    }

    @Synchronized
    fun load(id: String): LoadedProject {
        val dir = dirOf(id)
        if (!Files.isDirectory(dir)) throw ProjectFormatException("Project not found")
        val original = try {
            ProjectCodec.decodeOriginal(Files.readAllBytes(dir.resolve(ORIGINAL)), id)
        } catch (e: NoSuchFileException) {
            throw ProjectFormatException("The original conversion is missing")
        }
        return readState(dir, original)
    }

    /** Replaces the current state atomically and keeps the previous valid state as a backup. */
    @Synchronized
    fun save(project: Project): Project {
        val dir = dirOf(project.id)
        if (!Files.isDirectory(dir)) throw ProjectFormatException("Project not found")
        val next = project.copy(modifiedAt = maxOf(clock(), project.createdAt), revision = project.revision + 1)
        val bytes = ProjectCodec.encodeProject(next)
        // Never replace a good file with one this build cannot read back.
        ProjectCodec.decodeProject(bytes, project.original)
        val state = dir.resolve(STATE)
        val tmp = dir.resolve("$STATE.tmp")
        writeDurable(tmp, bytes)
        interruptAfter?.invoke("written")
        if (Files.exists(state)) {
            val previous = Files.readAllBytes(state)
            val valid = try { ProjectCodec.decodeProject(previous, null); true } catch (e: ProjectFormatException) { false }
            if (valid) replaceDurable(dir.resolve(BACKUP), previous)
        }
        interruptAfter?.invoke("backup")
        move(tmp, state)
        return next
    }

    @Synchronized
    fun rename(id: String, name: String): Project {
        val project = load(id).project
        return save(project.copy(name = Project.cleanName(name)))
    }

    /** Copies source, original and current state into a new project with its own id. */
    @Synchronized
    fun duplicate(id: String, name: String? = null): Project {
        val loaded = load(id).project
        val now = clock()
        val newId = UUID.randomUUID().toString()
        val copy = loaded.copy(
            id = newId,
            name = Project.cleanName(name ?: copyName(loaded.name)),
            createdAt = now, modifiedAt = now, revision = 0
        )
        val from = dirOf(id)
        val work = staging.resolve(newId)
        Files.createDirectories(work)
        try {
            writeDurable(work.resolve(copy.source.fileName), readSource(id))
            writeDurable(work.resolve(ORIGINAL), ProjectCodec.encodeOriginal(newId, now, copy.source, copy.original))
            writeDurable(work.resolve(STATE), ProjectCodec.encodeProject(copy))
            from.resolve(THUMBNAIL).takeIf { Files.isRegularFile(it) }?.let {
                writeDurable(work.resolve(THUMBNAIL), Files.readAllBytes(it))
            }
            move(work, root.resolve(newId))
        } catch (e: Throwable) {
            deleteTree(work)
            throw e
        }
        return copy
    }

    /** Moves the project out of the library in one step, then removes its files. */
    @Synchronized
    fun delete(id: String) {
        val dir = dirOf(id)
        if (!Files.isDirectory(dir)) return
        Files.createDirectories(trash)
        val target = trash.resolve(id)
        deleteTree(target)
        move(dir, target)
        deleteTree(target)
    }

    /** The imported bytes, verified against the stored checksum. */
    @Synchronized
    fun readSource(id: String): ByteArray {
        val dir = dirOf(id)
        val project = readState(dir, null).project
        val bytes = Files.readAllBytes(dir.resolve(project.source.fileName))
        if (sha256(bytes) != project.source.sha256) throw ProjectFormatException("The stored source image is damaged")
        return bytes
    }

    @Synchronized
    fun writeThumbnail(id: String, png: ByteArray) {
        val dir = dirOf(id)
        if (Files.isDirectory(dir)) replaceDurable(dir.resolve(THUMBNAIL), png)
    }

    fun thumbnail(id: String): Path? = dirOf(id).resolve(THUMBNAIL).takeIf { Files.isRegularFile(it) }

    /**
     * The files that make up a complete copy of project [id], read and validated: the verified
     * source, the immutable original, the current state (re-encoded from what was loaded, so a
     * recovered backup is carried rather than a damaged file) and the thumbnail when present.
     */
    @Synchronized
    fun exportFiles(id: String): Map<String, ByteArray> {
        val dir = dirOf(id)
        val project = load(id).project
        val files = LinkedHashMap<String, ByteArray>()
        files[project.source.fileName] = readSource(id)
        files[ORIGINAL] = Files.readAllBytes(dir.resolve(ORIGINAL))
        files[STATE] = ProjectCodec.encodeProject(project)
        dir.resolve(THUMBNAIL).takeIf { Files.isRegularFile(it) }?.let { files[THUMBNAIL] = Files.readAllBytes(it) }
        return files
    }

    /**
     * Adds a project copied from elsewhere (another device, a package or a folder) after checking
     * it completely: both documents decode and agree, and the source matches its checksum. If the
     * library already holds a project with the same id, the copy gets a new id, so nothing is
     * overwritten. Like [create], the folder is assembled in staging and moved into place in one step.
     */
    @Synchronized
    fun importFiles(files: Map<String, ByteArray>): ImportedProject {
        val stateBytes = files[STATE] ?: throw ProjectFormatException("project.json is missing")
        val originalBytes = files[ORIGINAL] ?: throw ProjectFormatException("original.json is missing")
        val summary = ProjectCodec.decodeProject(stateBytes, null)
        val original = ProjectCodec.decodeOriginal(originalBytes, summary.id)
        val project = ProjectCodec.decodeProject(stateBytes, original)
        val source = files[project.source.fileName] ?: throw ProjectFormatException("${project.source.fileName} is missing")
        if (source.size.toLong() != project.source.byteSize || sha256(source) != project.source.sha256)
            throw ProjectFormatException("The source image does not match its checksum")
        val unexpected = files.keys - setOf(STATE, ORIGINAL, THUMBNAIL, project.source.fileName)
        if (unexpected.isNotEmpty()) throw ProjectFormatException("Unexpected file ${unexpected.first()}")
        val thumbnail = files[THUMBNAIL]?.takeIf { it.size >= 8 && it[0] == 0x89.toByte() && it[1] == 'P'.code.toByte() }

        val renamed = Files.exists(root.resolve(project.id))
        val id = if (renamed) UUID.randomUUID().toString() else project.id
        val adopted = if (renamed) project.copy(id = id, revision = 0) else project
        val work = staging.resolve(id)
        Files.createDirectories(work)
        try {
            writeDurable(work.resolve(adopted.source.fileName), source)
            writeDurable(work.resolve(ORIGINAL),
                if (renamed) ProjectCodec.encodeOriginal(id, adopted.createdAt, adopted.source, original) else originalBytes)
            writeDurable(work.resolve(STATE), if (renamed) ProjectCodec.encodeProject(adopted) else stateBytes)
            thumbnail?.let { writeDurable(work.resolve(THUMBNAIL), it) }
            move(work, root.resolve(id))
        } catch (e: Throwable) {
            deleteTree(work)
            throw e
        }
        return ImportedProject(load(id).project, renamed)
    }

    // ---- Internals ----

    private fun readState(dir: Path, original: Snapshot?): LoadedProject {
        val id = dir.fileName.toString()
        val primary = dir.resolve(STATE)
        val backup = dir.resolve(BACKUP)
        val first = try {
            ProjectCodec.decodeProject(Files.readAllBytes(primary), original)
        } catch (e: Exception) {
            if (e !is ProjectFormatException && e !is IOException) throw e
            if (!Files.exists(backup)) throw (e as? ProjectFormatException ?: ProjectFormatException("Project state is missing"))
            val recovered = try { ProjectCodec.decodeProject(Files.readAllBytes(backup), original) }
                catch (b: ProjectFormatException) { throw ProjectFormatException("Project and backup are both unreadable: ${e.message}") }
            if (recovered.id != id) throw ProjectFormatException("Backup belongs to a different project")
            return LoadedProject(recovered, true)
        }
        if (first.id != id) throw ProjectFormatException("Project id does not match its folder")
        return LoadedProject(first, false)
    }

    private fun projectDirs(): List<Path> = Files.list(root).use { entries ->
        entries.filter { Files.isDirectory(it) && ProjectCodec.isProjectId(it.fileName.toString()) }.toList()
    }

    private fun dirOf(id: String): Path {
        require(ProjectCodec.isProjectId(id)) { "Invalid project id" }
        return root.resolve(id)
    }

    private fun copyName(name: String): String {
        val base = "Copy of $name"
        return if (base.length <= Project.MAX_NAME) base else base.take(Project.MAX_NAME).trimEnd()
    }

    private fun writeDurable(path: Path, bytes: ByteArray) {
        FileChannel.open(path, CREATE, TRUNCATE_EXISTING, WRITE).use { channel ->
            val buffer = ByteBuffer.wrap(bytes)
            while (buffer.hasRemaining()) channel.write(buffer)
            channel.force(true)
        }
    }

    private fun replaceDurable(path: Path, bytes: ByteArray) {
        val tmp = path.resolveSibling(path.fileName.toString() + ".tmp")
        writeDurable(tmp, bytes)
        move(tmp, path)
    }

    private fun move(from: Path, to: Path) {
        try {
            Files.move(from, to, ATOMIC_MOVE, REPLACE_EXISTING)
        } catch (e: AtomicMoveNotSupportedException) {
            Files.move(from, to, REPLACE_EXISTING)
        }
    }

    private fun deleteTree(path: Path) {
        if (!Files.exists(path)) return
        Files.walk(path).use { it.sorted(Comparator.reverseOrder()).toList() }.forEach { Files.deleteIfExists(it) }
    }

    companion object {
        const val STATE = "project.json"
        const val BACKUP = "project.json.bak"
        const val ORIGINAL = "original.json"
        const val THUMBNAIL = "thumbnail.png"

        fun sha256(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

        fun sourceFileName(mime: String) = when (mime) {
            "image/png" -> "source.png"
            "image/jpeg" -> "source.jpg"
            "image/webp" -> "source.webp"
            else -> throw IllegalArgumentException("Unsupported image type $mime")
        }
    }
}
