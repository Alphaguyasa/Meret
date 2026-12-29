package et.alpha.meret

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dagger.hilt.android.AndroidEntryPoint
import et.alpha.meret.core.data.notice.UnreadableRecordsNotice
import et.alpha.meret.core.designsystem.theme.MeretTheme
import et.alpha.meret.ui.MeretApp
import et.alpha.meret.ui.UnreadableRecordsDialog
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject
    lateinit var unreadableRecords: UnreadableRecordsNotice

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            MeretTheme {
                val recordsUnreadable by
                    unreadableRecords.isPending.collectAsStateWithLifecycle()
                MeretApp()
                if (recordsUnreadable) UnreadableRecordsDialog(unreadableRecords::dismiss)
            }
        }
    }
}
