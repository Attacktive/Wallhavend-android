package xyz.attacktive.wallhavend.domain.repository

import javax.inject.Inject
import javax.inject.Qualifier
import javax.inject.Singleton
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import xyz.attacktive.wallhavend.domain.model.AppSettings
import xyz.attacktive.wallhavend.domain.model.RotationMode
import xyz.attacktive.wallhavend.domain.model.WallpaperIdentity
import xyz.attacktive.wallhavend.domain.model.WallpaperMetadata
import xyz.attacktive.wallhavend.domain.model.WallpaperOrientation
import xyz.attacktive.wallhavend.domain.model.WallpaperSource
import xyz.attacktive.wallhavend.domain.model.WallpaperTarget
import xyz.attacktive.wallhavend.domain.model.configuredSources
import xyz.attacktive.wallhavend.domain.model.query.Category
import xyz.attacktive.wallhavend.domain.model.query.LicenseFilter
import xyz.attacktive.wallhavend.domain.model.query.Purity
import xyz.attacktive.wallhavend.domain.model.query.Sorting
import xyz.attacktive.wallhavend.domain.model.query.ToplistRange
import xyz.attacktive.wallhavend.domain.model.withPexafyKey
import xyz.attacktive.wallhavend.util.AppLogger

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class SettingsDataStore

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class CredentialDataStore

@Singleton
class SettingsRepository @Inject constructor(
	@SettingsDataStore private val dataStore: DataStore<Preferences>,
	@CredentialDataStore private val credentialDataStore: DataStore<Preferences>,
	private val logger: AppLogger
) {
	internal constructor(dataStore: DataStore<Preferences>, logger: AppLogger) : this(dataStore, dataStore, logger)

	private val providerConfigurationMutex = Mutex()

	private object Keys {
		val ENABLED_SOURCES = stringSetPreferencesKey("enabled_sources")
		val SEARCH_QUERY = stringPreferencesKey("search_query")
		val CATEGORIES = stringSetPreferencesKey("categories")
		val PURITY = stringSetPreferencesKey("purity")
		val LICENSE_FILTER = stringPreferencesKey("license_filter")
		val UPDATE_INTERVAL_MINUTES = intPreferencesKey("update_interval_minutes")
		val WALLPAPER_TARGET = stringPreferencesKey("wallpaper_target")
		val WALLPAPER_ORIENTATION = stringPreferencesKey("wallpaper_orientation")

		// Retained read-only so installs predating the rotation-mode picker can migrate; never written anymore.
		val WIFI_ONLY = booleanPreferencesKey("wifi_only")
		val ROTATION_MODE = stringPreferencesKey("rotation_mode")
		val POOL_SIZE = intPreferencesKey("pool_size")
		val API_KEY = stringPreferencesKey("api_key")
		val PEXAFY_API_KEY = stringPreferencesKey("pexafy_api_key")
		val AUTO_START_ON_BOOT = booleanPreferencesKey("auto_start_on_boot")
		val FILTER_COLOR = stringPreferencesKey("filter_color")
		val SORTING = stringPreferencesKey("sorting")
		val TOPLIST_RANGE = stringPreferencesKey("toplist_range")
		val AVOID_BLURRY_WALLPAPERS = booleanPreferencesKey("avoid_blurry_wallpapers")
		val BLOCKED_IDS = stringSetPreferencesKey("blocked_ids")
		val PINNED_IDS = stringSetPreferencesKey("pinned_ids")
		val LAST_UPDATED_MS = longPreferencesKey("last_updated_ms")
		val CURRENT_WALLPAPER_PATH = stringPreferencesKey("current_wallpaper_path")
		val PREVIOUS_WALLPAPER_PATH = stringPreferencesKey("previous_wallpaper_path")
		val AUTO_UPDATE_ENABLED = booleanPreferencesKey("auto_update_enabled")
		val WALLPAPER_METADATA = stringSetPreferencesKey("wallpaper_metadata")
		val THUMBNAIL_URLS = stringSetPreferencesKey("thumbnail_urls")
	}

	private object CredentialKeys {
		val API_KEY = stringPreferencesKey("api_key")
		val PEXAFY_API_KEY = stringPreferencesKey("pexafy_api_key")
	}

	val settings = flow {
		migrateApiKey()

		emitAll(
			combine(dataStore.data, credentialDataStore.data) { preferences, credentials ->
				AppSettings(
					enabledSources = (preferences[Keys.ENABLED_SOURCES] ?: setOf(WallpaperSource.WALLHAVEN.key))
						.mapNotNull { WallpaperSource.fromKey(it) }
						.toSet()
						.ifEmpty { setOf(WallpaperSource.WALLHAVEN) },
					searchQuery = preferences[Keys.SEARCH_QUERY] ?: "",
					categories = (preferences[Keys.CATEGORIES] ?: setOf("GENERAL"))
						.mapNotNull { runCatching { Category.valueOf(it) }.getOrNull() }
						.toSet()
						.ifEmpty { setOf(Category.GENERAL) },
					purity = (preferences[Keys.PURITY] ?: setOf("SFW"))
						.mapNotNull { runCatching { Purity.valueOf(it) }.getOrNull() }
						.toSet()
						.ifEmpty { setOf(Purity.SFW) },
					licenseFilter = preferences[Keys.LICENSE_FILTER]
						?.let { runCatching { LicenseFilter.valueOf(it) }.getOrNull() }
						?: LicenseFilter.PUBLIC_DOMAIN,
					updateIntervalMinutes = preferences[Keys.UPDATE_INTERVAL_MINUTES] ?: 60,
					wallpaperTarget = preferences[Keys.WALLPAPER_TARGET]
						?.let { runCatching { WallpaperTarget.valueOf(it) }.getOrNull() }
						?: WallpaperTarget.HOME,
					wallpaperOrientation = preferences[Keys.WALLPAPER_ORIENTATION]
						?.let { runCatching { WallpaperOrientation.valueOf(it) }.getOrNull() }
						?: WallpaperOrientation.AUTOMATIC,
					rotationMode = preferences[Keys.ROTATION_MODE]
						?.let { runCatching { RotationMode.valueOf(it) }.getOrNull() }
						?: migrateRotationMode(preferences[Keys.WIFI_ONLY]),
					poolSize = (preferences[Keys.POOL_SIZE] ?: 10).coerceAtLeast(1),
					apiKey = credentials[CredentialKeys.API_KEY] ?: "",
					pexafyApiKey = credentials[CredentialKeys.PEXAFY_API_KEY] ?: "",
					autoStartOnBoot = preferences[Keys.AUTO_START_ON_BOOT] ?: true,
					filterColor = preferences[Keys.FILTER_COLOR] ?: "",
					sorting = Sorting.fromApiValue(preferences[Keys.SORTING] ?: "random"),
					toplistRange = ToplistRange.fromApiValue(preferences[Keys.TOPLIST_RANGE] ?: "1M"),
					avoidBlurryWallpapers = preferences[Keys.AVOID_BLURRY_WALLPAPERS] ?: false,
					blockedIds = preferences[Keys.BLOCKED_IDS] ?: emptySet(),
					pinnedIds = preferences[Keys.PINNED_IDS] ?: emptySet(),
					autoUpdateEnabled = preferences[Keys.AUTO_UPDATE_ENABLED] ?: false,
					wallpaperMetadata = decodeWallpaperMetadata(preferences[Keys.WALLPAPER_METADATA], preferences[Keys.THUMBNAIL_URLS])
				)
					.also { logger.debug(TAG, "read: ${it.redactedForLog()}") }
			}
		)
	}

	suspend fun save(settings: AppSettings) = saveSettings(settings, includeProviderConfiguration = true)

	/** Ordinary settings edits must not replay a stale provider selection or credential snapshot. */
	suspend fun savePreferences(settings: AppSettings) = saveSettings(settings, includeProviderConfiguration = false)

	private suspend fun saveSettings(settings: AppSettings, includeProviderConfiguration: Boolean) = providerConfigurationMutex.withLock {
		logger.debug(TAG, "save: ${settings.redactedForLog()}")

		if (includeProviderConfiguration) {
			credentialDataStore.edit { credentials ->
				credentials[CredentialKeys.API_KEY] = settings.apiKey
				credentials[CredentialKeys.PEXAFY_API_KEY] = settings.pexafyApiKey
			}
		}

		dataStore.edit { preferences ->
			// Sources persist by their stable key rather than their enum name, for the same reason wallpaper ids do: the stored value has to outlive any renaming in the code.
			if (includeProviderConfiguration) {
				preferences[Keys.ENABLED_SOURCES] = settings.enabledSources.map { it.key }.toSet()
			}

			preferences[Keys.SEARCH_QUERY] = settings.searchQuery

			preferences[Keys.CATEGORIES] = settings.categories
				.map { it.name }
				.toSet()

			preferences[Keys.PURITY] = settings.purity
				.map { it.name }
				.toSet()

			preferences[Keys.LICENSE_FILTER] = settings.licenseFilter.name
			preferences[Keys.UPDATE_INTERVAL_MINUTES] = settings.updateIntervalMinutes
			preferences[Keys.WALLPAPER_TARGET] = settings.wallpaperTarget.name
			preferences[Keys.WALLPAPER_ORIENTATION] = settings.wallpaperOrientation.name
			preferences[Keys.ROTATION_MODE] = settings.rotationMode.name
			preferences[Keys.POOL_SIZE] = settings.poolSize

			if (dataStore !== credentialDataStore) {
				preferences.remove(Keys.API_KEY)
				preferences.remove(Keys.PEXAFY_API_KEY)
			}

			preferences[Keys.AUTO_START_ON_BOOT] = settings.autoStartOnBoot
			preferences[Keys.FILTER_COLOR] = settings.filterColor
			preferences[Keys.SORTING] = settings.sorting.apiValue
			preferences[Keys.TOPLIST_RANGE] = settings.toplistRange.apiValue
			preferences[Keys.AVOID_BLURRY_WALLPAPERS] = settings.avoidBlurryWallpapers
		}

		logger.debug(TAG, "save() completed")
	}

	/** Provider changes operate on the latest persisted selection, not a composable's snapshot. */
	suspend fun toggleSource(source: WallpaperSource) = providerConfigurationMutex.withLock {
		val current = settings.first()
		val selected = current.configuredSources
		val updated = when {
			source in selected && selected.size > 1 -> selected - source
			source in selected -> selected
			source == WallpaperSource.PEXAFY && current.pexafyApiKey.isBlank() -> throw IllegalArgumentException("Pexafy requires an API key")
			else -> selected + source
		}

		writeSources(updated)
	}

	suspend fun saveWallhavenKey(key: String) = providerConfigurationMutex.withLock {
		credentialDataStore.edit { it[CredentialKeys.API_KEY] = key.trim() }

		Unit
	}

	suspend fun savePexafyKey(key: String, enable: Boolean) = providerConfigurationMutex.withLock {
		val current = settings.first()
		val updated = current.withPexafyKey(key, enable)

		// Two DataStores cannot commit together: disable before deletion, but store a key before activation.
		if (updated.pexafyApiKey.isBlank()) {
			writeSources(updated.enabledSources)
		}

		credentialDataStore.edit { it[CredentialKeys.PEXAFY_API_KEY] = updated.pexafyApiKey }

		if (updated.pexafyApiKey.isNotBlank() && updated.enabledSources != current.enabledSources) {
			writeSources(updated.enabledSources)
		}
	}

	private suspend fun writeSources(sources: Set<WallpaperSource>) {
		require(sources.isNotEmpty()) { "Select another source before removing Pexafy" }

		dataStore.edit { it[Keys.ENABLED_SOURCES] = sources.map { source -> source.key }.toSet() }
	}

	/**
	 * The blocklist grows from the preview screen while the settings screen edits its own AppSettings copy, so routing it through the whole-object save() would let one path clobber the other's writes.
	 * These mutators touch only the blocked-ids key, and save() intentionally leaves that key alone.
	 *
	 * Ids go in qualified and come out by every form they could have been stored as, so a pin or block made before wallpapers carried a source still gets cleared.
	 */
	suspend fun block(identity: WallpaperIdentity) {
		dataStore.edit { preferences ->
			preferences[Keys.BLOCKED_IDS] = (preferences[Keys.BLOCKED_IDS] ?: emptySet()) + identity.qualified
		}
	}

	suspend fun unblock(identity: WallpaperIdentity) {
		dataStore.edit { preferences ->
			preferences[Keys.BLOCKED_IDS] = (preferences[Keys.BLOCKED_IDS] ?: emptySet()) - identity.persistedForms

			val existing = decodeWallpaperMetadata(preferences[Keys.WALLPAPER_METADATA], preferences[Keys.THUMBNAIL_URLS])
			preferences[Keys.WALLPAPER_METADATA] = encodeWallpaperMetadata(existing - identity.persistedForms)
			preferences.remove(Keys.THUMBNAIL_URLS)
		}
	}

	suspend fun rememberMetadata(identity: WallpaperIdentity, metadata: WallpaperMetadata) {
		dataStore.edit { preferences ->
			val existing = decodeWallpaperMetadata(preferences[Keys.WALLPAPER_METADATA], preferences[Keys.THUMBNAIL_URLS])
			preferences[Keys.WALLPAPER_METADATA] = encodeWallpaperMetadata(existing + (identity.qualified to metadata))
			preferences.remove(Keys.THUMBNAIL_URLS)
		}
	}

	suspend fun forgetMetadata(identity: WallpaperIdentity) {
		dataStore.edit { preferences ->
			val existing = decodeWallpaperMetadata(preferences[Keys.WALLPAPER_METADATA], preferences[Keys.THUMBNAIL_URLS])
			preferences[Keys.WALLPAPER_METADATA] = encodeWallpaperMetadata(existing - identity.persistedForms)
			preferences.remove(Keys.THUMBNAIL_URLS)
		}
	}

	suspend fun retainMetadata(keepQualifiedIds: Set<String>) {
		dataStore.edit { preferences ->
			val existing = decodeWallpaperMetadata(preferences[Keys.WALLPAPER_METADATA], preferences[Keys.THUMBNAIL_URLS])
			preferences[Keys.WALLPAPER_METADATA] = encodeWallpaperMetadata(existing.filterKeys { it in keepQualifiedIds })
			preferences.remove(Keys.THUMBNAIL_URLS)
		}
	}

	suspend fun rememberThumbnail(identity: WallpaperIdentity, url: String) = rememberMetadata(identity, WallpaperMetadata(thumbnailUrl = url))

	suspend fun forgetThumbnail(identity: WallpaperIdentity) = forgetMetadata(identity)

	suspend fun retainThumbnails(keepQualifiedIds: Set<String>) = retainMetadata(keepQualifiedIds)

	/* Same isolation rationale as block/unblock: the pin set grows from the preview screen, so it gets its own key that save() leaves untouched. */
	suspend fun pin(identity: WallpaperIdentity) {
		dataStore.edit { preferences ->
			preferences[Keys.PINNED_IDS] = (preferences[Keys.PINNED_IDS] ?: emptySet()) + identity.qualified
		}
	}

	suspend fun unpin(identity: WallpaperIdentity) {
		dataStore.edit { preferences ->
			preferences[Keys.PINNED_IDS] = (preferences[Keys.PINNED_IDS] ?: emptySet()) - identity.persistedForms
		}
	}

	suspend fun loadServiceState() = dataStore.data.first()
		.run {
			Triple(
				get(Keys.LAST_UPDATED_MS),
				get(Keys.CURRENT_WALLPAPER_PATH),
				get(Keys.PREVIOUS_WALLPAPER_PATH)
			)
		}

	suspend fun saveServiceState(lastUpdatedMs: Long?, currentPath: String?, previousPath: String?) {
		dataStore.edit { preferences ->
			if (lastUpdatedMs != null) {
				preferences[Keys.LAST_UPDATED_MS] = lastUpdatedMs
			}

			if (currentPath != null) {
				preferences[Keys.CURRENT_WALLPAPER_PATH] = currentPath
			} else {
				preferences.remove(Keys.CURRENT_WALLPAPER_PATH)
			}

			if (previousPath != null) {
				preferences[Keys.PREVIOUS_WALLPAPER_PATH] = previousPath
			} else {
				preferences.remove(Keys.PREVIOUS_WALLPAPER_PATH)
			}
		}
	}

	/**
	 * Whether the user wants automatic rotation enabled.
	 * Persisting this separately from runtime work state lets scheduling survive process death.
	 * Isolated the same way as [block]/[pin]: read via [settings], written only through this mutator.
	 */
	suspend fun setAutoUpdateEnabled(enabled: Boolean) {
		dataStore.edit { preferences -> preferences[Keys.AUTO_UPDATE_ENABLED] = enabled }
	}

	private suspend fun migrateApiKey() {
		if (dataStore === credentialDataStore) {
			return
		}

		val legacyApiKey = dataStore.data.first()[Keys.API_KEY] ?: return

		credentialDataStore.edit { credentials ->
			if (credentials[CredentialKeys.API_KEY] == null) {
				credentials[CredentialKeys.API_KEY] = legacyApiKey
			}
		}

		dataStore.edit { preferences ->
			preferences.remove(Keys.API_KEY)
		}
	}

	companion object {
		private const val TAG = "SettingsRepository"
	}
}

internal suspend fun clearRestoredApiKeys(settingsDataStore: DataStore<Preferences>, credentialDataStore: DataStore<Preferences>) {
	val apiKey = stringPreferencesKey("api_key")
	val pexafyApiKey = stringPreferencesKey("pexafy_api_key")

	settingsDataStore.edit { preferences ->
		preferences.remove(apiKey)
		preferences.remove(pexafyApiKey)
	}

	if (settingsDataStore !== credentialDataStore) {
		credentialDataStore.edit { preferences ->
			preferences.remove(apiKey)
			preferences.remove(pexafyApiKey)
		}
	}
}

/** Maps the pre-rotation-mode `wifi_only` flag onto its equivalent mode for installs that predate the picker. */
private fun migrateRotationMode(wifiOnly: Boolean?) =
	if (wifiOnly == false) {
		RotationMode.FRESH_ANY
	} else {
		RotationMode.FRESH_WIFI
	}

/** Renders settings for logging without exposing the API key. */
private fun AppSettings.redactedForLog() = copy(
	apiKey = if (apiKey.isEmpty()) {
		""
	} else {
		"***"
	},
	pexafyApiKey = if (pexafyApiKey.isEmpty()) {
		""
	} else {
		"***"
	}
)

private const val METADATA_ENTRY_DELIMITER = '\t'
private val METADATA_JSON = Json { ignoreUnknownKeys = true }

private fun decodeWallpaperMetadata(entries: Set<String>?, legacyThumbnailEntries: Set<String>?): Map<String, WallpaperMetadata> {
	val decoded = entries.orEmpty()
		.mapNotNull { entry ->
			val separatorIndex = entry.indexOf(METADATA_ENTRY_DELIMITER)
			if (separatorIndex > 0 && separatorIndex < entry.lastIndex) {
				val qualified = entry.take(separatorIndex)
				val jsonString = entry.substring(separatorIndex + 1)
				val metadata = runCatching { METADATA_JSON.decodeFromString<WallpaperMetadata>(jsonString) }.getOrNull()
				metadata?.let { qualified to it }
			} else {
				null
			}
		}
		.toMap()
		.toMutableMap()

	legacyThumbnailEntries.orEmpty()
		.forEach { entry ->
			val separatorIndex = entry.indexOf(METADATA_ENTRY_DELIMITER)
			if (separatorIndex > 0 && separatorIndex < entry.lastIndex) {
				val qualified = entry.take(separatorIndex)
				val url = entry.substring(separatorIndex + 1)
				if (qualified !in decoded) {
					decoded[qualified] = WallpaperMetadata(thumbnailUrl = url)
				}
			}
		}

	return decoded
}

private fun encodeWallpaperMetadata(metadataMap: Map<String, WallpaperMetadata>) = metadataMap.entries
	.map { (key, metadata) -> "$key$METADATA_ENTRY_DELIMITER${METADATA_JSON.encodeToString(metadata)}" }
	.toSet()
