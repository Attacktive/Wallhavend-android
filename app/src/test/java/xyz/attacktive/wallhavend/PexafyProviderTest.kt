package xyz.attacktive.wallhavend

import java.io.File
import java.io.IOException
import kotlin.random.Random
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response
import retrofit2.Retrofit
import xyz.attacktive.wallhavend.data.api.PexafyApiService
import xyz.attacktive.wallhavend.data.api.dto.PexafyAttributionDto
import xyz.attacktive.wallhavend.data.api.dto.PexafyPaginationDto
import xyz.attacktive.wallhavend.data.api.dto.PexafyPhotoDto
import xyz.attacktive.wallhavend.data.api.dto.PexafySearchResponseDto
import xyz.attacktive.wallhavend.data.api.dto.PexafyUrlsDto
import xyz.attacktive.wallhavend.domain.model.AppSettings
import xyz.attacktive.wallhavend.domain.model.InvalidApiKeyException
import xyz.attacktive.wallhavend.domain.model.MissingApiKeyException
import xyz.attacktive.wallhavend.domain.model.NoResultsException
import xyz.attacktive.wallhavend.domain.model.QuotaExceededException
import xyz.attacktive.wallhavend.domain.model.RateLimitedException
import xyz.attacktive.wallhavend.domain.model.ScreenInfo
import xyz.attacktive.wallhavend.domain.model.UndersizedWallpaperException
import xyz.attacktive.wallhavend.domain.model.Wallpaper
import xyz.attacktive.wallhavend.domain.model.WallpaperIdentity
import xyz.attacktive.wallhavend.domain.model.WallpaperSource
import xyz.attacktive.wallhavend.domain.model.query.Sorting
import xyz.attacktive.wallhavend.domain.repository.PexafyProvider
import xyz.attacktive.wallhavend.domain.repository.ServiceStateRepository
import xyz.attacktive.wallhavend.domain.repository.WallpaperProvider
import xyz.attacktive.wallhavend.domain.repository.WallpaperRepository
import xyz.attacktive.wallhavend.domain.service.WallpaperFileManager

class PexafyProviderTest {
	private val pexafyApiService = mockk<PexafyApiService>()
	private var currentTimeMs = 1_000_000L
	private lateinit var provider: PexafyProvider

	private val portraitScreen = ScreenInfo("9x16", 1080, 2400)
	private val landscapeScreen = ScreenInfo("16x9", 2400, 1080)
	private val squareScreen = ScreenInfo("1x1", 1440, 1440)

	private fun settingsWithKey(
		pexafyApiKey: String = "pexafy_api_test_key",
		searchQuery: String = "",
		filterColor: String = "",
		sorting: Sorting = Sorting.RANDOM,
		avoidBlurryWallpapers: Boolean = false
	) = AppSettings(
		enabledSources = setOf(WallpaperSource.PEXAFY),
		pexafyApiKey = pexafyApiKey,
		searchQuery = searchQuery,
		filterColor = filterColor,
		sorting = sorting,
		avoidBlurryWallpapers = avoidBlurryWallpapers
	)

	private fun makePhoto(
		id: String,
		imageUrl: String? = "https://images.pexels.com/photos/$id.jpeg",
		fullUrl: String? = "https://images.pexels.com/photos/$id.jpeg?w=2400",
		thumbnailUrl: String? = "https://images.pexels.com/photos/$id.jpeg?w=200",
		width: Int? = 4000,
		height: Int? = 4000
	) = PexafyPhotoDto(
		photoId = id,
		imageUrl = imageUrl,
		urls = PexafyUrlsDto(
			thumb = thumbnailUrl,
			small = "https://images.pexels.com/photos/$id.jpeg?w=400",
			regular = "https://images.pexels.com/photos/$id.jpeg?w=1280",
			large = "https://images.pexels.com/photos/$id.jpeg?w=1920",
			full = fullUrl
		),
		width = width,
		height = height,
		orientation = "portrait",
		source = "Pexels",
		licenseType = "free",
		sourceImageUrl = "https://www.pexels.com/photo/$id",
		photographerUsername = "JaneDoe",
		photographerFullName = "Jane Doe",
		photographerUrl = "https://www.pexels.com/@janedoe",
		attribution = PexafyAttributionDto(
			html = "<span>Photo by Jane Doe on Pexels</span>",
			plain = "Photo by Jane Doe on Pexels"
		)
	)

	private fun makePage(
		vararg photos: PexafyPhotoDto,
		hasMore: Boolean = false,
		nextCursor: String? = null
	) = PexafySearchResponseDto(
		success = true,
		data = photos.toList(),
		pagination = PexafyPaginationDto(
			perPage = 20,
			hasMore = hasMore,
			nextCursor = nextCursor
		)
	)

	private fun httpError(code: Int, errorCode: String, retryAfter: String? = null): HttpException {
		val body = """{"success":false,"data":null,"error":{"code":"$errorCode","message":"$errorCode"}}"""
			.toResponseBody("application/json".toMediaType())

		val rawResponse = okhttp3.Response.Builder()
			.code(code)
			.message("Error")
			.protocol(Protocol.HTTP_1_1)
			.request(
				Request.Builder()
					.url("https://api.pexafy.com/api/v1/search/photos")
					.build()
			)
			.apply {
				if (retryAfter != null) {
					header("Retry-After", retryAfter)
				}
			}
			.build()

		return HttpException(Response.error<Any>(body, rawResponse))
	}

	private fun everySearch() = coEvery {
		pexafyApiService.search(any(), any(), any(), any(), any(), any(), any())
	}

	private data class Search(val timeMs: Long, val keyword: String?, val color: String?, val cursor: String?)

	private fun mockFreeTier(respond: suspend (Search) -> PexafySearchResponseDto): List<Search> {
		val searches = mutableListOf<Search>()
		everySearch() coAnswers {
			val search = Search(currentTimeMs, arg(1), arg(3), arg(6))
			searches.add(search)
			if (searches.count { currentTimeMs - it.timeMs < 60_000L } > 5) {
				throw httpError(429, "RATE_LIMITED", retryAfter = "60")
			}

			respond(search)
		}

		return searches
	}

	@Before
	fun setUp() {
		currentTimeMs = 1_000_000L
		provider = PexafyProvider(pexafyApiService) { currentTimeMs }
	}

	@Test
	fun `next fails with MissingApiKeyException when Pexafy API key is blank`() = runTest {
		val result = provider.next(settingsWithKey(pexafyApiKey = "   "), portraitScreen, emptySet())

		assertTrue(result.exceptionOrNull() is MissingApiKeyException)
		coVerify(exactly = 0) { pexafyApiService.search(any(), any(), any(), any(), any(), any(), any()) }
	}

	@Test
	fun `next sends x-api-key header and qualifies returned wallpaper as Pexafy`() = runTest {
		everySearch() returns makePage(makePhoto("019e1a0d-1a4f-7d62-856f-e6775b49785d"))

		val result = provider.next(settingsWithKey(), portraitScreen, emptySet())

		assertTrue(result.isSuccess)
		val wallpaper = result.getOrThrow()
		assertEquals(WallpaperSource.PEXAFY, wallpaper.identity.source)
		assertEquals("019e1a0d-1a4f-7d62-856f-e6775b49785d", wallpaper.identity.id)
		assertEquals("pexafy_019e1a0d-1a4f-7d62-856f-e6775b49785d", wallpaper.identity.qualified)
		assertEquals("https://images.pexels.com/photos/019e1a0d-1a4f-7d62-856f-e6775b49785d.jpeg", wallpaper.directUrl)
		assertEquals("https://images.pexels.com/photos/019e1a0d-1a4f-7d62-856f-e6775b49785d.jpeg?w=200", wallpaper.thumbnailUrl)
		assertEquals("https://www.pexels.com/photo/019e1a0d-1a4f-7d62-856f-e6775b49785d", wallpaper.metadata?.sourceUrl)
		assertEquals("Pexels", wallpaper.metadata?.upstreamSource)
		assertEquals("free", wallpaper.metadata?.licenseType)
		assertEquals("Jane Doe", wallpaper.metadata?.photographerName)
		assertEquals("Photo by Jane Doe on Pexels", wallpaper.metadata?.attributionText)

		coVerify(exactly = 1) {
			pexafyApiService.search(
				apiKey = "pexafy_api_test_key",
				query = null,
				orientation = "portrait",
				colorHex = null,
				sortBy = "relevance",
				perPage = 20,
				cursor = null
			)
		}
	}

	@Test
	fun `falls back to urls full when top-level image_url is omitted on Free plan`() = runTest {
		everySearch() returns makePage(
			makePhoto(
				id = "free-tier-photo",
				imageUrl = null,
				fullUrl = "https://images.unsplash.com/photo-1?w=2400"
			)
		)

		val wallpaper = provider.next(settingsWithKey(), portraitScreen, emptySet()).getOrThrow()

		assertEquals("https://images.unsplash.com/photo-1?w=2400", wallpaper.directUrl)
	}

	@Test
	fun `blank search sends orientation filter without inventing default keywords`() = runTest {
		everySearch() returns makePage(makePhoto("p1"))

		provider.next(settingsWithKey(searchQuery = ""), portraitScreen, emptySet())
		provider.next(settingsWithKey(searchQuery = ""), landscapeScreen, emptySet())
		provider.next(settingsWithKey(searchQuery = ""), squareScreen, emptySet())

		coVerify(exactly = 1) { pexafyApiService.search(any(), null, "portrait", any(), any(), any(), any()) }

		coVerify(exactly = 1) { pexafyApiService.search(any(), null, "landscape", any(), any(), any(), any()) }

		coVerify(exactly = 1) { pexafyApiService.search(any(), null, "square", any(), any(), any(), any()) }
	}

	@Test
	fun `multiple keywords fan out into separate queries`() = runTest {
		everySearch() returns makePage(makePhoto("p1"))

		provider.next(settingsWithKey(searchQuery = "misty forest, mountain lake"), portraitScreen, emptySet())

		coVerify(exactly = 1) { pexafyApiService.search(any(), "misty forest", "portrait", any(), any(), any(), any()) }

		coVerify(exactly = 1) { pexafyApiService.search(any(), "mountain lake", "portrait", any(), any(), any(), any()) }
	}

	@Test
	fun `filterColor maps to hash-prefixed color_hex and sorting maps DATE_ADDED to newest`() = runTest {
		everySearch() returns makePage(makePhoto("p1"))

		provider.next(
			settingsWithKey(filterColor = "cc0000", sorting = Sorting.DATE_ADDED),
			portraitScreen,
			emptySet()
		)

		coVerify(exactly = 1) {
			pexafyApiService.search(
				apiKey = "pexafy_api_test_key",
				query = null,
				orientation = "portrait",
				colorHex = "#cc0000",
				sortBy = "newest",
				perPage = 20,
				cursor = null
			)
		}
	}

	@Test
	fun `avoidBlurryWallpapers drops undersized DTOs and admits Free-plan DTOs whose dimensions are null`() = runTest {
		val undersized = makePhoto("small", width = 800, height = 1200)
		val unknownDimensions = makePhoto("sizeless", width = null, height = null)
		everySearch() returns makePage(undersized, unknownDimensions)

		val result = provider.next(settingsWithKey(avoidBlurryWallpapers = true), portraitScreen, emptySet())

		assertEquals("sizeless", result.getOrThrow().identity.id)
	}

	@Test
	fun `blocked wallpapers and records without downloadable URLs are skipped`() = runTest {
		val unlinked = PexafyPhotoDto(photoId = "unlinked", imageUrl = null, urls = null)
		everySearch() returns makePage(unlinked, makePhoto("blocked-id"), makePhoto("usable-id"))

		val result = provider.next(settingsWithKey(), portraitScreen, setOf("blocked-id"))

		assertEquals("usable-id", result.getOrThrow().identity.id)
	}

	@Test
	fun `follows cursor to next page when cache empties within 5-minute TTL`() = runTest {
		coEvery {
			pexafyApiService.search(any(), any(), any(), any(), any(), any(), null)
		} returns makePage(makePhoto("page1-photo"), hasMore = true, nextCursor = "cursor-page-2")

		coEvery {
			pexafyApiService.search(any(), any(), any(), any(), any(), any(), "cursor-page-2")
		} returns makePage(makePhoto("page2-photo"), hasMore = false, nextCursor = null)

		val first = provider.next(settingsWithKey(), portraitScreen, emptySet()).getOrThrow()
		currentTimeMs += 60_000L
		val second = provider.next(settingsWithKey(), portraitScreen, emptySet()).getOrThrow()

		assertEquals("page1-photo", first.identity.id)
		assertEquals("page2-photo", second.identity.id)
		coVerify(exactly = 1) { pexafyApiService.search(any(), any(), any(), any(), any(), any(), null) }

		coVerify(exactly = 1) { pexafyApiService.search(any(), any(), any(), any(), any(), any(), "cursor-page-2") }
	}

	@Test
	fun `expired cursor after 5 minutes restarts without cursor and advances past already-served first-page photos`() = runTest {
		coEvery {
			pexafyApiService.search(any(), any(), any(), any(), any(), any(), null)
		} returnsMany listOf(
			makePage(makePhoto("page1-photo"), hasMore = true, nextCursor = "stale-cursor"),
			makePage(makePhoto("page1-photo"), hasMore = true, nextCursor = "fresh-cursor")
		)

		coEvery {
			pexafyApiService.search(any(), any(), any(), any(), any(), any(), "fresh-cursor")
		} returns makePage(makePhoto("page2-photo"), hasMore = false, nextCursor = null)

		val first = provider.next(settingsWithKey(), portraitScreen, emptySet()).getOrThrow()
		assertEquals("page1-photo", first.identity.id)

		// Advance past 5-minute cursor TTL
		currentTimeMs += 6 * 60 * 1_000L

		val second = provider.next(settingsWithKey(), portraitScreen, emptySet()).getOrThrow()
		assertEquals("page2-photo", second.identity.id)

		coVerify(exactly = 0) { pexafyApiService.search(any(), any(), any(), any(), any(), any(), "stale-cursor") }

		coVerify(exactly = 2) { pexafyApiService.search(any(), any(), any(), any(), any(), any(), null) }

		coVerify(exactly = 1) { pexafyApiService.search(any(), any(), any(), any(), any(), any(), "fresh-cursor") }
	}

	@Test
	fun `server-rejected cursor falls back to first page without failing the rotation`() = runTest {
		coEvery {
			pexafyApiService.search(any(), any(), any(), any(), any(), any(), null)
		} returnsMany listOf(
			makePage(makePhoto("p1"), hasMore = true, nextCursor = "server-expired-cursor"),
			makePage(makePhoto("p2"), hasMore = false, nextCursor = null)
		)

		coEvery {
			pexafyApiService.search(any(), any(), any(), any(), any(), any(), "server-expired-cursor")
		} throws httpError(400, "INVALID_PARAMS")

		assertEquals("p1", provider.next(settingsWithKey(), portraitScreen, emptySet()).getOrThrow().identity.id)
		assertEquals("p2", provider.next(settingsWithKey(), portraitScreen, emptySet()).getOrThrow().identity.id)
	}

	@Test
	fun `cached search results expire after 24 hours`() = runTest {
		everySearch() returnsMany listOf(
			makePage(makePhoto("day1-a"), makePhoto("day1-b")),
			makePage(makePhoto("day2-a"))
		)

		provider.next(settingsWithKey(), portraitScreen, emptySet()).getOrThrow()
		// Advance 24 hours + 1 second so the remaining cached item from day 1 must be discarded
		currentTimeMs += 24 * 60 * 60 * 1_000L + 1_000L

		val nextDay = provider.next(settingsWithKey(), portraitScreen, emptySet()).getOrThrow()
		assertEquals("day2-a", nextDay.identity.id)
		coVerify(exactly = 2) { pexafyApiService.search(any(), any(), any(), any(), any(), any(), any()) }
	}

	@Test
	fun `401 UNAUTHORIZED maps to InvalidApiKeyException`() = runTest {
		everySearch() throws httpError(401, "UNAUTHORIZED")

		val result = provider.next(settingsWithKey(), portraitScreen, emptySet())

		assertTrue(result.exceptionOrNull() is InvalidApiKeyException)
	}

	@Test
	fun `429 QUOTA_EXCEEDED maps to QuotaExceededException`() = runTest {
		everySearch() throws httpError(429, "QUOTA_EXCEEDED")

		val result = provider.next(settingsWithKey(), portraitScreen, emptySet())

		assertTrue(result.exceptionOrNull() is QuotaExceededException)
	}

	@Test
	fun `429 RATE_LIMITED maps to RateLimitedException with Retry-After and cools down until window elapses`() = runTest {
		everySearch() throws httpError(429, "RATE_LIMITED", retryAfter = "30") andThen makePage(makePhoto("after-cooldown"))

		val first = provider.next(settingsWithKey(), portraitScreen, emptySet())
		val error = first.exceptionOrNull() as RateLimitedException
		assertEquals(30L, error.retryAfterSeconds)

		// Calling again 10s later should short-circuit without hitting the API
		currentTimeMs += 10_000L
		val duringCooldown = provider.next(settingsWithKey(), portraitScreen, emptySet())
		val cooldownError = duringCooldown.exceptionOrNull() as RateLimitedException
		assertEquals(20L, cooldownError.retryAfterSeconds)
		coVerify(exactly = 1) { pexafyApiService.search(any(), any(), any(), any(), any(), any(), any()) }

		// After the 30s Retry-After window passes, the provider calls the API again
		currentTimeMs += 25_000L
		val recovered = provider.next(settingsWithKey(), portraitScreen, emptySet())
		assertEquals("after-cooldown", recovered.getOrThrow().identity.id)
		coVerify(exactly = 2) { pexafyApiService.search(any(), any(), any(), any(), any(), any(), any()) }
	}

	@Test
	fun `empty search results return NoResultsException without looping`() = runTest {
		everySearch() returns makePage()

		val result = provider.next(settingsWithKey(), portraitScreen, emptySet())

		assertTrue(result.exceptionOrNull() is NoResultsException)
		coVerify(exactly = 1) { pexafyApiService.search(any(), any(), any(), any(), any(), any(), any()) }
	}

	@Test
	fun `network failure surfaces IOException`() = runTest {
		everySearch() throws IOException("unreachable")

		val result = provider.next(settingsWithKey(), portraitScreen, emptySet())

		assertTrue(result.exceptionOrNull() is IOException)
	}

	@Test
	fun `recycles exhausted single-photo final page on next rotation without waiting for cursor TTL`() = runTest {
		coEvery {
			pexafyApiService.search(any(), any(), any(), any(), any(), any(), any())
		} returns makePage(makePhoto("single-photo"), hasMore = false, nextCursor = null)

		val first = provider.next(settingsWithKey(), portraitScreen, emptySet()).getOrThrow()
		assertEquals("single-photo", first.identity.id)

		// 1 minute later, cache was emptied by first call, but window was terminal (has_more=false).
		currentTimeMs += 60_000L
		val second = provider.next(settingsWithKey(), portraitScreen, emptySet()).getOrThrow()
		assertEquals("single-photo", second.identity.id)

		// Did not need to wait 5 minutes, and did not throw NoResultsException
		coVerify(exactly = 1) { pexafyApiService.search(any(), any(), any(), any(), any(), any(), any()) }
	}

	@Test
	fun `recycleFallback does not replay a wallpaper that the user blocked`() = runTest {
		coEvery {
			pexafyApiService.search(any(), any(), any(), any(), any(), any(), any())
		} returns makePage(makePhoto("p1"), hasMore = false, nextCursor = null)

		val first = provider.next(settingsWithKey(), portraitScreen, emptySet()).getOrThrow()
		assertEquals("p1", first.identity.id)

		// Rotation 2: p1 was blocked by the user
		val second = provider.next(settingsWithKey(), portraitScreen, setOf("p1"))
		assertTrue(second.exceptionOrNull() is NoResultsException)
	}

	@Test
	fun `does not declare search exhausted while later query windows remain unvisited`() = runTest {
		coEvery {
			pexafyApiService.search(any(), "w1", any(), any(), any(), any(), any())
		} returns makePage(hasMore = false)

		coEvery {
			pexafyApiService.search(any(), "w2", any(), any(), any(), any(), any())
		} returns makePage(hasMore = false)

		coEvery {
			pexafyApiService.search(any(), "w3", any(), any(), any(), any(), any())
		} returns makePage(hasMore = false)

		coEvery {
			pexafyApiService.search(any(), "w4", any(), any(), any(), any(), any())
		} returns makePage(makePhoto("w4-photo"), hasMore = false)

		val result = provider.next(settingsWithKey(searchQuery = "w1, w2, w3, w4"), portraitScreen, emptySet())

		assertEquals("w4-photo", result.getOrThrow().identity.id)
		coVerify(exactly = 1) { pexafyApiService.search(any(), "w4", any(), any(), any(), any(), any()) }
	}

	@Test
	fun `query windows with cursors rotate fairly without starving other windows`() = runTest {
		val requestedKeywords = mutableListOf<String?>()
		coEvery {
			pexafyApiService.search(any(), captureNullable(requestedKeywords), any(), any(), any(), any(), any())
		} returns makePage(makePhoto("p"), hasMore = true, nextCursor = "c")

		// First call requests up to 3 windows
		provider.next(settingsWithKey(searchQuery = "k1, k2, k3, k4"), portraitScreen, emptySet())
		assertEquals(listOf("k1", "k2", "k3"), requestedKeywords)

		// Second call must visit k4 rather than repeatedly picking k1, k2, k3
		provider.next(settingsWithKey(searchQuery = "k1, k2, k3, k4"), portraitScreen, emptySet())
		assertTrue("k4 must be visited in subsequent call", "k4" in requestedKeywords)
	}

	@Test
	fun `cached photos remain available after five searches and the next window resumes at expiry`() = runTest {
		val settings = settingsWithKey(searchQuery = "lake, forest, snow", filterColor = "111111, 222222")
		val searches = mockFreeTier { search ->
			when {
				search.keyword != "snow" -> makePage()
				search.color == "#111111" -> makePage(makePhoto("a"), makePhoto("b"))
				else -> makePage(makePhoto("last"))
			}
		}

		val first = provider.next(settings, portraitScreen, emptySet()).getOrThrow()
		val second = provider.next(settings, portraitScreen, emptySet()).getOrThrow()

		assertEquals(setOf("a", "b"), setOf(first.identity.id, second.identity.id))
		assertEquals(5, searches.size)

		currentTimeMs += 59_999L
		val recycled = provider.next(settings, portraitScreen, setOf("b")).getOrThrow()

		assertEquals("a", recycled.identity.id)
		assertEquals(5, searches.size)

		val throttled = provider.next(settings, portraitScreen, setOf("a", "b")).exceptionOrNull() as RateLimitedException

		assertEquals(1L, throttled.retryAfterSeconds)
		assertEquals(5, searches.size)

		currentTimeMs++
		assertEquals("last", provider.next(settings, portraitScreen, emptySet()).getOrThrow().identity.id)
		assertEquals(6, searches.size)
	}

	@Test
	fun `cold searches with changed filters release only the slots at least a minute old`() = runTest {
		val searches = mockFreeTier { makePage() }
		val first = settingsWithKey(searchQuery = "a, b, c")
		val second = settingsWithKey(searchQuery = "d, e, f, g, h, i")

		assertTrue(provider.next(first, portraitScreen, emptySet()).exceptionOrNull() is NoResultsException)

		currentTimeMs += 10_000L
		val limited = provider.next(second, portraitScreen, emptySet()).exceptionOrNull() as RateLimitedException

		assertEquals(50L, limited.retryAfterSeconds)
		assertEquals(listOf("a", "b", "c", "d", "e"), searches.map { it.keyword })

		currentTimeMs += 50_000L
		val partial = provider.next(second, portraitScreen, emptySet()).exceptionOrNull() as RateLimitedException

		assertEquals(10L, partial.retryAfterSeconds)
		assertEquals(listOf("f", "g", "h"), searches.drop(5).map { it.keyword })

		currentTimeMs += 10_000L
		assertTrue(provider.next(second, portraitScreen, emptySet()).exceptionOrNull() is NoResultsException)
		assertEquals("i", searches.last().keyword)
	}

	@Test
	fun `switching keys keeps the original rolling budget without throttling the replacement`() = runTest {
		everySearch() returns makePage()
		val settings = settingsWithKey(searchQuery = "a, b, c, d, e")

		assertTrue(provider.next(settings, portraitScreen, emptySet()).exceptionOrNull() is NoResultsException)
		assertTrue(provider.next(settingsWithKey(pexafyApiKey = "replacement"), portraitScreen, emptySet()).exceptionOrNull() is NoResultsException)
		assertTrue(provider.next(settings, portraitScreen, emptySet()).exceptionOrNull() is RateLimitedException)
		coVerify(exactly = 6) { pexafyApiService.search(any(), any(), any(), any(), any(), any(), any()) }
	}

	@Test
	fun `rejected cursors share the budget and the deferred reset starts without a cursor`() = runTest {
		val settings = settingsWithKey(searchQuery = "sea, sky")
		val visited = mutableSetOf<String?>()
		val searches = mockFreeTier { search ->
			when {
				visited.add(search.keyword) -> makePage(hasMore = true, nextCursor = "rejected")
				search.cursor != null -> throw httpError(422, "INVALID_PARAMS")
				else -> makePage(makePhoto(search.keyword!!))
			}
		}

		val first = provider.next(settings, portraitScreen, emptySet()).getOrThrow()

		assertEquals(5, searches.size)
		assertEquals(2, searches.count { it.cursor == "rejected" })
		assertNull(searches.last().cursor)

		currentTimeMs += 60_000L
		val second = provider.next(settings, portraitScreen, emptySet()).getOrThrow()

		assertEquals(setOf("sea", "sky"), setOf(first.identity.id, second.identity.id))
		assertEquals(6, searches.size)
		assertNull(searches.last().cursor)
	}

	@Test
	fun `a rejected cursor stays reset when a sibling search then hits a server cooldown`() = runTest {
		val settings = settingsWithKey(searchQuery = "sea, sky")
		val searches = mockFreeTier { search ->
			when {
				search.cursor == "sea" -> throw httpError(400, "INVALID_PARAMS")
				search.cursor == "sky" -> {
					delay(1L)
					throw httpError(429, "RATE_LIMITED", retryAfter = "30")
				}

				search.keyword == "sea" && currentTimeMs > 1_000_000L -> makePage(makePhoto("recovered"))
				else -> makePage(hasMore = true, nextCursor = search.keyword)
			}
		}

		val failure = provider.next(settings, portraitScreen, emptySet()).exceptionOrNull() as RateLimitedException

		assertEquals(30L, failure.retryAfterSeconds)
		assertEquals(4, searches.size)

		currentTimeMs += 30_000L
		val recovered = provider.next(settings, portraitScreen, emptySet()).getOrThrow()

		assertEquals("recovered", recovered.identity.id)
		assertEquals(5, searches.size)
		assertEquals("sea", searches.last().keyword)
		assertNull(searches.last().cursor)
	}

	@Test
	fun `undersized download cannot start a sixth search and Pexafy alone recovers next minute`() = runTest {
		val settings = settingsWithKey(searchQuery = "a, b, c, d, small, large", avoidBlurryWallpapers = true)
		val searches = mockFreeTier { search ->
			when (search.keyword) {
				"small" -> makePage(makePhoto("small", width = null, height = null))
				"large" -> makePage(makePhoto("large"))
				else -> makePage()
			}
		}

		val fileManager = mockk<WallpaperFileManager>()
		coEvery { fileManager.download(match { it.identity.id == "small" }, 1080, 2400) } returns Result.failure(UndersizedWallpaperException(800, 1200, 1080, 2400))
		coEvery { fileManager.download(match { it.identity.id == "large" }, 1080, 2400) } returns Result.success(File("large.jpg"))

		val repository = WallpaperRepository(setOf(provider), fileManager)
		val failure = repository.next(settings, portraitScreen).exceptionOrNull() as RateLimitedException

		assertEquals(60L, failure.retryAfterSeconds)
		assertEquals(5, searches.size)
		coVerify(exactly = 1) { fileManager.download(any(), any(), any()) }

		currentTimeMs += 60_000L
		assertEquals("large", repository.next(settings, portraitScreen).getOrThrow().wallpaper.identity.id)
		assertEquals(6, searches.size)
	}

	@Test
	fun `server cooldown allows rotation through either configured alternative without another Pexafy search`() = runTest {
		val searches = mockFreeTier { throw httpError(429, "RATE_LIMITED", retryAfter = "90") }
		val settings = settingsWithKey()

		assertTrue(provider.next(settings, portraitScreen, emptySet()).exceptionOrNull() is RateLimitedException)

		currentTimeMs += 60_000L
		for (source in listOf(WallpaperSource.WALLHAVEN, WallpaperSource.OPENVERSE)) {
			val wallpaper = Wallpaper(identity = WallpaperIdentity(source, "fallback"), directUrl = "https://cdn/fallback.jpg")
			val fallback = mockk<WallpaperProvider>()
			every { fallback.source } returns source
			coEvery { fallback.next(any(), any(), any()) } returns Result.success(wallpaper)

			val fileManager = mockk<WallpaperFileManager>()
			coEvery { fileManager.download(wallpaper, any(), any()) } returns Result.success(File("fallback.jpg"))

			val keepOrder = mockk<Random>()
			every { keepOrder.nextInt(2) } returns 1

			val repository = WallpaperRepository(setOf(provider, fallback), fileManager, ServiceStateRepository(), keepOrder)
			val result = repository.next(settings.copy(enabledSources = setOf(WallpaperSource.PEXAFY, source)), portraitScreen).getOrThrow()

			assertEquals(wallpaper, result.wallpaper)
			assertEquals(30L, (result.warning as RateLimitedException).retryAfterSeconds)
			assertEquals(1, searches.size)
		}
	}

	@Test
	fun `rejected cursor followed by rate limit on reset retry maps to RateLimitedException with Retry-After`() = runTest {
		coEvery {
			pexafyApiService.search(any(), any(), any(), any(), any(), any(), null)
		} returns makePage(makePhoto("p1"), hasMore = true, nextCursor = "bad-cursor")

		provider.next(settingsWithKey(), portraitScreen, emptySet())

		coEvery {
			pexafyApiService.search(any(), any(), any(), any(), any(), any(), "bad-cursor")
		} throws httpError(400, "INVALID_PARAMS")

		coEvery {
			pexafyApiService.search(any(), any(), any(), any(), any(), any(), null)
		} throws httpError(429, "RATE_LIMITED", retryAfter = "45")

		val result = provider.next(settingsWithKey(), portraitScreen, emptySet())
		assertTrue(result.exceptionOrNull() is RateLimitedException)
		assertEquals(45L, (result.exceptionOrNull() as RateLimitedException).retryAfterSeconds)
	}

	@Test
	fun `Retrofit client sends x-api-key header, omits key from URL, and deserializes live schema`() = runTest {
		val server = MockWebServer()
		server.enqueue(
			MockResponse()
				.setResponseCode(200)
				.setHeader("Content-Type", "application/json")
				.setBody(sampleSearchResponseJson())
		)

		try {
			server.start()
			val json = Json { ignoreUnknownKeys = true }

			val api = Retrofit.Builder()
				.baseUrl(server.url("/"))
				.client(OkHttpClient())
				.addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
				.build()
				.create(PexafyApiService::class.java)

			val realProvider = PexafyProvider(api) { currentTimeMs }

			val wallpaper = realProvider.next(
				settingsWithKey(pexafyApiKey = "pexafy_api_live_secret", searchQuery = "red fox in snow"),
				landscapeScreen,
				emptySet()
			).getOrThrow()

			val recorded = server.takeRequest()
			assertEquals("pexafy_api_live_secret", recorded.getHeader("x-api-key"))
			assertFalse(recorded.path.orEmpty().contains("pexafy_api_live_secret"))
			assertTrue(recorded.path.orEmpty().startsWith("/api/v1/search/photos?"))
			assertEquals("pexafy_019e1a0d-1a4f-7d62-856f-e6775b49785d", wallpaper.identity.qualified)
			assertEquals("https://images.pexels.com/photos/20853949/pexels-photo-20853949.jpeg", wallpaper.directUrl)
			assertEquals("https://images.pexels.com/photos/20853949/pexels-photo-20853949.jpeg?w=200", wallpaper.thumbnailUrl)
		} finally {
			server.shutdown()
		}
	}

	private fun sampleSearchResponseJson() =
		"""
		{
		  "success": true,
		  "data": [
		    {
		      "photo_id": "019e1a0d-1a4f-7d62-856f-e6775b49785d",
		      "image_url": "https://images.pexels.com/photos/20853949/pexels-photo-20853949.jpeg",
		      "urls": {
		        "thumb": "https://images.pexels.com/photos/20853949/pexels-photo-20853949.jpeg?w=200",
		        "small": "https://images.pexels.com/photos/20853949/pexels-photo-20853949.jpeg?w=400",
		        "regular": "https://images.pexels.com/photos/20853949/pexels-photo-20853949.jpeg?w=1280",
		        "large": "https://images.pexels.com/photos/20853949/pexels-photo-20853949.jpeg?w=1920",
		        "full": "https://images.pexels.com/photos/20853949/pexels-photo-20853949.jpeg?w=2400"
		      },
		      "width": 8234,
		      "height": 5489,
		      "orientation": "landscape",
		      "source": "Pexels",
		      "license_type": "free",
		      "source_image_url": "https://www.pexels.com/photo/red-fox-walking-in-snow-20853949",
		      "photographer_username": "dip-kheto",
		      "photographer_full_name": "Dip Kheto",
		      "photographer_url": "https://www.pexels.com/search/users/Dip%20Kheto/",
		      "attribution": {
		        "html": "<span>Photo by Dip Kheto on Pexels</span>",
		        "plain": "Photo by Dip Kheto on Pexels"
		      }
		    }
		  ],
		  "meta": {
		    "request_id": "ad7140d9-2cc2-4134-8bae-6b90ba3dede2",
		    "took_ms": 86.42
		  },
		  "pagination": {
		    "next_cursor": "eyJycyI6IjBlYWNjM2Q5MjI0NTRjMmFiYTc4NjBhMGIwZjJkZDlkIiwicCI6MSwicHAiOjJ9",
		    "per_page": 20,
		    "has_more": true
		  },
		  "error": null
		}
		""".trimIndent()
}
