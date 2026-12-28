package et.alpha.meret.feature.measure

import android.content.Context
import androidx.core.content.FileProvider
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import et.alpha.meret.core.common.dispatcher.DispatcherProvider
import et.alpha.meret.core.common.result.AppError
import et.alpha.meret.core.common.result.AppResult
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import javax.inject.Inject

/** Writes an export where the share sheet can hand it to another app. */
interface PlotExport {
    /** The `content://` URI of a file called [fileName] holding [text]. */
    suspend fun write(
        fileName: String,
        text: String,
    ): AppResult<String>
}

/**
 * In the app's cache, which no other app can read except through the grant the share gives.
 * An export holds people's plots, so only the last one is kept.
 */
class CachePlotExport
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
        private val dispatchers: DispatcherProvider,
    ) : PlotExport {
        override suspend fun write(
            fileName: String,
            text: String,
        ): AppResult<String> = withContext(dispatchers.io) {
            try {
                val directory = File(context.cacheDir, DIRECTORY)
                directory.deleteRecursively()
                directory.mkdirs()
                val file = File(directory, fileName)
                file.writeText(text)
                val authority = context.packageName + AUTHORITY_SUFFIX
                AppResult.Success(FileProvider.getUriForFile(context, authority, file).toString())
            } catch (e: IOException) {
                AppResult.Failure(AppError.Storage(AppError.Storage.Kind.WriteFailed, e))
            }
        }

        private companion object {
            /** As `res/xml/plot_share_paths.xml` and the manifest have them. */
            const val DIRECTORY = "plot_exports"
            const val AUTHORITY_SUFFIX = ".plotshare"
        }
    }

/** A name of its own for the manifest; [FileProvider] does the work. */
class PlotShareProvider : FileProvider()

@Module
@InstallIn(SingletonComponent::class)
abstract class PlotExportModule {
    @Binds
    abstract fun bindPlotExport(export: CachePlotExport): PlotExport
}
