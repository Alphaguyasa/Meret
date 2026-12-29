package et.alpha.meret.core.database.vault

import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption

/** What a database file holds, as far as two copies of it can be compared. */
internal data class DatabaseContents(
    val version: Int,
    val rows: Map<String, Long>,
    val schema: List<String>,
)

/** The encryption itself, apart from the decisions about files in [DatabaseFiles]. */
internal interface DatabaseCipher {
    /** Loads whatever the encryption needs. May throw, including a [LinkageError]. */
    fun load()

    /** Writes an encrypted copy of [plain] to [sealed] and says what [plain] held. */
    fun export(
        plain: File,
        sealed: File,
        key: DatabaseSecret,
    ): DatabaseContents

    /** Checks every page of [sealed] and says what it holds. Throws when it is damaged. */
    fun verify(
        sealed: File,
        key: DatabaseSecret,
    ): DatabaseContents

    /**
     * Whether [sealed] can be read with [key]. False only when it cannot be, now or
     * later; a disk that is full or busy throws instead.
     */
    fun opens(
        sealed: File,
        key: DatabaseSecret,
    ): Boolean
}

/** The file Room should open. */
internal sealed interface DatabaseFile {
    val file: File

    data class Sealed(
        override val file: File,
        val key: DatabaseSecret,
    ) : DatabaseFile

    /** Not encrypted yet. The next start tries again. */
    data class Plain(
        override val file: File,
    ) : DatabaseFile
}

/**
 * Decides which file the database is in, and moves an old one into an encrypted file.
 *
 * Until this version the database was an ordinary SQLite file. Encrypting it means
 * writing a second file and deleting the first, and a phone can lose power between any
 * two lines of that. The order is what makes it safe:
 *
 *  1. the key is stored, and read back;
 *  2. an encrypted copy is written under a temporary name;
 *  3. the copy is opened again and compared: every page, every table's row count, the
 *     schema and its version;
 *  4. the copy is renamed into place, which either happens or does not;
 *  5. only then is the old file deleted.
 *
 * Cut off before 4, the old file is untouched and still the database, and the next start
 * begins again. Cut off after it, the encrypted file is the database and the next start
 * finishes the deletion. At no point is there no complete database on the disk.
 *
 * Anything that fails before 4 leaves the phone on the old file. An app that cannot
 * encrypt is worse than one that can; an app that will not open is worse than both.
 */
internal class DatabaseFiles(
    private val plain: File,
    private val sealed: File,
    private val key: DatabaseKey,
    private val cipher: DatabaseCipher,
    private val now: () -> Long,
    /** The encrypted database can never be read again and is being moved aside. */
    private val onUnreadable: () -> Unit,
    /** Called after each step, so a test can stop the process there. */
    private val atStep: (Step) -> Unit = {},
) {
    enum class Step { KEY_STORED, EXPORTED, VERIFIED, SWAPPED, PLAIN_DELETED }

    private val temp = File(sealed.path + ".tmp")

    /** Must run before anything opens either file, and by one caller at a time. */
    fun prepare(): DatabaseFile {
        if (sealed.isFile) {
            openSealed()?.let { return it }
            // Said first: a process that stops in between says it twice, not never.
            onUnreadable()
            setAside()
        }
        return try {
            seal()
        } catch (_: Exception) {
            keepPlain()
        } catch (_: LinkageError) {
            // No SQLCipher for this phone's processor.
            keepPlain()
        }
    }

    /** The encrypted database, or null when it can never be read again. */
    private fun openSealed(): DatabaseFile.Sealed? {
        cipher.load()
        val secret = storedKey()
        if (secret == null || !cipher.opens(sealed, secret)) return null
        // Left over when an earlier start was cut off after the swap.
        deletePlain()
        return DatabaseFile.Sealed(sealed, secret)
    }

    private fun seal(): DatabaseFile {
        cipher.load()
        temp.deleteWithSidecars()

        val secret = usableKey()
        atStep(Step.KEY_STORED)

        if (!plain.isFile) {
            // A new install, or one whose database was just moved aside.
            deletePlain()
            sealed.sidecars().forEach { it.delete() }
            return DatabaseFile.Sealed(sealed, secret)
        }

        val before = cipher.export(plain, temp, secret)
        atStep(Step.EXPORTED)
        check(cipher.verify(temp, secret) == before) { "the encrypted copy differs" }
        temp.syncToDisk()
        atStep(Step.VERIFIED)

        // A stray write-ahead log would be replayed into the new file.
        sealed.sidecars().forEach { it.delete() }
        check(temp.renameTo(sealed)) { "the encrypted copy could not be moved into place" }
        syncDirectory(sealed.parentFile)
        atStep(Step.SWAPPED)

        deletePlain()
        atStep(Step.PLAIN_DELETED)
        return DatabaseFile.Sealed(sealed, secret)
    }

    private fun keepPlain(): DatabaseFile {
        temp.deleteWithSidecars()
        return DatabaseFile.Plain(plain)
    }

    /** No encrypted database exists here, so a key that is gone has nothing left to open. */
    private fun usableKey(): DatabaseSecret = storedKey() ?: key.create()

    /** The key, or null when there is none that can be read, now or later. */
    private fun storedKey(): DatabaseSecret? = try {
        key.read()
    } catch (_: KeyLostException) {
        null
    }

    /** Never throws: what stays behind is deleted at the next start. */
    private fun deletePlain() = plain.deleteWithSidecars()

    /**
     * Moves an unreadable database out of the way without deleting any of it. The log
     * goes first: left beside the next database, it would be taken for that one's.
     */
    private fun setAside() {
        val suffix = ".unreadable-${now()}"
        (sealed.sidecars() + sealed).filter { it.exists() }.forEach { file ->
            check(
                file.renameTo(File(file.path + suffix)),
            ) { "the unreadable database could not be moved" }
        }
    }

    private fun File.deleteWithSidecars() {
        delete()
        sidecars().forEach { it.delete() }
    }

    /** What SQLite keeps beside a database. They hold rows, so they count too. */
    private fun File.sidecars(): List<File> = listOf("-wal", "-shm", "-journal").map {
        File(path + it)
    }

    private fun File.syncToDisk() = RandomAccessFile(this, "rw").use { it.fd.sync() }
}

/** Makes a rename survive a power cut. Best effort: not every file system allows it. */
internal fun syncDirectory(directory: File?) {
    if (directory == null) return
    runCatching {
        FileChannel.open(directory.toPath(), StandardOpenOption.READ).use { it.force(true) }
    }
}
