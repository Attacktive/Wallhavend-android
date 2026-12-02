package xyz.attacktive.wallhavend

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.attacktive.wallhavend.domain.model.WallpaperIdentity
import xyz.attacktive.wallhavend.domain.model.WallpaperMetadata
import xyz.attacktive.wallhavend.domain.model.WallpaperSource

class WallpaperIdentityTest {
	@Test
	fun `qualified prefixes the id with its source`() {
		val identity = WallpaperIdentity(WallpaperSource.WALLHAVEN, "abc123")

		assertEquals("wallhaven_abc123", identity.qualified)
	}

	@Test
	fun `a file name is the qualified id plus the extension`() {
		val identity = WallpaperIdentity(WallpaperSource.WALLHAVEN, "abc123")

		assertEquals("wallhaven_abc123.jpg", identity.toFileName("jpg"))
	}

	@Test
	fun `parse round-trips the qualified form`() {
		val identity = WallpaperIdentity(WallpaperSource.WALLHAVEN, "abc123")

		assertEquals(identity, WallpaperIdentity.parse(identity.qualified))
	}

	@Test
	fun `parse reads a bare id as Wallhaven, which is what carries older installs over`() {
		val identity = WallpaperIdentity.parse("abc123")

		assertEquals(WallpaperSource.WALLHAVEN, identity.source)
		assertEquals("abc123", identity.id)
	}

	@Test
	fun `parse keeps an unrecognised prefix as part of the id rather than inventing a source`() {
		val identity = WallpaperIdentity.parse("someday_abc123")

		assertEquals(WallpaperSource.WALLHAVEN, identity.source)
		assertEquals("someday_abc123", identity.id)
	}

	@Test
	fun `parse ignores a source prefix with nothing after it`() {
		val identity = WallpaperIdentity.parse("wallhaven_")

		assertEquals("wallhaven_", identity.id)
	}

	@Test
	fun `a legacy file name and its qualified form are the same wallpaper`() = assertEquals(WallpaperIdentity.parse("abc123"), WallpaperIdentity.parse("wallhaven_abc123"))

	@Test
	fun `matches accepts both the qualified and the legacy bare form`() {
		val identity = WallpaperIdentity(WallpaperSource.WALLHAVEN, "abc123")

		assertTrue(identity.matches(setOf("wallhaven_abc123")))
		assertTrue(identity.matches(setOf("abc123")))
		assertFalse(identity.matches(setOf("wallhaven_def456", "def456")))
	}

	@Test
	fun `persistedForms covers every spelling a removal has to clear`() {
		val identity = WallpaperIdentity(WallpaperSource.WALLHAVEN, "abc123")

		assertEquals(setOf("wallhaven_abc123", "abc123"), identity.persistedForms)
	}

	@Test
	fun `an Openverse identity qualifies and round-trips through parse`() {
		val identity = WallpaperIdentity(WallpaperSource.OPENVERSE, "422cc250-88fb-4696-81fc-477237e355bd")

		assertEquals("openverse_422cc250-88fb-4696-81fc-477237e355bd", identity.qualified)
		assertEquals(identity, WallpaperIdentity.parse(identity.qualified))
	}

	@Test
	fun `an Openverse id has only the one spelling, since none of them predate qualification`() {
		val identity = WallpaperIdentity(WallpaperSource.OPENVERSE, "abc-123")

		assertEquals(setOf("openverse_abc-123"), identity.persistedForms)
		assertFalse(identity.matches(setOf("abc-123")))
	}

	@Test
	fun `a Wallhaven identity points at its own page and thumbnail`() {
		val identity = WallpaperIdentity(WallpaperSource.WALLHAVEN, "abc123")

		assertEquals("https://wallhaven.cc/w/abc123", identity.pageUrl)
		assertEquals("https://th.wallhaven.cc/lg/ab/abc123.jpg", identity.thumbnailUrl)
	}

	@Test
	fun `an Openverse identity points at its Openverse entry and its proxied thumbnail`() {
		val identity = WallpaperIdentity(WallpaperSource.OPENVERSE, "abc-123")

		assertEquals("https://openverse.org/image/abc-123", identity.pageUrl)
		assertEquals("https://api.openverse.org/v1/images/abc-123/thumb/", identity.thumbnailUrl)
	}

	@Test
	fun `an Openverse thumbnail uses the catalog URL unless it is missing or blank`() {
		val identity = WallpaperIdentity(WallpaperSource.OPENVERSE, "abc-123")
		val supplied = WallpaperMetadata(thumbnailUrl = "https://images.example.org/photo.jpg")
		val blank = WallpaperMetadata(thumbnailUrl = "  ")

		assertEquals("https://images.example.org/photo.jpg", identity.thumbnailUrl(mapOf(identity.qualified to supplied)))
		assertEquals("https://api.openverse.org/v1/images/abc-123/thumb/", identity.thumbnailUrl(mapOf(identity.qualified to blank)))
		assertEquals("https://api.openverse.org/v1/images/abc-123/thumb/", identity.thumbnailUrl(emptyMap<String, WallpaperMetadata>()))
	}

	@Test
	fun `a Pexafy identity qualifies and round-trips through parse`() {
		val identity = WallpaperIdentity(WallpaperSource.PEXAFY, "019e1a0d-1a4f-7d62-856f-e6775b49785d")

		assertEquals("pexafy_019e1a0d-1a4f-7d62-856f-e6775b49785d", identity.qualified)
		assertEquals(identity, WallpaperIdentity.parse(identity.qualified))
	}

	@Test
	fun `a Pexafy id has only the one spelling, since none of them predate qualification`() {
		val identity = WallpaperIdentity(WallpaperSource.PEXAFY, "019e1a0d-1a4f-7d62-856f-e6775b49785d")

		assertEquals(setOf("pexafy_019e1a0d-1a4f-7d62-856f-e6775b49785d"), identity.persistedForms)
		assertFalse(identity.matches(setOf("019e1a0d-1a4f-7d62-856f-e6775b49785d")))
	}

	@Test
	fun `a Pexafy identity points at its Pexafy page and uses stored metadata when provided`() {
		val identity = WallpaperIdentity(WallpaperSource.PEXAFY, "019e1a0d-1a4f-7d62-856f-e6775b49785d")
		val metadata = WallpaperMetadata(
			sourceUrl = "https://www.pexels.com/photo/red-fox-walking-in-snow-20853949",
			thumbnailUrl = "https://images.pexels.com/photos/20853949/pexels-photo-20853949.jpeg?w=200",
			upstreamSource = "Pexels",
			photographerName = "Dip Kheto"
		)

		val metadataMap = mapOf(identity.qualified to metadata)

		assertEquals("https://pexafy.com/photos/019e1a0d-1a4f-7d62-856f-e6775b49785d", identity.pageUrl)
		assertEquals("https://www.pexels.com/photo/red-fox-walking-in-snow-20853949", identity.pageUrl(metadataMap))
		assertNull(identity.thumbnailUrl)
		assertEquals("https://images.pexels.com/photos/20853949/pexels-photo-20853949.jpeg?w=200", identity.thumbnailUrl(metadataMap))
	}

	@Test
	fun `galleryDescription formats credit, source link, and license`() {
		val metadata = WallpaperMetadata(
			sourceUrl = "https://www.pexels.com/photo/123",
			upstreamSource = "Pexels",
			licenseType = "free",
			photographerName = "Jane Doe"
		)

		assertEquals(
			"Photo by Jane Doe on Pexels - https://www.pexels.com/photo/123 - License: free",
			metadata.galleryDescription
		)
	}

	@Test
	fun `displayCredit appends named licenses while keeping Pexafy free license hidden`() {
		val openverseMetadata = WallpaperMetadata(
			upstreamSource = "Wikimedia",
			licenseType = " CC BY-SA 2.5 ",
			photographerName = "Daiju Azuma"
		)

		val sourceOnlyMetadata = WallpaperMetadata(
			upstreamSource = "Rawpixel",
			licenseType = "CC0 1.0"
		)

		val licenseOnlyMetadata = WallpaperMetadata(licenseType = "CC0 1.0")
		val pexafyMetadata = WallpaperMetadata(
			upstreamSource = "Pexels",
			licenseType = " fReE ",
			photographerName = "Jane Doe"
		)

		assertEquals("Photo by Daiju Azuma on Wikimedia · CC BY-SA 2.5", openverseMetadata.displayCredit)
		assertEquals("Photo on Rawpixel · CC0 1.0", sourceOnlyMetadata.displayCredit)
		assertEquals("CC0 1.0", licenseOnlyMetadata.displayCredit)
		assertEquals("Photo by Jane Doe on Pexels", pexafyMetadata.displayCredit)
	}

	@Test
	fun `galleryDescription prefers legalAttribution with sourceUrl and falls back to formatted licenseUrl`() {
		val openverseMetadata = WallpaperMetadata(
			sourceUrl = "https://commons.wikimedia.org/w/index.php?curid=8723906",
			upstreamSource = "Wikimedia",
			licenseType = "CC BY 2.0",
			licenseUrl = "https://creativecommons.org/licenses/by/2.0/",
			photographerName = "Chen Zhao",
			legalAttribution = "\"Central Tian Shan mountains\" by Chen Zhao is licensed under CC BY 2.0. To view a copy of this license, visit https://creativecommons.org/licenses/by/2.0/."
		)

		val fallbackMetadata = WallpaperMetadata(
			sourceUrl = "  https://www.flickr.com/photos/example/123  ",
			upstreamSource = "Flickr",
			licenseType = " CC BY 2.0 ",
			licenseUrl = " https://creativecommons.org/licenses/by/2.0/ ",
			photographerName = "Seluryar"
		)

		assertEquals(
			"\"Central Tian Shan mountains\" by Chen Zhao is licensed under CC BY 2.0. To view a copy of this license, visit https://creativecommons.org/licenses/by/2.0/. - https://commons.wikimedia.org/w/index.php?curid=8723906",
			openverseMetadata.galleryDescription
		)

		assertEquals(
			"Photo by Seluryar on Flickr - https://www.flickr.com/photos/example/123 - License: CC BY 2.0 (https://creativecommons.org/licenses/by/2.0/)",
			fallbackMetadata.galleryDescription
		)
	}

	@Test
	fun `galleryDescription does not append a source already present in padded legal attribution`() {
		val metadata = WallpaperMetadata(
			sourceUrl = " https://example.org/photo ",
			legalAttribution = " Photo by Jane: https://example.org/photo "
		)

		assertEquals("Photo by Jane: https://example.org/photo", metadata.galleryDescription)
	}

	@Test
	fun `an Openverse identity prefers foreign_landing_url from metadata and falls back to its Openverse page`() {
		val identity = WallpaperIdentity(WallpaperSource.OPENVERSE, "834f0fb2-0c99-400c-8a53-0f1ea0b6ed70")
		val metadata = WallpaperMetadata(sourceUrl = "https://commons.wikimedia.org/w/index.php?curid=8723906")

		assertEquals(
			"https://commons.wikimedia.org/w/index.php?curid=8723906",
			identity.pageUrl(mapOf(identity.qualified to metadata))
		)

		assertEquals("https://openverse.org/image/834f0fb2-0c99-400c-8a53-0f1ea0b6ed70", identity.pageUrl(emptyMap()))
	}
}
