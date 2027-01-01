package et.alpha.meret.core.database.vault

import android.content.Context
import android.database.SQLException
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import et.alpha.meret.core.database.MeretDatabase
import et.alpha.meret.core.database.migration.addMeretMigrations
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.KeyStore

/**
 * The encrypted database with the real SQLCipher and the real Android Keystore.
 *
 * The old files are built from the committed schemas, so they are what a phone with an
 * earlier version really has.
 */
@RunWith(AndroidJUnit4::class)
class DatabaseVaultDeviceTest {
    @get:Rule
    val helper: MigrationTestHelper =
        MigrationTestHelper(
            InstrumentationRegistry.getInstrumentation(),
            MeretDatabase::class.java,
        )

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val plain: File = context.getDatabasePath(PLAIN)
    private val sealed: File = context.getDatabasePath(SEALED)
    private val keyFile = File(context.noBackupFilesDir, "device-test.key")

    @Before
    fun setUp() = clean()

    @After
    fun tearDown() = clean()

    @Test
    fun aFilledOldDatabaseMovesAcrossRowForRow() {
        val before = createPlain(MeretDatabase.VERSION)
        assertThat(plain.readBytes().startsWithSqlite()).isTrue()

        assertThat(readVault()).isEqualTo(before)

        assertThat(filesNamed(PLAIN)).isEmpty()
        assertUnreadableWithoutKey()
        // And again, as every start after the first one does.
        assertThat(readVault()).isEqualTo(before)
    }

    @Test
    fun aDatabaseFromTheFirstVersionIsUpgradedAfterTheMove() {
        val before = createPlain(version = 1)

        val after = readVault()

        assertThat(after.getValue("track_point")).isEqualTo(before.getValue("track_point"))
        assertThat(after.getValue("waypoint")).isEqualTo(before.getValue("waypoint"))
        assertThat(after.getValue("measurement")).hasSize(1)
        assertThat(filesNamed(PLAIN)).isEmpty()
    }

    @Test
    fun aNewInstallIsEncryptedFromTheFirstRow() {
        useVault { fill(it) }

        assertThat(filesNamed(PLAIN)).isEmpty()
        assertUnreadableWithoutKey()
        assertThat(readVault().getValue("track_point")).hasSize(POINTS)
    }

    @Test
    fun aLostKeyKeepsTheOldFileAndStartsAnEmptyDatabase() {
        useVault { fill(it) }
        val bytes = sealed.readBytes()
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(ALIAS)

        val vault = vault()
        useVault(vault) { assertThat(dump(it).getValue("waypoint")).isEmpty() }

        assertThat(vault.unreadable.value).isTrue()
        val aside = databases().single { it.name.startsWith("$SEALED.unreadable-") }
        assertThat(aside.readBytes().contentEquals(bytes)).isTrue()

        // Said until it is read, also after a restart; then not again.
        assertThat(vault().unreadable.value).isTrue()
        vault().acknowledgeUnreadable()
        assertThat(vault().unreadable.value).isFalse()
    }

    @Test
    fun aWrongKeyIsToldApartAndDeletesNothing() {
        val key = DatabaseSecret.random()
        val cipher = SqlCipherDatabase().apply { load() }
        createPlain(MeretDatabase.VERSION)
        val exported = cipher.export(plain, sealed, key)
        val bytes = sealed.readBytes()

        assertThat(cipher.verify(sealed, key)).isEqualTo(exported)
        assertThat(cipher.opens(sealed, key)).isTrue()
        assertThat(cipher.opens(sealed, DatabaseSecret.random())).isFalse()
        assertThat(sealed.readBytes().contentEquals(bytes)).isTrue()
    }

    @Test
    fun aDamagedCopyDoesNotPass() {
        val key = DatabaseSecret.random()
        val cipher = SqlCipherDatabase().apply { load() }
        createPlain(MeretDatabase.VERSION)
        cipher.export(plain, sealed, key)
        val bytes = sealed.readBytes()
        val middle = bytes.size / 2
        bytes[middle] = (bytes[middle] + 1).toByte()
        sealed.writeBytes(bytes)

        assertThat(runCatching { cipher.verify(sealed, key) }.isFailure).isTrue()
    }

    /**
     * The repositories catch [SQLException] to say "the phone is full" instead of closing the
     * app. SQLCipher is another library: this is what it really throws.
     */
    @Test
    fun aFullPhoneAndABrokenRuleThrowWhatTheAppCatches() {
        useVault { database ->
            database.execSQL("CREATE TABLE filler (id INTEGER PRIMARY KEY, bytes BLOB)")
            // One connection for all of it: the page limit belongs to a connection.
            database.beginTransaction()
            val pages = rows(database, "PRAGMA page_count").single()
            rows(database, "PRAGMA max_page_count = $pages")
            val full =
                runCatching {
                    repeat(FILLER_ROWS) {
                        database.execSQL("INSERT INTO filler (bytes) VALUES (zeroblob(100000))")
                    }
                }.exceptionOrNull()
            // SQLite may have ended the transaction itself.
            runCatching { database.endTransaction() }
            assertThat(full).isInstanceOf(SQLException::class.java)
        }
        useVault { database ->
            database.execSQL("INSERT INTO filler (id) VALUES (1)")
            val twice =
                runCatching {
                    database.execSQL("INSERT INTO filler (id) VALUES (1)")
                }.exceptionOrNull()
            assertThat(twice).isInstanceOf(SQLException::class.java)
        }
    }

    private fun vault() = DatabaseVault(
        context = context,
        plainName = PLAIN,
        sealedName = SEALED,
        keyFile = keyFile,
        wrapper = KeystoreKeyWrapper(ALIAS),
        cipher = SqlCipherDatabase(),
    )

    /** The app's own way in: Room, its migrations, and the vault. */
    private fun useVault(
        vault: DatabaseVault = vault(),
        block: (SupportSQLiteDatabase) -> Unit,
    ) {
        val database =
            Room
                .databaseBuilder(context, MeretDatabase::class.java, PLAIN)
                .openHelperFactory(vault.openHelpers)
                .addMeretMigrations()
                .build()
        try {
            block(database.openHelper.writableDatabase)
        } finally {
            database.close()
        }
    }

    private fun readVault(): Map<String, List<String>> {
        lateinit var rows: Map<String, List<String>>
        useVault { rows = dump(it) }
        return rows
    }

    /** A plain database as [version] of the app left it, and what is in it. */
    private fun createPlain(version: Int): Map<String, List<String>> =
        helper.createDatabase(PLAIN, version).use { database ->
            fill(database)
            dump(database)
        }

    /** One walk, one place and one plot, in columns that every version has. */
    private fun fill(database: SupportSQLiteDatabase) {
        database.beginTransaction()
        database.execSQL(
            "INSERT INTO track (id, project_id, device_id, user_id, name, started_at, status, " +
                "point_count, distance_m, duration_moving_ms, sync_state, updated_at) VALUES " +
                "('t1', 'local', 'd', 'local', 'ጠዋት', 1, 'stopped', $POINTS, 9.5, 1, 'pending', 1)",
        )
        repeat(POINTS) { seq ->
            database.execSQL(
                "INSERT INTO track_point (id, track_id, segment_index, seq, lat, lon, " +
                    "accuracy_m, provider, recorded_at, elapsed_realtime_nanos, is_mock, " +
                    "is_outlier) VALUES ('p$seq', 't1', 0, $seq, ${9.03 + seq / 1e5}, " +
                    "${38.74 + seq / 1e5}, 4.5, 'gps', $seq, $seq, 0, 0)",
            )
        }
        database.execSQL(
            "INSERT INTO waypoint (id, project_id, lat, lon, accuracy_m, recorded_at, notes, " +
                "base_version, sync_state, updated_at) " +
                "VALUES ('w1', 'local', 9.03, 38.74, 4.5, 1, '$NOTE', 0, 'pending', 1)",
        )
        database.execSQL(
            "INSERT INTO measurement (id, project_id, name, kind, vertices_geojson, method, " +
                "recorded_at, updated_at, sync_state) " +
                "VALUES ('m1', 'local', 'plot', 'area', '{}', 'tap', 1, 1, 'pending')",
        )
        database.setTransactionSuccessful()
        database.endTransaction()
    }

    /** Every row of every table, as text. */
    private fun dump(database: SupportSQLiteDatabase): Map<String, List<String>> {
        val tables =
            rows(database, "SELECT name FROM sqlite_master WHERE type = 'table'")
                .filterNot { it.startsWith("sqlite_") || it == "android_metadata" }
        return tables.associateWith { rows(database, "SELECT * FROM `$it` ORDER BY 1") }
    }

    private fun rows(
        database: SupportSQLiteDatabase,
        sql: String,
    ): List<String> = database.query(sql).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                add((0 until cursor.columnCount).joinToString("|") { "${cursor.getString(it)}" })
            }
        }
    }

    private fun assertUnreadableWithoutKey() {
        val files = databases().filter { it.name.startsWith(SEALED) }
        assertThat(files.map { it.name }).contains(SEALED)
        for (file in files) {
            val bytes = file.readBytes()
            assertThat(bytes.startsWithSqlite()).isFalse()
            assertThat(String(bytes, Charsets.ISO_8859_1).contains(NOTE)).isFalse()
        }
    }

    private fun ByteArray.startsWithSqlite() =
        String(copyOf(SQLITE_HEADER.length), Charsets.ISO_8859_1) == SQLITE_HEADER

    private fun databases(): List<File> = plain.parentFile
        ?.listFiles()
        .orEmpty()
        .toList()

    /** Files with something in them. Room leaves an empty lock file beside a database. */
    private fun filesNamed(prefix: String) =
        databases().filter { it.length() > 0 }.map { it.name }.filter { it.startsWith(prefix) }

    private fun clean() {
        (databases() + context.noBackupFilesDir.listFiles().orEmpty())
            .filter { it.name.startsWith("device-test") }
            .forEach { it.delete() }
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(ALIAS)
    }

    private companion object {
        const val PLAIN = "device-test.db"
        const val SEALED = "device-test-records.db"
        const val ALIAS = "meret_device_test"
        const val NOTE = "Abebe Bekele has a sick ox"
        const val POINTS = 2_000
        const val FILLER_ROWS = 200
        const val SQLITE_HEADER = "SQLite format 3"
    }
}
