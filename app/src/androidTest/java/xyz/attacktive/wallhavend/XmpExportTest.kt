package xyz.attacktive.wallhavend

import java.io.File
import android.graphics.Bitmap
import androidx.exifinterface.media.ExifInterface
import androidx.test.platform.app.InstrumentationRegistry
import com.adobe.internal.xmp.XMPConst
import com.adobe.internal.xmp.XMPException
import com.adobe.internal.xmp.XMPMetaFactory
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import xyz.attacktive.wallhavend.ui.home.embedExifDescription

class XmpExportTest {
	@Test
	fun rejectsDoctypeButAcceptsTheSamePacketWithoutIt() {
		val xml = """
			<rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
			  <rdf:Description rdf:about="" xmlns:xmp="http://ns.adobe.com/xap/1.0/" xmp:CreatorTool="Original tool"/>
			</rdf:RDF>
		""".trimIndent()

		val file = File.createTempFile("xmp", ".png", InstrumentationRegistry.getInstrumentation().targetContext.cacheDir)
		try {
			file.outputStream().use { Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }
			ExifInterface(file).apply {
				setAttribute(ExifInterface.TAG_XMP, "<!DOCTYPE rdf:RDF>\n$xml")
				saveAttributes()
			}

			val original = file.readBytes()
			assertThrows(XMPException::class.java) { embedExifDescription(file, "Crédit") }
			assertArrayEquals(original, file.readBytes())

			ExifInterface(file).apply {
				setAttribute(ExifInterface.TAG_XMP, xml)
				saveAttributes()
			}

			embedExifDescription(file, "Crédit")

			val packet = ExifInterface(file).getAttributeBytes(ExifInterface.TAG_XMP)!!
			val rights = XMPMetaFactory.parseFromBuffer(packet).getLocalizedText(XMPConst.NS_DC, "rights", null, "x-default")
			assertEquals("Crédit", rights.value)
		} finally {
			file.delete()
		}
	}
}
