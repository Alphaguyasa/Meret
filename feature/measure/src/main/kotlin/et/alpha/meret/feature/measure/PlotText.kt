package et.alpha.meret.feature.measure

import android.text.format.DateUtils
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import et.alpha.meret.core.designsystem.format.formatArea
import et.alpha.meret.core.designsystem.format.formatDistance
import et.alpha.meret.core.designsystem.format.formatTimad
import et.alpha.meret.core.designsystem.format.labelRes
import et.alpha.meret.core.designsystem.R as DesignR

// How a plot's figures read while measuring and in the list of saved ones.

@Composable
internal fun areaText(
    squareMetres: Double,
    hectaresPerTimad: Double,
): String {
    val area = formatArea(squareMetres)
    val timad = formatTimad(squareMetres, hectaresPerTimad)
    return stringResource(
        R.string.measure_area,
        area.value,
        stringResource(area.unit.labelRes),
        timad.value,
        stringResource(timad.unit.labelRes),
    )
}

@Composable
internal fun perimeterText(
    metres: Double,
    corners: Int,
): String {
    val perimeter = formatDistance(metres)
    val unit =
        if (perimeter.inKilometres) DesignR.string.unit_kilometres else DesignR.string.unit_metres
    return stringResource(
        R.string.measure_perimeter,
        perimeter.value,
        stringResource(unit),
        corners,
    )
}

/** When a plot was saved, in the phone's language and date order. */
@Composable
internal fun recordedText(recordedAtMillis: Long): String =
    DateUtils.formatDateTime(LocalContext.current, recordedAtMillis, DATE_FLAGS)

private const val DATE_FLAGS =
    DateUtils.FORMAT_SHOW_DATE or
        DateUtils.FORMAT_SHOW_YEAR or
        DateUtils.FORMAT_ABBREV_MONTH or
        DateUtils.FORMAT_SHOW_TIME
