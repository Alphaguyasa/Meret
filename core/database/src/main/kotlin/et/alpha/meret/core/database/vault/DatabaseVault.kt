package et.alpha.meret.core.database.vault

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import dagger.hilt.android.qualifiers.ApplicationContext
import et.alpha.meret.core.database.MeretDatabase
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * How Room opens the database: encrypted, after moving an older plain one across.
 *
 * Room keeps calling the database [MeretDatabase.NAME]. Which file that means is settled
 * here, on the first real read or write and not when the database object is built: that
 * happens on the main thread at start, and copying a database does not belong there.
 *
 * Photos are not in the database and are not encrypted by this.
 */
@Singleton
public class DatabaseVault internal constructor(
    private val context: Context,
    private val plainName: String,
    sealedName: String,
    keyFile: File,
    wrapper: KeyWrapper,
    cipher: DatabaseCipher,
) {
    @Inject
    public constructor(
        @ApplicationContext context: Context,
    ) : this(
        context = context,
        plainName = MeretDatabase.NAME,
        sealedName = SEALED_NAME,
        keyFile = File(context.noBackupFilesDir, KEY_FILE),
        wrapper = KeystoreKeyWrapper(KEY_ALIAS),
        cipher = SqlCipherDatabase(),
    )

    private val unreadableMark = File(keyFile.path + ".notice")

    private val _unreadable = MutableStateFlow(unreadableMark.exists())

    /**
     * True when the database on this phone could not be read and an empty one was started,
     * until the owner has seen it said. On disk, because it is found out by whatever
     * opens the database first, which can be a recording and not a person.
     */
    public val unreadable: StateFlow<Boolean> = _unreadable.asStateFlow()

    public fun acknowledgeUnreadable() {
        unreadableMark.delete()
        _unreadable.value = false
    }

    private val files =
        DatabaseFiles(
            plain = context.getDatabasePath(plainName),
            sealed = context.getDatabasePath(sealedName),
            key = DatabaseKey(keyFile, wrapper),
            cipher = cipher,
            now = System::currentTimeMillis,
            onUnreadable = {
                unreadableMark.parentFile?.mkdirs()
                unreadableMark.writeBytes(ByteArray(0))
                _unreadable.value = true
            },
        )

    /**
     * What Room is given. Not a supertype of this class: other modules ask it for [unreadable],
     * and Room's types stay in this one.
     */
    internal val openHelpers =
        SupportSQLiteOpenHelper.Factory { configuration ->
            require(configuration.name == plainName) { "the vault holds $plainName only" }
            VaultOpenHelper(configuration)
        }

    private fun openDatabase(
        configuration: SupportSQLiteOpenHelper.Configuration,
    ): SupportSQLiteOpenHelper {
        // One at a time, whoever asks.
        val database =
            synchronized(files) {
                context.getDatabasePath(plainName).parentFile?.mkdirs()
                files.prepare()
            }
        val located =
            SupportSQLiteOpenHelper.Configuration
                .builder(context)
                .name(database.file.path)
                .callback(configuration.callback)
                .build()
        return when (database) {
            is DatabaseFile.Plain -> {
                FrameworkSQLiteOpenHelperFactory().create(located)
            }

            is DatabaseFile.Sealed -> {
                SupportOpenHelperFactory(
                    database.key.asPassword().toByteArray(Charsets.US_ASCII),
                ).create(located)
            }
        }
    }

    /** Stands in for the real helper until the database is first used. */
    private inner class VaultOpenHelper(
        private val configuration: SupportSQLiteOpenHelper.Configuration,
    ) : SupportSQLiteOpenHelper {
        private var opened: SupportSQLiteOpenHelper? = null
        private var writeAheadLogging: Boolean? = null

        override val databaseName: String? = configuration.name

        override val writableDatabase: SupportSQLiteDatabase get() = open().writableDatabase

        override val readableDatabase: SupportSQLiteDatabase get() = open().readableDatabase

        @Synchronized
        override fun setWriteAheadLoggingEnabled(enabled: Boolean) {
            writeAheadLogging = enabled
            opened?.setWriteAheadLoggingEnabled(enabled)
        }

        @Synchronized
        override fun close() {
            opened?.close()
        }

        @Synchronized
        private fun open(): SupportSQLiteOpenHelper =
            opened ?: openDatabase(configuration).also { helper ->
                writeAheadLogging?.let(helper::setWriteAheadLoggingEnabled)
                opened = helper
            }
    }

    private companion object {
        /** The encrypted database. [MeretDatabase.NAME] is the plain file of older versions. */
        const val SEALED_NAME = "meret-records.db"
        const val KEY_FILE = "records.key"
        const val KEY_ALIAS = "meret_records"
    }
}
