package xyz.attacktive.wallhavend.ui.home

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import android.content.ContentResolver
import android.content.ContentValues
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import com.adobe.internal.xmp.XMPConst
import com.adobe.internal.xmp.XMPMetaFactory
import com.adobe.internal.xmp.XMPPathFactory
import com.adobe.internal.xmp.options.ParseOptions
import com.adobe.internal.xmp.options.SerializeOptions
import xyz.attacktive.wallhavend.domain.model.WallpaperMetadata

internal class MediaStoreExporter(private val contentResolver: ContentResolver) {
	fun save(file: File, mimeType: String, metadata: WallpaperMetadata? = null) {
		val description = metadata?.galleryDescription
		val sourceFile = if (description != null) {
			val temporaryFile = File.createTempFile("wallhavend_export_", ".${file.extension}")
			try {
				file.copyTo(temporaryFile, overwrite = true)
				embedExifDescription(temporaryFile, description)
				temporaryFile
			} catch (exception: Throwable) {
				temporaryFile.delete()
				throw exception
			}
		} else {
			file
		}

		try {
			val pendingValues = ContentValues().apply {
				put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
				put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
				put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/Wallhavend")
				put(MediaStore.MediaColumns.IS_PENDING, 1)
			}

			val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, pendingValues)
				?: error("Failed to create MediaStore entry")

			try {
				contentResolver.openOutputStream(uri)
					?.use { outputStream -> sourceFile.inputStream().use { inputStream -> inputStream.copyTo(outputStream) } }
					?: error("Failed to open output stream")

				val finalizedValues = ContentValues().apply {
					put(MediaStore.MediaColumns.IS_PENDING, 0)
				}

				check(contentResolver.update(uri, finalizedValues, null, null) == 1) { "Failed to finalize MediaStore entry" }
			} catch (exception: Throwable) {
				val cleanupFailure = runCatching { contentResolver.delete(uri, null, null) }.exceptionOrNull()
				if (cleanupFailure != null) {
					exception.addSuppressed(cleanupFailure)
				}

				throw exception
			}
		} finally {
			if (sourceFile != file) {
				sourceFile.delete()
			}
		}
	}
}

internal fun saveGalleryFile(source: File, destination: File, description: String?) {
	val temporaryFile = File.createTempFile(".wallhavend_export_", ".${source.extension}", destination.parentFile)
	try {
		source.copyTo(temporaryFile, overwrite = true)
		description?.let { embedExifDescription(temporaryFile, it) }
		Files.move(temporaryFile.toPath(), destination.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
	} finally {
		temporaryFile.delete()
	}
}

internal fun embedExifDescription(file: File, description: String) {
	val exifInterface = ExifInterface(file)
	val existingDescription = exifInterface.getAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION)
	if (description.all { it.code < 128 } && existingDescription == null) {
		exifInterface.setAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION, description)
	} else {
		val xmp = exifInterface.getAttributeBytes(ExifInterface.TAG_XMP)
			?.let { XMPMetaFactory.parseFromBuffer(it, ParseOptions().setOmitNormalization(true).setDisallowDoctype(true)) }
			?: XMPMetaFactory.create()

		val rightsPath = XMPPathFactory.composeLangSelector("rights", "x-default")
		val existingRights = xmp.getPropertyString(XMPConst.NS_DC, rightsPath)
		if (existingRights != null) {
			if (existingRights != description && existingRights.lineSequence().none { it == description }) {
				xmp.setProperty(XMPConst.NS_DC, rightsPath, "$existingRights\n$description")
			}
		} else if (xmp.doesPropertyExist(XMPConst.NS_DC, "rights")) {
			xmp.insertArrayItem(XMPConst.NS_DC, "rights", 1, description)
			val itemPath = XMPPathFactory.composeArrayItemPath("rights", 1)
			xmp.setQualifier(XMPConst.NS_DC, itemPath, XMPConst.NS_XML, "lang", "x-default")
		} else {
			xmp.setLocalizedText(XMPConst.NS_DC, "rights", null, "x-default", description)
		}

		val packet = XMPMetaFactory.serializeToBuffer(xmp, SerializeOptions().setOmitPacketWrapper(true))
		exifInterface.setXmpPacket(packet)
	}

	exifInterface.saveAttributes()
}

private fun ExifInterface.setXmpPacket(packet: ByteArray) {
	// The string setter allocates ASCII bytes; the pinned AndroidX writer saves the raw tag buffer for both JPEG and PNG.
	setAttribute(ExifInterface.TAG_XMP, " ".repeat(packet.size))
	val buffer = checkNotNull(getAttributeBytes(ExifInterface.TAG_XMP))
	check(buffer.size == packet.size && buffer === getAttributeBytes(ExifInterface.TAG_XMP)) { "ExifInterface does not expose writable XMP bytes" }
	packet.copyInto(buffer)
}
