package et.alpha.meret.feature.measure

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import et.alpha.meret.core.model.geo.BoundingBox
import et.alpha.meret.core.model.geo.PlotsGeoJson

/** Owns the [PlotListViewModel], and opens the share sheet with the file it writes. */
@Composable
fun PlotListRoute(
    onBack: () -> Unit,
    onShowOnMap: (BoundingBox) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: PlotListViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(viewModel, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            viewModel.events.collect { event ->
                when (event) {
                    is PlotListEvent.Share -> {
                        context.share(Uri.parse(event.uri))
                    }

                    PlotListEvent.StorageFailed -> {
                        val message = R.string.measure_storage_failed
                        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }
    PlotListScreen(
        state = state,
        actions =
            PlotListActions(
                onBack = onBack,
                onShowOnMap = { onShowOnMap(it.bounds) },
                onRename = viewModel::onRename,
                onDelete = viewModel::onDelete,
                onShareAll = viewModel::onShareAll,
                onTimadSize = viewModel::onTimadSize,
            ),
        modifier = modifier,
    )
}

/** The clip carries the read grant to whichever app the worker picks, for this file only. */
private fun Context.share(uri: Uri) {
    val send =
        Intent(Intent.ACTION_SEND)
            .setType(PlotsGeoJson.MIME_TYPE)
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    send.clipData = ClipData.newRawUri(null, uri)
    try {
        startActivity(Intent.createChooser(send, getString(R.string.plots_share)))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(this, R.string.plots_share_no_app, Toast.LENGTH_LONG).show()
    }
}
