package xyz.attacktive.wallhavend

import java.io.File
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import xyz.attacktive.wallhavend.domain.model.AppError
import xyz.attacktive.wallhavend.domain.model.AppSettings
import xyz.attacktive.wallhavend.domain.model.QuotaExceededException
import xyz.attacktive.wallhavend.domain.model.RotationMode
import xyz.attacktive.wallhavend.domain.model.ScreenInfo
import xyz.attacktive.wallhavend.domain.model.WallpaperIdentity
import xyz.attacktive.wallhavend.domain.model.WallpaperSource
import xyz.attacktive.wallhavend.domain.model.WallpaperTarget
import xyz.attacktive.wallhavend.domain.repository.ServiceStateRepository
import xyz.attacktive.wallhavend.domain.repository.SettingsRepository
import xyz.attacktive.wallhavend.domain.repository.WallpaperRepository
import xyz.attacktive.wallhavend.domain.service.NetworkState
import xyz.attacktive.wallhavend.domain.service.WallpaperApplier
import xyz.attacktive.wallhavend.domain.service.WallpaperApplyResult
import xyz.attacktive.wallhavend.domain.service.WallpaperFileManager
import xyz.attacktive.wallhavend.domain.service.WallpaperMutationCoordinator
import xyz.attacktive.wallhavend.domain.service.WallpaperRotationExecutor

@RunWith(Parameterized::class)
class LocalWallpaperChangeTimeTest(private val prior: Long?) {
	@get:Rule
	val folder = TemporaryFolder()

	private val current by lazy { folder.newFile("current.jpg") }
	private val next by lazy { folder.newFile("next.jpg") }
	private val files = mockk<WallpaperFileManager>()
	private val applier = mockk<WallpaperApplier>()
	private val provider = mockk<WallpaperRepository>()
	private val state = ServiceStateRepository()
	private lateinit var settings: SettingsRepository

	@Test
	fun `offline rotation records a saved wallpaper without a network request`() = runTest {
		val rotation = prepare()
		rotation.performUpdate()

		assertChanged()
		coVerify(exactly = 0) { provider.next(any(), any()) }
	}

	@Test
	fun `pinned rotation records the change without fetching on wifi`() = runTest {
		val rotation = prepare(RotationMode.PINNED_ONLY)
		settings.pin(WallpaperIdentity.parse("current"))
		settings.pin(WallpaperIdentity.parse("next"))
		rotation.networkStateProvider = { NetworkState(online = true, onWifi = true) }
		rotation.performUpdate()

		assertChanged()
		coVerify(exactly = 0) { provider.next(any(), any()) }
	}

	@Test
	fun `cached fallback records the change without hiding the provider error`() = runTest {
		val rotation = prepare()
		rotation.networkStateProvider = { NetworkState(online = true, onWifi = true) }
		coEvery { provider.next(any(), any()) } returns Result.failure(QuotaExceededException(WallpaperSource.WALLHAVEN))
		rotation.performUpdate()

		assertEquals(AppError.QuotaExceeded(WallpaperSource.WALLHAVEN), state.state.value.error)
		assertChanged()
	}

	@Test
	fun `preview records the selected wallpaper and its change time`() = runTest {
		val rotation = prepare()
		assertEquals(WallpaperApplyResult.APPLIED, rotation.applySpecificPath(next.absolutePath))
		assertChanged()
	}

	@Test
	fun `a confirmed block replacement updates the time even when already selected by eviction`() = runTest {
		val rotation = prepare()
		assertEquals(WallpaperApplyResult.APPLIED, rotation.applySpecificPath(current.absolutePath, isBlockReplacement = true))
		assertChanged(current, "older.jpg")
	}

	@Test
	fun `a rejected block replacement keeps the pool bookkeeping but not a new timestamp`() = runTest {
		val rotation = prepare()
		every { applier.apply(next, WallpaperTarget.HOME) } returns Result.success(0)

		assertEquals(WallpaperApplyResult.FAILED, rotation.applySpecificPath(next.absolutePath, isBlockReplacement = true))
		assertState(prior, next, current.absolutePath)
	}

	@Test
	fun `zero IDs leave the current wallpaper in place until a successful retry`() = runTest {
		val rotation = prepare()
		every { applier.apply(next, WallpaperTarget.HOME) } returns Result.success(0)

		assertEquals(WallpaperApplyResult.FAILED, rotation.applySpecificPath(next.absolutePath))
		assertState(prior)

		rotation.performUpdate()
		assertState(prior)

		every { applier.apply(next, WallpaperTarget.HOME) } returns Result.success(2)
		rotation.performUpdate()
		assertChanged()
	}

	@Test
	fun `platform exceptions leave the stored change time alone`() = runTest {
		val rotation = prepare()
		every { applier.apply(next, WallpaperTarget.HOME) } returns Result.failure(SecurityException())

		assertEquals(WallpaperApplyResult.FAILED, rotation.applySpecificPath(next.absolutePath))
		assertState(prior)

		rotation.performUpdate()
		assertState(prior)
	}

	@Test
	fun `missing files and empty pools do not report a change`() = runTest {
		val rotation = prepare()
		check(next.delete())

		assertEquals(WallpaperApplyResult.FILE_UNAVAILABLE, rotation.applySpecificPath(next.absolutePath))
		assertState(prior)

		rotation.performUpdate()
		assertState(prior)

		every { files.listAll() } returns emptyList()
		rotation.performUpdate()
		assertState(prior)
	}

	@Test
	fun `a repeat from preview or a singleton pool does not overwrite time or history`() = runTest {
		val rotation = prepare()
		assertEquals(WallpaperApplyResult.APPLIED, rotation.applySpecificPath(current.absolutePath))
		assertState(prior)

		every { files.listAll() } returns listOf(current)
		rotation.performUpdate()
		assertState(prior)
	}

	private suspend fun TestScope.prepare(mode: RotationMode = RotationMode.FRESH_WIFI): WallpaperRotationExecutor {
		val store = PreferenceDataStoreFactory.create(
			scope = backgroundScope,
			produceFile = { folder.newFile("settings.preferences_pb") }
		)

		settings = SettingsRepository(store, FakeAppLogger())
		settings.save(AppSettings(rotationMode = mode))
		settings.saveServiceState(prior, current.absolutePath, "older.jpg")
		every { files.listAll() } returns listOf(next, current)
		every { applier.apply(any(), WallpaperTarget.HOME) } returns Result.success(1)

		return executor(state).also { it.restoreState() }
	}

	private fun executor(repository: ServiceStateRepository) = WallpaperRotationExecutor(
		context = mockk(relaxed = true),
		settingsRepository = settings,
		wallpaperRepository = provider,
		fileManager = files,
		stateRepository = repository,
		wallpaperMutationCoordinator = WallpaperMutationCoordinator(),
		wallpaperApplier = applier
	).apply {
		networkStateProvider = { NetworkState(online = false, onWifi = false) }
		screenInfoProvider = { ScreenInfo("9x16", 1080, 2400) }
	}

	private suspend fun assertChanged(image: File = next, previous: String = current.absolutePath) {
		val changedAt = checkNotNull(state.state.value.lastUpdatedMs)
		assertTrue(changedAt > (prior ?: 0L))
		assertState(changedAt, image, previous)
	}

	private suspend fun assertState(time: Long?, image: File = current, previous: String = "older.jpg") {
		val restored = ServiceStateRepository()
		executor(restored).restoreState()

		for (snapshot in listOf(state.state.value, restored.state.value)) {
			assertEquals(time, snapshot.lastUpdatedMs)
			assertEquals(image.absolutePath, snapshot.currentWallpaperPath)
			assertEquals(previous, snapshot.previousWallpaperPath)
		}
	}

	companion object {
		@JvmStatic
		@Parameterized.Parameters(name = "prior={0}")
		fun timestamps() = listOf(arrayOf<Long?>(null), arrayOf(123L))
	}
}
