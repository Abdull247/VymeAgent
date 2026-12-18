package vyme.ai.agent.core.datastore

import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import vyme.ai.agent.core.util.FileLogger

private const val TAG = "PreferencesCorruption"

/**
 * Broken handler shared by all preference DataStores.
 *
 * When there is no processor, [androidx.datastore.core.CorruptionException] will be thrown directly to the caller, falling in
 * In the coroutine of ViewModel/warehouse, the entire application crashes. What's worse is that any IOException when reading will be thrown by protobuf
 * is wrapped into InvalidProtocolBufferException, and then thrown by PreferencesSerializer as proto damage.
 * So a transient IO failure can also crash the App (example: EBADF).
 *
 * Here it is uniformly changed to "Discard the file and rebuild with default values": If a single setting file is damaged or cannot be read, only the group of settings will be discarded.
 * no longer crashes, nor is it triggered repeatedly every time it is started; exceptions are written to the log for easy troubleshooting.
 */
val preferencesCorruptionHandler: ReplaceFileCorruptionHandler<Preferences> =
    ReplaceFileCorruptionHandler { error ->
        FileLogger.e(TAG, "Preferences file is unavailable and has been reset to defaults", error)
        emptyPreferences()
    }
