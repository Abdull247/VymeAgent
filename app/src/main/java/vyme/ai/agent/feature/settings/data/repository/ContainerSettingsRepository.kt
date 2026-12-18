package vyme.ai.agent.feature.settings.data.repository

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import vyme.ai.agent.core.datastore.preferencesCorruptionHandler
import vyme.ai.agent.feature.agent.domain.container.ContainerProfile
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

private val Context.containerDataStore by preferencesDataStore(
    name = "container_prefs",
    corruptionHandler = preferencesCorruptionHandler
)

/** The downloaded/installed image records in the download image page are retained across reboots. */
@Serializable
data class DownloadedImageRecord(
    val entryId: String,
    val fileUri: String,
    val installed: Boolean = false
)

/**
 * Persistence of the currently selected container profile and user-defined profile list.
 *
 * DataStore usage is consistent with [ThemeSettingsRepository] (constructor injection is enough, no DI module is required).
 * Returns [ContainerProfile.BUILTIN_ID] when there is no [ACTIVE_PROFILE_ID_KEY], which is the same as before the change - Alpine is built in by default.
 */
@Singleton
class ContainerSettingsRepository @Inject constructor(
    @param:ApplicationContext private val context: Context
) {
    private companion object {
        val ACTIVE_PROFILE_ID_KEY = stringPreferencesKey("active_profile_id")
        val CUSTOM_PROFILES_KEY = stringPreferencesKey("custom_profiles_json")
        /** The running container of local MCP stdio and other services in remote workspace mode; if there is no value, Alpine is built in by default. */
        val DEFAULT_CONTAINER_ID_KEY = stringPreferencesKey("default_container_profile_id")
        /** Whether the built-in Alpine default items have been written for the first startup; after setting, the list will no longer be automatically restored if the user deletes it. */
        val INITIALIZED_KEY = booleanPreferencesKey("initialized")
        /** Instructions for use of the "Containers and Mirrors" page announce the hash of the displayed content; it will pop up again if there is no value or it is inconsistent with the current content hash. */
        val ANNOUNCEMENT_SHOWN_HASH_KEY = stringPreferencesKey("container_announcement_shown_hash")
        /** Downloaded/installed records (JSON list) on the download mirror page. */
        val DOWNLOADED_IMAGES_KEY = stringPreferencesKey("downloaded_images_json")
        val downloadedImageSerializer = ListSerializer(DownloadedImageRecord.serializer())
        val profileSerializer = ListSerializer(ContainerProfile.serializer())
        val json = Json { ignoreUnknownKeys = true }
    }

    /** The currently selected profile id; if there is no value, Alpine is built in by default. */
    val activeProfileIdFlow: Flow<String> = context.containerDataStore.data.map { prefs ->
        prefs[ACTIVE_PROFILE_ID_KEY]?.takeIf { it.isNotBlank() } ?: ContainerProfile.BUILTIN_ID
    }

    /** The default container id in remote mode; if there is no value, Alpine is built in by default. */
    val defaultContainerIdFlow: Flow<String> = context.containerDataStore.data.map { prefs ->
        prefs[DEFAULT_CONTAINER_ID_KEY]?.takeIf { it.isNotBlank() } ?: ContainerProfile.BUILTIN_ID
    }

    /** User-defined profile list (excluding built-in). If parsing fails, an empty list will be returned. */
    val customProfilesFlow: Flow<List<ContainerProfile>> = context.containerDataStore.data.map { prefs ->
        prefs[CUSTOM_PROFILES_KEY]?.let { raw ->
            runCatching { json.decodeFromString(profileSerializer, raw) }.getOrNull()
        } ?: emptyList()
    }

    suspend fun setActiveProfile(id: String) {
        context.containerDataStore.edit { it[ACTIVE_PROFILE_ID_KEY] = id }
    }

    suspend fun setDefaultContainerId(id: String) {
        context.containerDataStore.edit { it[DEFAULT_CONTAINER_ID_KEY] = id }
    }

    /**
     * First startup (or upgrade to an older version): Add the built-in Alpine to the list (if missing) to ensure that the list always has built-in items.
     * After the initialization flag is set, it will no longer be automatically restored - the list will be manually restored from the empty state if the user subsequently deletes it.
     * It is also added when the existing device is equipped with a custom image (the old version list always contains built-in items, and the upgrade cannot make it disappear).
     */
    suspend fun ensureBuiltinDefault() {
        context.containerDataStore.edit { prefs ->
            if (prefs[INITIALIZED_KEY] == true) return@edit
            prefs[INITIALIZED_KEY] = true
            val current = prefs[CUSTOM_PROFILES_KEY]?.let { raw ->
                runCatching { json.decodeFromString(profileSerializer, raw) }.getOrNull()
            } ?: emptyList()
            if (current.none { it.id == ContainerProfile.BUILTIN_ID }) {
                prefs[CUSTOM_PROFILES_KEY] = json.encodeToString(
                    profileSerializer, listOf(ContainerProfile.BUILTIN_ALPINE) + current
                )
            }
        }
    }

    /** The hash of the displayed announcement content; a value of no value means it has never been displayed. */
    val announcementShownHashFlow: Flow<String?> = context.containerDataStore.data.map { prefs ->
        prefs[ANNOUNCEMENT_SHOWN_HASH_KEY]
    }

    suspend fun markAnnouncementShown(hash: String) {
        context.containerDataStore.edit { it[ANNOUNCEMENT_SHOWN_HASH_KEY] = hash }
    }

    /** List of downloaded image records (removed by entryId, the latest overwrites the old). */
    val downloadedImagesFlow: Flow<List<DownloadedImageRecord>> = context.containerDataStore.data.map { prefs ->
        prefs[DOWNLOADED_IMAGES_KEY]?.let { raw ->
            runCatching { json.decodeFromString(downloadedImageSerializer, raw) }.getOrNull()
        } ?: emptyList()
    }

    suspend fun upsertDownloadedImage(record: DownloadedImageRecord) {
        context.containerDataStore.edit { prefs ->
            val current = prefs[DOWNLOADED_IMAGES_KEY]?.let { raw ->
                runCatching { json.decodeFromString(downloadedImageSerializer, raw) }.getOrNull()
            } ?: emptyList()
            val merged = current.filterNot { it.entryId == record.entryId } + record
            prefs[DOWNLOADED_IMAGES_KEY] = json.encodeToString(downloadedImageSerializer, merged)
        }
    }

    suspend fun removeDownloadedImage(entryId: String) {
        context.containerDataStore.edit { prefs ->
            val current = prefs[DOWNLOADED_IMAGES_KEY]?.let { raw ->
                runCatching { json.decodeFromString(downloadedImageSerializer, raw) }.getOrNull()
            } ?: emptyList()
            prefs[DOWNLOADED_IMAGES_KEY] =
                json.encodeToString(downloadedImageSerializer, current.filterNot { it.entryId == entryId })
        }
    }

    /**
     * Add or overwrite a custom profile with the same id.
     * createdAt rule: If the value is not 0, use the value passed in; if it is 0, if the original record exists (editing scene, form reconstruction loses time), the original time will be retained.
     * Otherwise, it will be regarded as adding the current time - ensuring that the sorting position will not change after editing and saving.
     */
    suspend fun upsertCustomProfile(profile: ContainerProfile) {
        context.containerDataStore.edit { prefs ->
            val current = prefs[CUSTOM_PROFILES_KEY]?.let { raw ->
                runCatching { json.decodeFromString(profileSerializer, raw) }.getOrNull()
            } ?: emptyList()
            val existing = current.firstOrNull { it.id == profile.id }
            val final = when {
                profile.createdAt != 0L -> profile
                existing != null && existing.createdAt != 0L -> profile.copy(createdAt = existing.createdAt)
                else -> profile.copy(createdAt = System.currentTimeMillis())
            }
            val merged = (current.filterNot { it.id == final.id } + final)
            prefs[CUSTOM_PROFILES_KEY] = json.encodeToString(profileSerializer, merged)
        }
    }

    suspend fun deleteCustomProfile(id: String) {
        context.containerDataStore.edit { prefs ->
            val current = prefs[CUSTOM_PROFILES_KEY]?.let { raw ->
                runCatching { json.decodeFromString(profileSerializer, raw) }.getOrNull()
            } ?: emptyList()
            prefs[CUSTOM_PROFILES_KEY] =
                json.encodeToString(profileSerializer, current.filterNot { it.id == id })
        }
    }
}
