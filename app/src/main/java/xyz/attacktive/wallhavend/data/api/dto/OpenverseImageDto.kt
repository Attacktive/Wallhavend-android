package xyz.attacktive.wallhavend.data.api.dto

import java.net.URI
import java.net.URISyntaxException
import java.util.Locale
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import android.annotation.SuppressLint
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import xyz.attacktive.wallhavend.domain.model.Wallpaper
import xyz.attacktive.wallhavend.domain.model.WallpaperIdentity
import xyz.attacktive.wallhavend.domain.model.WallpaperMetadata
import xyz.attacktive.wallhavend.domain.model.WallpaperSource

/**
 * One Openverse result.
 * [width] and [height] are what make the resolution check possible at all: Openverse's own `size` filter is a coarse small/medium/large bucket, so "at least as large as the screen" has to be decided here rather than in the query.
 * Both are nullable because the index doesn't always know them, and a result that can't prove its size is treated as too small.
 * [url] is nullable because [the Openverse schema does not guarantee it](https://api.openverse.org/v1/#schema_image); records without a direct URL can't be downloaded and are skipped.
 */
@SuppressLint("UnsafeOptInUsageError")
@Serializable
data class OpenverseImageDto(
	val id: String,
	val url: String? = null,
	val width: Int? = null,
	val height: Int? = null,
	val thumbnail: String? = null,
	val source: String? = null,
	@SerialName("foreign_landing_url") val foreignLandingUrl: String? = null,
	val creator: String? = null,
	@SerialName("creator_url") val creatorUrl: String? = null,
	val license: String? = null,
	@SerialName("license_version") val licenseVersion: String? = null,
	@SerialName("license_url") val licenseUrl: String? = null,
	val attribution: String? = null
)

fun OpenverseImageDto.toDomain() = Wallpaper(
	identity = WallpaperIdentity(WallpaperSource.OPENVERSE, id),
	directUrl = checkNotNull(url),
	metadata = WallpaperMetadata(
		sourceUrl = foreignLandingUrl.normalizedHttpUrlOrNull() ?: WallpaperIdentity(WallpaperSource.OPENVERSE, id).pageUrl,
		thumbnailUrl = thumbnail.normalizedHttpUrlOrNull(),
		upstreamSource = source.toOpenverseSourceDisplayName(),
		licenseType = formatOpenverseLicense(license, licenseVersion),
		licenseUrl = licenseUrl.normalizedHttpUrlOrNull(),
		photographerName = creator.normalizedSingleLineOrNull(),
		photographerUrl = creatorUrl.normalizedHttpUrlOrNull(),
		legalAttribution = attribution.normalizedSingleLineOrNull()
	)
)

private val WHITESPACE_REGEX = Regex("\\s+")
private val CC_LICENSES = setOf("by", "by-sa", "by-nd", "by-nc", "by-nc-sa", "by-nc-nd")

private fun String?.normalizedOrNull() = this?.trim()?.takeIf { it.isNotEmpty() }

private fun String?.normalizedHttpUrlOrNull(): String? {
	val normalized = normalizedOrNull() ?: return null
	val uri = try {
		URI(normalized)
	} catch (_: URISyntaxException) {
		return null
	}

	if (!uri.isAbsolute || uri.rawAuthority == null) {
		return null
	}

	return normalized.toHttpUrlOrNull()?.toString()
}

private fun String?.normalizedSingleLineOrNull() =
	this?.replace(WHITESPACE_REGEX, " ")
		?.trim()
		?.takeIf { it.isNotEmpty() }

private fun String?.toOpenverseSourceDisplayName(): String? {
	val normalized = normalizedOrNull() ?: return null

	return when (normalized.lowercase(Locale.ROOT)) {
		"flickr" -> "Flickr"
		"wikimedia" -> "Wikimedia"
		"nasa" -> "NASA"
		"rawpixel" -> "Rawpixel"
		"stocksnap" -> "StockSnap"
		else -> normalized.replaceFirstChar { it.titlecase(Locale.ROOT) }
	}
}

private fun formatOpenverseLicense(license: String?, version: String?): String? {
	val rawCode = license.normalizedOrNull() ?: return null

	val code = rawCode.lowercase(Locale.ROOT)
	val base = when {
		code in CC_LICENSES -> "CC ${code.uppercase(Locale.ROOT)}"
		code == "cc0" -> "CC0"
		code == "pdm" -> "PDM"
		else -> rawCode.uppercase(Locale.ROOT)
	}

	val normalizedVersion = version.normalizedOrNull() ?: return base

	return "$base $normalizedVersion"
}
