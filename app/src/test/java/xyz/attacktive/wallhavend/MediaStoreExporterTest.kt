package xyz.attacktive.wallhavend

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.Base64
import java.util.zip.CRC32
import android.content.ContentResolver
import android.content.ContentValues
import android.net.Uri
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import com.adobe.internal.xmp.XMPConst
import com.adobe.internal.xmp.XMPException
import com.adobe.internal.xmp.XMPMetaFactory
import com.adobe.internal.xmp.XMPPathFactory
import com.adobe.internal.xmp.options.ParseOptions
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.unmockkAll
import io.mockk.verify
import io.mockk.verifyOrder
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import xyz.attacktive.wallhavend.domain.model.WallpaperMetadata
import xyz.attacktive.wallhavend.ui.home.MediaStoreExporter
import xyz.attacktive.wallhavend.ui.home.embedExifDescription
import xyz.attacktive.wallhavend.ui.home.saveGalleryFile

class MediaStoreExporterTest {
	@get:Rule
	val temporaryFolder = TemporaryFolder()

	@Before
	fun setUp() {
		mockkConstructor(ContentValues::class)

		every { anyConstructed<ContentValues>().put(any<String>(), any<String>()) } just Runs
		every { anyConstructed<ContentValues>().put(any<String>(), any<Int>()) } just Runs
	}

	@After
	fun tearDown() = unmockkAll()

	@Test
	fun `successful save writes pending item then finalizes it`() {
		val contentResolver = mockk<ContentResolver>(relaxed = true)
		val uri = mockk<Uri>()
		val outputStream = ByteArrayOutputStream()
		val bytes = ByteArray(100) { it.toByte() }

		val file = temporaryFolder.newFile("wallhaven_abc123.jpg").also { it.writeBytes(bytes) }

		every { contentResolver.insert(any(), any()) } returns uri
		every { contentResolver.openOutputStream(uri) } returns outputStream
		every { contentResolver.update(uri, any(), null, null) } returns 1

		MediaStoreExporter(contentResolver).save(file, "image/jpeg")

		assertArrayEquals(bytes, outputStream.toByteArray())

		verify(exactly = 1) { anyConstructed<ContentValues>().put(MediaStore.MediaColumns.IS_PENDING, 1) }

		verify(exactly = 1) { anyConstructed<ContentValues>().put(MediaStore.MediaColumns.IS_PENDING, 0) }

		verifyOrder {
			contentResolver.insert(any(), any())
			contentResolver.openOutputStream(uri)
			contentResolver.update(uri, any(), null, null)
		}

		verify(exactly = 0) { contentResolver.delete(uri, null, null) }
	}

	@Test
	fun `missing output stream deletes pending item`() {
		val contentResolver = mockk<ContentResolver>(relaxed = true)
		val uri = mockk<Uri>()
		val file = temporaryFolder.newFile("wallhaven_abc123.jpg").also { it.writeText("wallpaper") }

		every { contentResolver.insert(any(), any()) } returns uri
		every { contentResolver.openOutputStream(uri) } returns null

		assertThrows(IllegalStateException::class.java) {
			MediaStoreExporter(contentResolver).save(file, "image/jpeg")
		}

		verify(exactly = 1) { contentResolver.delete(uri, null, null) }

		verify(exactly = 0) { contentResolver.update(uri, any(), null, null) }
	}

	@Test
	fun `copy failure deletes pending item`() {
		val contentResolver = mockk<ContentResolver>(relaxed = true)
		val uri = mockk<Uri>()
		val outputStream = object: OutputStream() {
			override fun write(byte: Int) {
				throw IOException("copy failed")
			}
		}

		val file = temporaryFolder.newFile("wallhaven_abc123.jpg").also { it.writeText("wallpaper") }

		every { contentResolver.insert(any(), any()) } returns uri
		every { contentResolver.openOutputStream(uri) } returns outputStream

		assertThrows(IOException::class.java) {
			MediaStoreExporter(contentResolver).save(file, "image/jpeg")
		}

		verify(exactly = 1) { contentResolver.delete(uri, null, null) }

		verify(exactly = 0) { contentResolver.update(uri, any(), null, null) }
	}

	@Test
	fun `finalize failure deletes pending item`() {
		val contentResolver = mockk<ContentResolver>(relaxed = true)
		val uri = mockk<Uri>()
		val file = temporaryFolder.newFile("wallhaven_abc123.jpg").also { it.writeText("wallpaper") }

		every { contentResolver.insert(any(), any()) } returns uri
		every { contentResolver.openOutputStream(uri) } returns ByteArrayOutputStream()
		every { contentResolver.update(uri, any(), null, null) } returns 0

		assertThrows(IllegalStateException::class.java) {
			MediaStoreExporter(contentResolver).save(file, "image/jpeg")
		}

		verify(exactly = 1) { contentResolver.delete(uri, null, null) }
	}

	@Test
	fun `save embeds description into exported JPEG EXIF metadata when present`() {
		val contentResolver = mockk<ContentResolver>(relaxed = true)
		val uri = mockk<Uri>()
		val outputStream = ByteArrayOutputStream()

		val file = temporaryFolder.newFile("pexafy_123.jpg").also { it.writeBytes(jpegBytes) }

		every { contentResolver.insert(any(), any()) } returns uri
		every { contentResolver.openOutputStream(uri) } returns outputStream
		every { contentResolver.update(uri, any(), null, null) } returns 1

		val metadata = WallpaperMetadata(
			sourceUrl = "https://example.com/photo",
			licenseType = "free",
			attributionText = "Photo by Jane Doe on Pexels"
		)

		MediaStoreExporter(contentResolver).save(file, "image/jpeg", metadata)

		val exportedFile = temporaryFolder.newFile("exported.jpg").also { it.writeBytes(outputStream.toByteArray()) }

		val exifInterface = ExifInterface(exportedFile)
		val actualDescription = exifInterface.getAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION)

		val expectedDescription = "Photo by Jane Doe on Pexels - https://example.com/photo - License: free"
		assertEquals(expectedDescription, actualDescription)
		assertNull(ExifInterface(file).getAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION))
	}

	@Test
	fun `save embeds description into exported PNG EXIF metadata when present`() {
		val contentResolver = mockk<ContentResolver>(relaxed = true)
		val uri = mockk<Uri>()
		val outputStream = ByteArrayOutputStream()

		val file = temporaryFolder.newFile("pexafy_123.png").also { it.writeBytes(pngBytes) }

		every { contentResolver.insert(any(), any()) } returns uri
		every { contentResolver.openOutputStream(uri) } returns outputStream
		every { contentResolver.update(uri, any(), null, null) } returns 1

		val metadata = WallpaperMetadata(
			sourceUrl = "https://example.com/photo_png",
			licenseType = "free",
			attributionText = "Photo by Jane Doe on Pexels"
		)

		MediaStoreExporter(contentResolver).save(file, "image/png", metadata)

		val exportedFile = temporaryFolder.newFile("exported.png").also { it.writeBytes(outputStream.toByteArray()) }

		val exifInterface = ExifInterface(exportedFile)
		val actualDescription = exifInterface.getAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION)

		val expectedDescription = "Photo by Jane Doe on Pexels - https://example.com/photo_png - License: free"
		assertEquals(expectedDescription, actualDescription)
	}

	@Test
	fun `embedExifDescription writes description to image file`() {
		val file = temporaryFolder.newFile("pre_q.jpg").also { it.writeBytes(jpegBytes) }

		embedExifDescription(file, "Sample Description")

		assertEquals("Sample Description", ExifInterface(file).getAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION))
	}

	@Test
	fun `save embeds Openverse legalAttribution and sourceUrl into exported JPEG EXIF metadata`() {
		val contentResolver = mockk<ContentResolver>(relaxed = true)
		val uri = mockk<Uri>()
		val outputStream = ByteArrayOutputStream()

		val file = temporaryFolder.newFile("openverse_123.jpg").also { it.writeBytes(jpegBytes) }

		every { contentResolver.insert(any(), any()) } returns uri
		every { contentResolver.openOutputStream(uri) } returns outputStream
		every { contentResolver.update(uri, any(), null, null) } returns 1

		val legalAttribution = "\"Central Tian Shan mountains\" by Chen Zhao is licensed under CC BY 2.0. To view a copy of this license, visit https://creativecommons.org/licenses/by/2.0/."
		val metadata = WallpaperMetadata(
			sourceUrl = "https://commons.wikimedia.org/w/index.php?curid=8723906",
			upstreamSource = "Wikimedia",
			licenseType = "CC BY 2.0",
			licenseUrl = "https://creativecommons.org/licenses/by/2.0/",
			photographerName = "Chen Zhao",
			legalAttribution = legalAttribution
		)

		MediaStoreExporter(contentResolver).save(file, "image/jpeg", metadata)

		val exportedFile = temporaryFolder.newFile("exported_openverse.jpg").also { it.writeBytes(outputStream.toByteArray()) }

		val actualDescription = ExifInterface(exportedFile).getAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION)
		assertEquals("$legalAttribution - https://commons.wikimedia.org/w/index.php?curid=8723906", actualDescription)
	}

	@Test
	fun `save creates temporary file outside wallpapers directory and leaves no scratch files`() {
		val contentResolver = mockk<ContentResolver>(relaxed = true)
		val uri = mockk<Uri>()
		val outputStream = ByteArrayOutputStream()
		val wallpapersDirectory = temporaryFolder.newFolder("wallpapers")

		val file = File(wallpapersDirectory, "pexafy_123.jpg").also { it.writeBytes(jpegBytes) }

		every { contentResolver.insert(any(), any()) } returns uri
		every { contentResolver.openOutputStream(uri) } returns outputStream
		every { contentResolver.update(uri, any(), null, null) } returns 1

		val metadata = WallpaperMetadata(
			sourceUrl = "https://example.com/photo",
			attributionText = "Photo by Jane Doe"
		)

		MediaStoreExporter(contentResolver).save(file, "image/jpeg", metadata)

		assertEquals(listOf("pexafy_123.jpg"), wallpapersDirectory.list()?.toList())
	}

	@Test
	fun `save preserves existing XMP and EXIF captions with Unicode credit`() {
		val xmp = """
			<x:xmpmeta xmlns:x="adobe:ns:meta/">
			  <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
			    <rdf:Description rdf:about="uuid:418af802-515e-4f05-a799-25eab4a9da27" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:xmp="http://ns.adobe.com/xap/1.0/" xmlns:xmpMM="http://ns.adobe.com/xap/1.0/mm/" xmlns:archive="https://example.org/archive/" xmpMM:InstanceID="uuid:e9192d62-f336-4470-913a-f8c8525cf345" xmp:CreatorTool="Café" archive:作者="陳">
			      <dc:description><rdf:Alt><rdf:li xml:lang="x-default">Original caption</rdf:li><rdf:li xml:lang="fr">Légende</rdf:li></rdf:Alt></dc:description>
			      <dc:rights><rdf:Alt><rdf:li xml:lang="x-default">Existing credit</rdf:li><rdf:li xml:lang="fr">Existing credit</rdf:li></rdf:Alt></dc:rights>
			    </rdf:Description>
			  </rdf:RDF>
			</x:xmpmeta>
		""".trimIndent().toByteArray(Charsets.UTF_8)

		for ((extension, bytes) in listOf("jpg" to jpegBytes, "png" to pngBytes)) {
			val file = temporaryFolder.newFile("source.$extension").also { it.writeBytes(bytes) }
			ExifInterface(file).apply {
				setAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION, "Original EXIF caption")
				setAttribute(ExifInterface.TAG_ARTIST, "Original artist")
				saveAttributes()
			}

			val image = file.readBytes()
			val xmpChunk = if (extension == "jpg") {
				val payload = "http://ns.adobe.com/xap/1.0/\u0000".toByteArray() + xmp
				byteArrayOf(0xff.toByte(), 0xe1.toByte(), ((payload.size + 2) shr 8).toByte(), (payload.size + 2).toByte()) + payload
			} else {
				val payload = "XML:com.adobe.xmp\u0000\u0000\u0000\u0000\u0000".toByteArray() + xmp
				val chunkType = "iTXt".toByteArray()
				val crc = CRC32().apply { update(chunkType); update(payload) }
				ByteArrayOutputStream().also { stream ->
					DataOutputStream(stream).apply {
						writeInt(payload.size)
						write(chunkType)
						write(payload)
						writeInt(crc.value.toInt())
					}
				}.toByteArray()
			}

			// Insert APP1 after JPEG SOI, or iTXt after PNG's mandatory first IHDR chunk.
			val offset = if (extension == "jpg") { 2 } else { 33 }
			file.writeBytes(image.copyOfRange(0, offset) + xmpChunk + image.copyOfRange(offset, image.size))
			val contentResolver = mockk<ContentResolver>(relaxed = true)
			val uri = mockk<Uri>()
			val output = ByteArrayOutputStream()
			every { contentResolver.insert(any(), any()) } returns uri
			every { contentResolver.openOutputStream(uri) } returns output
			every { contentResolver.update(uri, any(), null, null) } returns 1

			val mimeType = if (extension == "jpg") { "image/jpeg" } else { "image/png" }
			MediaStoreExporter(contentResolver).save(file, mimeType, WallpaperMetadata(attributionText = "Photo by 李 😀"))

			val exported = temporaryFolder.newFile("unicode.$extension").also { it.writeBytes(output.toByteArray()) }
			val exif = ExifInterface(exported)
			assertEquals("Original EXIF caption", exif.getAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION))
			assertEquals("Original artist", exif.getAttribute(ExifInterface.TAG_ARTIST))
			val parsed = XMPMetaFactory.parseFromBuffer(exif.getAttributeBytes(ExifInterface.TAG_XMP)!!, ParseOptions().setOmitNormalization(true))
			assertEquals("uuid:e9192d62-f336-4470-913a-f8c8525cf345", parsed.getPropertyString(XMPConst.NS_XMP_MM, "InstanceID"))
			assertEquals("Café", parsed.getPropertyString(XMPConst.NS_XMP, "CreatorTool"))
			assertEquals("陳", parsed.getPropertyString("https://example.org/archive/", "作者"))
			assertEquals("Original caption", parsed.getPropertyString(XMPConst.NS_DC, XMPPathFactory.composeLangSelector("description", "x-default")))
			assertEquals("Légende", parsed.getPropertyString(XMPConst.NS_DC, XMPPathFactory.composeLangSelector("description", "fr")))
			assertEquals("Existing credit\nPhoto by 李 😀", parsed.getPropertyString(XMPConst.NS_DC, XMPPathFactory.composeLangSelector("rights", "x-default")))
			assertEquals("Existing credit", parsed.getPropertyString(XMPConst.NS_DC, XMPPathFactory.composeLangSelector("rights", "fr")))
		}
	}

	@Test
	fun `unicode credit is written when no XMP exists`() {
		val file = temporaryFolder.newFile("without-xmp.png").also { it.writeBytes(pngBytes) }

		embedExifDescription(file, "Crédit 李")

		val exif = ExifInterface(file)
		val parsed = XMPMetaFactory.parseFromBuffer(exif.getAttributeBytes(ExifInterface.TAG_XMP)!!)
		assertEquals("Crédit 李", parsed.getPropertyString(XMPConst.NS_DC, XMPPathFactory.composeLangSelector("rights", "x-default")))
	}

	@Test
	fun `existing EXIF caption survives ASCII credit`() {
		val file = temporaryFolder.newFile("with-caption.png").also { it.writeBytes(pngBytes) }
		ExifInterface(file).apply {
			setAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION, "Existing caption")
			saveAttributes()
		}

		embedExifDescription(file, "New credit")

		val exif = ExifInterface(file)
		assertEquals("Existing caption", exif.getAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION))
		val parsed = XMPMetaFactory.parseFromBuffer(exif.getAttributeBytes(ExifInterface.TAG_XMP)!!)
		assertEquals("New credit", parsed.getPropertyString(XMPConst.NS_DC, XMPPathFactory.composeLangSelector("rights", "x-default")))
	}

	@Test
	fun `unicode credit adds default rights without changing existing translation`() {
		val file = temporaryFolder.newFile("translated-rights.png").also { it.writeBytes(pngBytes) }
		val xml = """
			<x:xmpmeta xmlns:x="adobe:ns:meta/">
			  <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
			    <rdf:Description rdf:about="" xmlns:dc="http://purl.org/dc/elements/1.1/">
			      <dc:rights><rdf:Alt><rdf:li xml:lang="fr">Original</rdf:li></rdf:Alt></dc:rights>
			    </rdf:Description>
			  </rdf:RDF>
			</x:xmpmeta>
		""".trimIndent()

		ExifInterface(file).apply {
			setAttribute(ExifInterface.TAG_XMP, xml)
			saveAttributes()
		}

		embedExifDescription(file, "Crédit 李")

		val parsed = XMPMetaFactory.parseFromBuffer(ExifInterface(file).getAttributeBytes(ExifInterface.TAG_XMP)!!)
		assertEquals("Original", parsed.getPropertyString(XMPConst.NS_DC, XMPPathFactory.composeLangSelector("rights", "fr")))
		assertEquals("Crédit 李", parsed.getPropertyString(XMPConst.NS_DC, XMPPathFactory.composeLangSelector("rights", "x-default")))
	}

	@Test
	fun `unicode credit preserves scalar rights and unrelated XMP`() {
		for (language in listOf(null, "fr")) {
			val file = temporaryFolder.newFile("scalar-rights-$language.png").also { it.writeBytes(pngBytes) }
			val rights = if (language == null) {
				"""<rdf:Description dc:rights="Cr&#233;dit original" dc:title="Original title"/>"""
			} else {
				"""<rdf:Description dc:title="Original title"><dc:rights xml:lang="$language">Cr&#233;dit original</dc:rights></rdf:Description>"""
			}

			val xml = """
				<rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#" xmlns:dc="http://purl.org/dc/elements/1.1/">
				  $rights
				</rdf:RDF>
			""".trimIndent()

			ExifInterface(file).apply {
				setAttribute(ExifInterface.TAG_XMP, xml)
				saveAttributes()
			}

			embedExifDescription(file, "Crédit 李")

			val packet = ExifInterface(file).getAttributeBytes(ExifInterface.TAG_XMP)!!
			val parsed = XMPMetaFactory.parseFromBuffer(packet, ParseOptions().setOmitNormalization(true))
			assertEquals("Crédit original\nCrédit 李", parsed.getPropertyString(XMPConst.NS_DC, XMPPathFactory.composeLangSelector("rights", "x-default")))
			assertEquals("Original title", parsed.getPropertyString(XMPConst.NS_DC, "title"))
			if (language != null) {
				assertEquals("Crédit original", parsed.getPropertyString(XMPConst.NS_DC, XMPPathFactory.composeLangSelector("rights", language)))
			}
		}
	}

	@Test
	fun `legacy gallery leaves an existing copy untouched if attribution cannot be merged`() {
		val source = temporaryFolder.newFile("source.png")
		source.writeBytes(pngBytes)
		ExifInterface(source).apply {
			setAttribute(ExifInterface.TAG_XMP, "<incomplete")
			saveAttributes()
		}

		val directory = temporaryFolder.newFolder("Pictures")
		val destination = File(directory, "saved.png").also { it.writeText("previous gallery copy") }

		assertThrows(XMPException::class.java) { saveGalleryFile(source, destination, "Photo by 李") }
		assertEquals("previous gallery copy", destination.readText())
		assertEquals(listOf("saved.png"), directory.list()?.toList())

		saveGalleryFile(source, destination, "ASCII credit")
		assertEquals("ASCII credit", ExifInterface(destination).getAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION))
	}

	@Test
	fun `JPEG credit too large for APP1 leaves the previous gallery copy untouched`() {
		val source = temporaryFolder.newFile("source.jpg").also { it.writeBytes(jpegBytes) }
		val directory = temporaryFolder.newFolder("Pictures")
		val destination = File(directory, "saved.jpg").also { it.writeText("previous gallery copy") }
		val oversizedCredit = "李".repeat(22_000)

		assertThrows(IOException::class.java) { saveGalleryFile(source, destination, oversizedCredit) }
		assertEquals("previous gallery copy", destination.readText())
		assertEquals(listOf("saved.jpg"), directory.list()?.toList())
	}

	@Test
	fun `EXIF preparation failure throws and does not insert or leak pending MediaStore record`() {
		val contentResolver = mockk<ContentResolver>(relaxed = true)
		val file = temporaryFolder.newFile("corrupt.jpg").also { it.writeBytes(byteArrayOf(1, 2, 3, 4)) }

		val metadata = WallpaperMetadata(
			sourceUrl = "https://example.com/photo",
			attributionText = "Photo by Jane Doe"
		)

		assertThrows(IOException::class.java) {
			MediaStoreExporter(contentResolver).save(file, "image/jpeg", metadata)
		}

		verify(exactly = 0) { contentResolver.insert(any(), any()) }

		verify(exactly = 0) { contentResolver.delete(any(), any(), any()) }
	}

	private companion object {
		val jpegBytes = Base64.getDecoder()
			.decode("/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAgGBgcGBQgHBwcJCQgKDBQNDAsLDBkSEw8UHRofHh0aHBwgJC4nICIsIxwcKDcpLDAxNDQ0Hyc5PTgyPC4zNDL/2wBDAQkJCQwLDBgNDRgyIRwhMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjL/wAARCAACAAIDASIAAhEBAxEB/8QAHwAAAQUBAQEBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUFBAQAAAF9AQIDAAQRBRIhMUEGE1FhByJxFDKBkaEII0KxwRVS0fAkM2JyggkKFhcYGRolJicoKSo0NTY3ODk6Q0RFRkdISUpTVFVWV1hZWmNkZWZnaGlqc3R1dnd4eXqDhIWGh4iJipKTlJWWl5iZmqKjpKWmp6ipqrKztLW2t7i5usLDxMXGx8jJytLT1NXW19jZ2uHi4+Tl5ufo6erx8vP09fb3+Pn6/8QAHwEAAwEBAQEBAQEBAQAAAAAAAAECAwQFBgcICQoL/8QAtREAAgECBAQDBAcFBAQAAQJ3AAECAxEEBSExBhJBUQdhcRMiMoEIFEKRobHBCSMzUvAVYnLRChYkNOEl8RcYGRomJygpKjU2Nzg5OkNERUZHSElKU1RVVldYWVpjZGVmZ2hpanN0dXZ3eHl6goOEhYaHiImKkpOUlZaXmJmaoqOkpaanqKmqsrO0tba3uLm6wsPExcbHyMnK0tPU1dbX2Nna4uPk5ebn6Onq8vP09fb3+Pn6/9oADAMBAAIRAxEAPwD3+iiigD//2Q==")

		val pngBytes = Base64.getDecoder()
			.decode("iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAIAAAD91JpzAAAAEElEQVR4nGP8zwACTGCSAQANHQEDgslx/wAAAABJRU5ErkJggg==")
	}
}
