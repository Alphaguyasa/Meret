package et.alpha.meret.ui

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import et.alpha.meret.R
import et.alpha.meret.core.designsystem.theme.MeretTheme

/** Closed only by its button: what it says has to be read once. */
@Composable
fun UnreadableRecordsDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = {},
        title = { Text(stringResource(R.string.records_unreadable_title)) },
        text = { Text(stringResource(R.string.records_unreadable_body)) },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.records_unreadable_dismiss))
            }
        },
    )
}

@Preview
@Composable
private fun UnreadableRecordsDialogPreview() {
    MeretTheme { UnreadableRecordsDialog(onDismiss = {}) }
}
