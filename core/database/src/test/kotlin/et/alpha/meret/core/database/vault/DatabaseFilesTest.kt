package et.alpha.meret.core.database.vault

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/**
 * Moving the records into an encrypted file, with everything going wrong on the way.
 *
 * Real files and a pretend cipher: what is tested is the order of things on the disk.
 * The real cipher runs in `DatabaseVaultDeviceTest`, on an emulator.
 */
class DatabaseFilesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val plain by lazy { File(folder.root, "meret.db") }
    private val sealed by lazy { File(folder.root, "meret-records.db") }
    private val keyFile by lazy { File(folder.root, "records.key") }

    private val wrapper = FakeWrapper()
    private val cipher = FakeCipher()
    private var saidUnreadable = 0

    /** A morning of field work. The first line stands for the schema version. */
    private val database = "6\nAbebe Bekele, 1.2 timad\nwalk of 9 May"

    @Before
    fun setUp() {
        plain.writeText(database)
        File(plain.path + "-wal").writeText("rows not yet in the main file")
    }

    @Test
    fun `an old database moves into the encrypted file and the plain one goes`() {
        val opened = start() as DatabaseFile.Sealed

        assertEquals(database, cipher.read(opened.file, opened.key))
        assertPlainGone()
        assertEquals(0, saidUnreadable)
    }

    @Test
    fun `the next start opens the same database with the same key`() {
        val first = start() as DatabaseFile.Sealed
        cipher.exports = 0

        assertEquals(first, start())
        assertEquals("a moved database was moved again", 0, cipher.exports)
    }

    @Test
    fun `a new install starts encrypted`() {
        plain.delete()
        File(plain.path + "-wal").delete()

        val opened = start()

        assertTrue(opened is DatabaseFile.Sealed)
        assertEquals(sealed, opened.file)
        assertEquals(0, cipher.exports)
    }

    @Test
    fun `power lost after any step loses nothing`() {
        for (step in DatabaseFiles.Step.entries) {
            reset()

            runCatching { start(cutOffAfter = step) }
                .exceptionOrNull()
                .let { assertTrue("$step was never reached", it is PowerLost) }
            // Whatever state the phone was left in, one complete database is on the disk.
            assertTrue("$step left no database", plain.isFile || sealed.isFile)

            val opened = start() as DatabaseFile.Sealed
            assertEquals("$step lost something", database, cipher.read(opened.file, opened.key))
            assertPlainGone()
            assertEquals("$step was called unreadable", 0, saidUnreadable)
        }
    }

    @Test
    fun `power lost while the copy is half written`() {
        cipher.onExport = { copy ->
            copy.writeText("half a")
            throw PowerLost()
        }
        runCatching { start() }
        assertTrue(plain.isFile)

        cipher.onExport = null
        val opened = start() as DatabaseFile.Sealed
        assertEquals(database, cipher.read(opened.file, opened.key))
    }

    @Test
    fun `a copy that failed leaves the plain database, and the next start tries again`() {
        cipher.onExport = { throw IOException("no space left") }

        assertEquals(DatabaseFile.Plain(plain), start())
        assertEquals(database, plain.readText())
        assertFalse(sealed.exists())
        assertFalse(File(sealed.path + ".tmp").exists())

        cipher.onExport = null
        assertTrue(start() is DatabaseFile.Sealed)
        assertPlainGone()
    }

    @Test
    fun `a copy with a row missing is never swapped in`() {
        cipher.dropsLastRow = true

        assertEquals(DatabaseFile.Plain(plain), start())
        assertEquals(database, plain.readText())
        assertFalse(sealed.exists())
    }

    @Test
    fun `a phone that cannot store a key keeps the plain database`() {
        wrapper.failure = IllegalStateException("the Keystore does not answer")

        assertEquals(DatabaseFile.Plain(plain), start())
        assertEquals(database, plain.readText())
    }

    @Test
    fun `a phone SQLCipher has no code for keeps the plain database`() {
        cipher.loadFailure = UnsatisfiedLinkError("no sqlcipher")

        assertEquals(DatabaseFile.Plain(plain), start())
        assertEquals(database, plain.readText())
    }

    @Test
    fun `a lost key sets the database aside, whole, and says so`() {
        start()
        val bytes = sealed.readBytes()
        File(sealed.path + "-wal").writeText("last rows")
        wrapper.failure = KeyLostException("gone")
        wrapper.failsOnce = true

        val opened = start() as DatabaseFile.Sealed

        assertEquals(1, saidUnreadable)
        assertFalse("the new database must start empty", opened.file.exists())
        assertTrue(bytes.contentEquals(File(sealed.path + ".unreadable-1000").readBytes()))
        assertEquals("last rows", File(sealed.path + "-wal.unreadable-1000").readText())
        // A log left behind would be replayed into the next database.
        assertFalse(File(sealed.path + "-wal").exists())
    }

    @Test
    fun `a Keystore that only fails for now changes nothing`() {
        start()
        val bytes = sealed.readBytes()
        wrapper.failure = IllegalStateException("busy")

        assertTrue(runCatching { start() }.isFailure)
        assertTrue(bytes.contentEquals(sealed.readBytes()))
        assertEquals(0, saidUnreadable)

        wrapper.failure = null
        assertTrue(start() is DatabaseFile.Sealed)
    }

    @Test
    fun `a key lost before the plain file was deleted falls back to that file`() {
        runCatching { start(cutOffAfter = DatabaseFiles.Step.SWAPPED) }
        wrapper.failure = KeyLostException("gone")
        wrapper.failsOnce = true

        val opened = start() as DatabaseFile.Sealed

        assertEquals(database, cipher.read(opened.file, opened.key))
        assertPlainGone()
    }

    @Test
    fun `rows left in the log of a deleted plain database go too`() {
        start()
        val log = File(plain.path + "-wal").apply { writeText("Abebe Bekele, 1.2 timad") }

        start()

        assertFalse(log.exists())
    }

    @Test
    fun `the key never shows up in text`() {
        val secret = DatabaseSecret.random()

        assertEquals("DatabaseSecret", "$secret")
        assertTrue(Regex("x'[0-9a-f]{64}'").matches(secret.asPassword()))
    }

    // --- One start of the app ----------------------------------------------------------

    private fun start(cutOffAfter: DatabaseFiles.Step? = null): DatabaseFile = DatabaseFiles(
        plain = plain,
        sealed = sealed,
        key = DatabaseKey(keyFile, wrapper),
        cipher = cipher,
        now = { 1_000L },
        onUnreadable = { saidUnreadable++ },
        atStep = { if (it == cutOffAfter) throw PowerLost() },
    ).prepare()

    private fun reset() {
        folder.root
            .listFiles()
            .orEmpty()
            .forEach { it.delete() }
        saidUnreadable = 0
        setUp()
    }

    private fun assertPlainGone() {
        val left =
            folder.root.listFiles().orEmpty().map { it.name }.filter {
                it.startsWith(
                    "meret.db",
                )
            }
        assertEquals("the plain database is still readable", emptyList<String>(), left)
    }

    /** Not an Exception, so nothing on the way can catch it and tidy up. */
    private class PowerLost : Error()

    private class FakeWrapper : KeyWrapper {
        var failure: Exception? = null
        var failsOnce = false

        override fun wrap(plain: ByteArray) = flipped(plain)

        override fun unwrap(wrapped: ByteArray): ByteArray {
            failure?.let {
                if (failsOnce) failure = null
                throw it
            }
            return flipped(wrapped)
        }

        private fun flipped(bytes: ByteArray) =
            ByteArray(bytes.size) { (bytes[it].toInt() xor 0x5A).toByte() }
    }

    /** "Encrypts" by writing the key on the first line, so a wrong key can be told. */
    private class FakeCipher : DatabaseCipher {
        var exports = 0
        var onExport: ((File) -> Unit)? = null
        var dropsLastRow = false
        var loadFailure: Error? = null

        override fun load() {
            loadFailure?.let { throw it }
        }

        override fun export(
            plain: File,
            sealed: File,
            key: DatabaseSecret,
        ): DatabaseContents {
            exports++
            onExport?.invoke(sealed)
            val text = plain.readText()
            val copied = if (dropsLastRow) text.substringBeforeLast("\n") else text
            sealed.writeText(key.asPassword() + "\n" + copied)
            return contents(text)
        }

        override fun verify(
            sealed: File,
            key: DatabaseSecret,
        ) = contents(read(sealed, key))

        override fun opens(
            sealed: File,
            key: DatabaseSecret,
        ) = sealed.readText().startsWith(key.asPassword())

        fun read(
            sealed: File,
            key: DatabaseSecret,
        ): String {
            check(opens(sealed, key)) { "wrong key" }
            return sealed.readText().substringAfter("\n")
        }

        private fun contents(text: String) = DatabaseContents(
            version = text.lines().first().toInt(),
            rows = mapOf("database" to text.lines().size - 1L),
            schema = listOf("table database"),
        )
    }
}
