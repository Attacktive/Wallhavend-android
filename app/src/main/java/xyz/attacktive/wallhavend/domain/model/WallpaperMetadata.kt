package xyz.attacktive.wallhavend.domain.model

import kotlinx.serialization.Serializable

@Serializable
data class WallpaperMetadata(
	val sourceUrl: String? = null,
	val thumbnailUrl: String? = null,
	val upstreamSource: String? = null,
	val licenseType: String? = null,
	val licenseUrl: String? = null,
	val photographerName: String? = null,
	val photographerUsername: String? = null,
	val photographerUrl: String? = null,
	val attributionText: String? = null,
	val attributionHtml: String? = null,
	val legalAttribution: String? = null
) {
	private val authorCredit: String? get() {
		if (!attributionText.isNullOrBlank()) {
			return attributionText
		}

		val name = photographerName?.takeIf { it.isNotBlank() }
			?: photographerUsername?.takeIf { it.isNotBlank() }

		val source = upstreamSource?.takeIf { it.isNotBlank() }

		return when {
			name != null && source != null -> "Photo by $name on $source"
			name != null -> "Photo by $name"
			source != null -> "Photo on $source"
			else -> null
		}
	}

	val displayCredit: String? get() {
		val credit = authorCredit
		val license = licenseType.trimmedOrNull()?.takeUnless { it.equals("free", ignoreCase = true) }

		return when {
			credit != null && license != null -> "$credit · $license"
			credit != null -> credit
			else -> license
		}
	}

	val galleryDescription: String? get() {
		val parts = mutableListOf<String>()
		val cleanSourceUrl = sourceUrl.trimmedOrNull()
		val cleanLegalAttribution = legalAttribution.trimmedOrNull()
		if (cleanLegalAttribution != null) {
			parts += cleanLegalAttribution
			if (cleanSourceUrl != null && cleanSourceUrl !in cleanLegalAttribution) {
				parts += cleanSourceUrl
			}

			return parts.joinToString(" - ").takeIf { it.isNotBlank() }
		}

		authorCredit?.let { parts += it }

		cleanSourceUrl?.let { parts += it }

		val cleanLicenseType = licenseType.trimmedOrNull()
		val cleanLicenseUrl = licenseUrl.trimmedOrNull()

		when {
			cleanLicenseType != null && cleanLicenseUrl != null -> parts += "License: $cleanLicenseType ($cleanLicenseUrl)"
			cleanLicenseType != null -> parts += "License: $cleanLicenseType"
			cleanLicenseUrl != null -> parts += "License: $cleanLicenseUrl"
		}

		return parts.joinToString(" - ").takeIf { it.isNotBlank() }
	}
}

private fun String?.trimmedOrNull() = this?.trim()?.takeIf { it.isNotEmpty() }
