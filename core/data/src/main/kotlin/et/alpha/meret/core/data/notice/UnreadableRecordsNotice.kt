package et.alpha.meret.core.data.notice

import et.alpha.meret.core.database.vault.DatabaseVault
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

/**
 * Whether the user has yet to be told that the records on this phone could not be opened and
 * that an empty database was started.
 *
 * An empty list with no explanation reads as "the app lost my work".
 */
public class UnreadableRecordsNotice
    @Inject
    constructor(
        private val vault: DatabaseVault,
    ) {
        public val isPending: StateFlow<Boolean> get() = vault.unreadable

        public fun dismiss(): Unit = vault.acknowledgeUnreadable()
    }
