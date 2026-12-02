package xyz.attacktive.wallhavend

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import xyz.attacktive.wallhavend.domain.model.AppSettings
import xyz.attacktive.wallhavend.domain.model.RotationMode
import xyz.attacktive.wallhavend.domain.model.WallpaperIdentity
import xyz.attacktive.wallhavend.domain.model.WallpaperMetadata
import xyz.attacktive.wallhavend.domain.model.WallpaperOrientation
import xyz.attacktive.wallhavend.domain.model.WallpaperSource
import xyz.attacktive.wallhavend.domain.model.WallpaperTarget
import xyz.attacktive.wallhavend.domain.model.query.Category
import xyz.attacktive.wallhavend.domain.model.query.LicenseFilter
import xyz.attacktive.wallhavend.domain.model.query.Purity
import xyz.attacktive.wallhavend.domain.model.query.Sorting
import xyz.attacktive.wallhavend.domain.model.query.ToplistRange
import xyz.attacktive.wallhavend.domain.repository.SettingsRepository

class SettingsRepositoryTest {
	@get:Rule
	val temporaryFolder = TemporaryFolder()

	private fun wallhaven(id: String) = WallpaperIdentity(WallpaperSource.WALLHAVEN, id)

	private fun TestScope.createRepository(): SettingsRepository {
		val dataStore = PreferenceDataStoreFactory.create(
			scope = backgroundScope,
			produceFile = { temporaryFolder.newFile("test_prefs.preferences_pb") }
		)

		return SettingsRepository(dataStore, FakeAppLogger())
	}

	@Test
	fun `defaults are correct`() = runTest {
		val repository = createRepository()
		val settings = repository.settings.first()

		assertEquals(60, settings.updateIntervalMinutes)
		assertEquals(RotationMode.FRESH_WIFI, settings.rotationMode)
		assertEquals(10, settings.poolSize)
		assertEquals(WallpaperTarget.HOME, settings.wallpaperTarget)
		assertEquals(WallpaperOrientation.AUTOMATIC, settings.wallpaperOrientation)
		assertEquals(setOf(Category.GENERAL), settings.categories)
		assertEquals(setOf(Purity.SFW), settings.purity)
		assertEquals(Sorting.RANDOM, settings.sorting)
		assertEquals(ToplistRange.ONE_MONTH, settings.toplistRange)
		assertEquals(setOf(WallpaperSource.WALLHAVEN), settings.enabledSources)
		assertEquals(LicenseFilter.PUBLIC_DOMAIN, settings.licenseFilter)
	}

	@Test
	fun `an install that predates a second source keeps rotating Wallhaven alone`() = runTest {
		val dataStore = PreferenceDataStoreFactory.create(
			scope = backgroundScope,
			produceFile = { temporaryFolder.newFile("legacy_sources.preferences_pb") }
		)

		dataStore.edit { prefs -> prefs[stringPreferencesKey("search_query")] = "mountains" }

		val repository = SettingsRepository(dataStore, FakeAppLogger())

		assertEquals(setOf(WallpaperSource.WALLHAVEN), repository.settings.first().enabledSources)
	}

	@Test
	fun `enabled sources and the license tier round-trip`() = runTest {
		val repository = createRepository()
		val allSources = setOf(WallpaperSource.WALLHAVEN, WallpaperSource.OPENVERSE, WallpaperSource.PEXAFY)

		repository.save(AppSettings(searchQuery = "marker", enabledSources = allSources, licenseFilter = LicenseFilter.ANY_COMMERCIAL))

		val loaded = repository.settings.first { it.searchQuery == "marker" }

		assertEquals(allSources, loaded.enabledSources)
		assertEquals(LicenseFilter.ANY_COMMERCIAL, loaded.licenseFilter)
	}

	@Test
	fun `a stored source that no longer exists falls back rather than emptying the rotation`() = runTest {
		val dataStore = PreferenceDataStoreFactory.create(
			scope = backgroundScope,
			produceFile = { temporaryFolder.newFile("unknown_source.preferences_pb") }
		)

		dataStore.edit { prefs -> prefs[stringSetPreferencesKey("enabled_sources")] = setOf("someday") }

		val repository = SettingsRepository(dataStore, FakeAppLogger())

		assertEquals(setOf(WallpaperSource.WALLHAVEN), repository.settings.first().enabledSources)
	}

	@Test
	fun `legacy unmetered_only key does not influence rotation mode`() = runTest {
		val dataStore = PreferenceDataStoreFactory.create(
			scope = backgroundScope,
			produceFile = { temporaryFolder.newFile("legacy_prefs.preferences_pb") }
		)

		dataStore.edit { prefs ->
			prefs[booleanPreferencesKey("unmetered_only")] = false
		}

		val repository = SettingsRepository(dataStore, FakeAppLogger())

		assertEquals(RotationMode.FRESH_WIFI, repository.settings.first().rotationMode)
	}

	@Test
	fun `legacy pool size of 0 migrates to the new minimum of 1`() = runTest {
		val dataStore = PreferenceDataStoreFactory.create(
			scope = backgroundScope,
			produceFile = { temporaryFolder.newFile("migrate_pool.preferences_pb") }
		)

		dataStore.edit { prefs -> prefs[intPreferencesKey("pool_size")] = 0 }

		val repository = SettingsRepository(dataStore, FakeAppLogger())

		assertEquals(1, repository.settings.first().poolSize)
	}

	@Test
	fun `save and reload settings round-trips correctly`() = runTest {
		val repository = createRepository()
		val modified = AppSettings(
			searchQuery = "mountains",
			categories = setOf(Category.GENERAL, Category.ANIME),
			purity = setOf(Purity.SFW, Purity.SKETCHY),
			updateIntervalMinutes = 30,
			wallpaperTarget = WallpaperTarget.HOME,
			wallpaperOrientation = WallpaperOrientation.LANDSCAPE,
			rotationMode = RotationMode.FRESH_ANY,
			poolSize = 25,
			apiKey = "secret",
			pexafyApiKey = "pexafy_secret",
			autoStartOnBoot = true,
			sorting = Sorting.TOPLIST,
			toplistRange = ToplistRange.ONE_YEAR
		)

		repository.save(modified)

		val loaded = repository.settings.first { it == modified }

		assertEquals(modified, loaded)
	}

	@Test
	fun `legacy wifiOnly false migrates to fresh-any rotation mode`() = runTest {
		val dataStore = PreferenceDataStoreFactory.create(
			scope = backgroundScope,
			produceFile = { temporaryFolder.newFile("migrate_any.preferences_pb") }
		)

		dataStore.edit { prefs -> prefs[booleanPreferencesKey("wifi_only")] = false }

		val repository = SettingsRepository(dataStore, FakeAppLogger())

		assertEquals(RotationMode.FRESH_ANY, repository.settings.first().rotationMode)
	}

	@Test
	fun `legacy wifiOnly true migrates to fresh-wifi rotation mode`() = runTest {
		val dataStore = PreferenceDataStoreFactory.create(
			scope = backgroundScope,
			produceFile = { temporaryFolder.newFile("migrate_wifi.preferences_pb") }
		)

		dataStore.edit { prefs -> prefs[booleanPreferencesKey("wifi_only")] = true }

		val repository = SettingsRepository(dataStore, FakeAppLogger())

		assertEquals(RotationMode.FRESH_WIFI, repository.settings.first().rotationMode)
	}

	@Test
	fun `explicit rotation mode wins over legacy wifiOnly`() = runTest {
		val dataStore = PreferenceDataStoreFactory.create(
			scope = backgroundScope,
			produceFile = { temporaryFolder.newFile("explicit_mode.preferences_pb") }
		)

		dataStore.edit { prefs ->
			prefs[booleanPreferencesKey("wifi_only")] = false
			prefs[stringPreferencesKey("rotation_mode")] = "PINNED_ONLY"
		}

		val repository = SettingsRepository(dataStore, FakeAppLogger())

		assertEquals(RotationMode.PINNED_ONLY, repository.settings.first().rotationMode)
	}

	@Test
	fun `rotation mode round-trips through save`() = runTest {
		val repository = createRepository()
		repository.save(AppSettings(searchQuery = "marker", rotationMode = RotationMode.PINNED_ONLY))

		val loaded = repository.settings.first { it.searchQuery == "marker" }

		assertEquals(RotationMode.PINNED_ONLY, loaded.rotationMode)
	}

	@Test
	fun `pin and unpin round-trip and survive a full settings save`() = runTest {
		val repository = createRepository()
		assertTrue(repository.settings.first().pinnedIds.isEmpty())

		repository.pin(wallhaven("abc123"))
		repository.pin(wallhaven("def456"))
		assertEquals(setOf("wallhaven_abc123", "wallhaven_def456"), repository.settings.first { it.pinnedIds.size == 2 }.pinnedIds)

		repository.save(AppSettings(searchQuery = "marker"))

		val afterSave = repository.settings.first { it.searchQuery == "marker" }

		assertEquals(setOf("wallhaven_abc123", "wallhaven_def456"), afterSave.pinnedIds)

		repository.unpin(wallhaven("abc123"))
		assertEquals(setOf("wallhaven_def456"), repository.settings.first { it.pinnedIds == setOf("wallhaven_def456") }.pinnedIds)
	}

	@Test
	fun `block and unblock round-trip and survive a full settings save`() = runTest {
		val repository = createRepository()
		assertTrue(repository.settings.first().blockedIds.isEmpty())

		repository.block(wallhaven("abc123"))
		repository.block(wallhaven("def456"))
		assertEquals(setOf("wallhaven_abc123", "wallhaven_def456"), repository.settings.first { it.blockedIds.size == 2 }.blockedIds)

		repository.save(AppSettings(searchQuery = "marker"))

		val afterSave = repository.settings.first { it.searchQuery == "marker" }

		assertEquals(setOf("wallhaven_abc123", "wallhaven_def456"), afterSave.blockedIds)

		repository.unblock(wallhaven("abc123"))
		assertEquals(setOf("wallhaven_def456"), repository.settings.first { it.blockedIds == setOf("wallhaven_def456") }.blockedIds)
	}

	@Test
	fun `unpinning clears a pin stored before wallpapers carried a source`() = runTest {
		val dataStore = PreferenceDataStoreFactory.create(
			scope = backgroundScope,
			produceFile = { temporaryFolder.newFile("legacy_pins.preferences_pb") }
		)

		dataStore.edit { prefs -> prefs[stringSetPreferencesKey("pinned_ids")] = setOf("abc123") }

		val repository = SettingsRepository(dataStore, FakeAppLogger())
		repository.unpin(wallhaven("abc123"))

		assertTrue(repository.settings.first { it.pinnedIds.isEmpty() }.pinnedIds.isEmpty())
	}

	@Test
	fun `unblocking clears a block stored before wallpapers carried a source`() = runTest {
		val dataStore = PreferenceDataStoreFactory.create(
			scope = backgroundScope,
			produceFile = { temporaryFolder.newFile("legacy_blocks.preferences_pb") }
		)

		dataStore.edit { prefs -> prefs[stringSetPreferencesKey("blocked_ids")] = setOf("abc123") }

		val repository = SettingsRepository(dataStore, FakeAppLogger())
		repository.unblock(wallhaven("abc123"))

		assertTrue(repository.settings.first { it.blockedIds.isEmpty() }.blockedIds.isEmpty())
	}

	@Test
	fun `avoidBlurryWallpapers defaults to false and round-trips`() = runTest {
		val repository = createRepository()
		assertFalse(repository.settings.first().avoidBlurryWallpapers)

		repository.save(AppSettings(searchQuery = "marker", avoidBlurryWallpapers = true))

		val loaded = repository.settings.first { it.searchQuery == "marker" }

		assertTrue(loaded.avoidBlurryWallpapers)
	}

	@Test
	fun `auto-update enabled defaults to false`() = runTest {
		val repository = createRepository()
		assertFalse(repository.settings.first().autoUpdateEnabled)
	}

	@Test
	fun `auto-update enabled survives a process restart`() = runTest {
		val file = temporaryFolder.newFile("intent_prefs.preferences_pb")

		val firstScope = CoroutineScope(backgroundScope.coroutineContext + Job())
		val firstProcess = SettingsRepository(
			PreferenceDataStoreFactory.create(scope = firstScope, produceFile = { file }),
			FakeAppLogger()
		)

		firstProcess.setAutoUpdateEnabled(true)
		// Tearing down the DataStore's scope releases the file, simulating the OS killing the process.
		firstScope.coroutineContext.job.cancelAndJoin()

		val secondProcess = SettingsRepository(
			PreferenceDataStoreFactory.create(scope = backgroundScope, produceFile = { file }),
			FakeAppLogger()
		)

		assertTrue(secondProcess.settings.first().autoUpdateEnabled)
	}

	@Test
	fun `rememberThumbnail and unblock manage stored thumbnail URLs`() = runTest {
		val repository = createRepository()
		val identity = WallpaperIdentity(WallpaperSource.PEXAFY, "019e1a0d-1a4f-7d62-856f-e6775b49785d")
		val thumbnailUrl = "https://images.pexels.com/photos/20853949/pexels-photo-20853949.jpeg?w=200"

		repository.rememberThumbnail(identity, thumbnailUrl)
		assertEquals(mapOf(identity.qualified to thumbnailUrl), repository.settings.first { it.thumbnailUrls.isNotEmpty() }.thumbnailUrls)

		repository.block(identity)
		repository.save(AppSettings(searchQuery = "marker"))

		val afterSave = repository.settings.first { it.searchQuery == "marker" }

		assertEquals(mapOf(identity.qualified to thumbnailUrl), afterSave.thumbnailUrls)

		repository.unblock(identity)
		val afterUnblock = repository.settings.first { it.blockedIds.isEmpty() }

		assertTrue(afterUnblock.thumbnailUrls.isEmpty())
	}

	@Test
	fun `rememberMetadata, retainMetadata, and unblock manage stored wallpaper metadata`() = runTest {
		val repository = createRepository()
		val identity = WallpaperIdentity(WallpaperSource.PEXAFY, "019e1a0d-1a4f-7d62-856f-e6775b49785d")
		val metadata = WallpaperMetadata(
			sourceUrl = "https://www.pexels.com/photo/red-fox-walking-in-snow-20853949",
			thumbnailUrl = "https://images.pexels.com/photos/20853949/pexels-photo-20853949.jpeg?w=200",
			upstreamSource = "Pexels",
			photographerName = "Dip Kheto"
		)

		repository.rememberMetadata(identity, metadata)
		assertEquals(mapOf(identity.qualified to metadata), repository.settings.first { it.wallpaperMetadata.isNotEmpty() }.wallpaperMetadata)

		repository.block(identity)
		repository.save(AppSettings(searchQuery = "marker"))

		val afterSave = repository.settings.first { it.searchQuery == "marker" }

		assertEquals(mapOf(identity.qualified to metadata), afterSave.wallpaperMetadata)

		repository.unblock(identity)
		val afterUnblock = repository.settings.first { it.blockedIds.isEmpty() }

		assertTrue(afterUnblock.wallpaperMetadata.isEmpty())
	}

	@Test
	fun `rememberMetadata round-trips licenseUrl and legalAttribution`() = runTest {
		val repository = createRepository()
		val identity = WallpaperIdentity(WallpaperSource.OPENVERSE, "834f0fb2-0c99-400c-8a53-0f1ea0b6ed70")
		val metadata = WallpaperMetadata(
			sourceUrl = "https://commons.wikimedia.org/w/index.php?curid=8723906",
			thumbnailUrl = "https://api.openverse.org/v1/images/834f0fb2-0c99-400c-8a53-0f1ea0b6ed70/thumb/",
			upstreamSource = "Wikimedia",
			licenseType = "CC BY 2.0",
			licenseUrl = "https://creativecommons.org/licenses/by/2.0/",
			photographerName = "Chen Zhao",
			photographerUrl = "https://www.flickr.com/photos/75275041@N00",
			legalAttribution = "\"Central Tian Shan mountains\" by Chen Zhao is licensed under CC BY 2.0. To view a copy of this license, visit https://creativecommons.org/licenses/by/2.0/."
		)

		repository.rememberMetadata(identity, metadata)

		val stored = repository.settings.first { identity.qualified in it.wallpaperMetadata }.wallpaperMetadata[identity.qualified]
		assertEquals(metadata, stored)
	}
}
