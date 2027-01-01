package et.alpha.meret.core.location

import kotlinx.coroutines.flow.Flow

/** The phone's own location setting, the one in the quick settings. Not the app's permission. */
public fun interface LocationSwitch {
    /** The setting now, then every change, while collected. */
    public fun isOn(): Flow<Boolean>
}
