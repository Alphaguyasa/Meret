package et.alpha.meret.feature.measure

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import et.alpha.meret.core.common.dispatcher.StandardDispatcherProvider
import et.alpha.meret.core.common.result.AppResult
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Through the real provider in the manifest: a wrong path or authority fails here. */
@RunWith(RobolectricTestRunner::class)
class CachePlotExportTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val export = CachePlotExport(context, StandardDispatcherProvider())

    @Test
    fun `the file is readable through its URI, and only the last export is kept`() =
        runBlocking<Unit> {
            export.write("first.geojson", "old")
            val written = export.write("plots.geojson", "ማሳ") as AppResult.Success

            val uri = Uri.parse(written.value)
            val text =
                context.contentResolver.openInputStream(uri)!!.use { it.reader().readText() }

            assertThat(uri.scheme).isEqualTo("content")
            assertThat(text).isEqualTo("ማሳ")
            val kept = context.cacheDir.resolve("plot_exports").list()
            assertThat(kept).asList().containsExactly("plots.geojson")
        }
}
