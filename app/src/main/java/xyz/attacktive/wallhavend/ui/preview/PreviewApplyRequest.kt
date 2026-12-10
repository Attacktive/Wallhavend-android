package xyz.attacktive.wallhavend.ui.preview

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import xyz.attacktive.wallhavend.domain.service.WallpaperApplyResult

internal class PreviewApplyRequest(private val submit: (String, (WallpaperApplyResult) -> Unit) -> Unit) {
	var pending by mutableStateOf(false)
		private set

	private var onResult: ((WallpaperApplyResult) -> Unit)? = null

	fun apply(path: String, onResult: (WallpaperApplyResult) -> Unit) {
		if (pending) {
			return
		}

		pending = true
		this.onResult = onResult
		submit(path, ::complete)
	}

	fun leavePreview() {
		onResult = null
	}

	private fun complete(result: WallpaperApplyResult) {
		pending = false
		val callback = onResult
		onResult = null
		callback?.invoke(result)
	}
}
