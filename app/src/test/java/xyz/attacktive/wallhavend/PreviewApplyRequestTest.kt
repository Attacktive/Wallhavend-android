package xyz.attacktive.wallhavend

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.attacktive.wallhavend.domain.service.WallpaperApplyResult
import xyz.attacktive.wallhavend.ui.preview.PreviewApplyRequest

class PreviewApplyRequestTest {
	private val submitted = mutableListOf<String>()
	private val delivered = mutableListOf<WallpaperApplyResult>()
	private lateinit var finish: (WallpaperApplyResult) -> Unit
	private val request = PreviewApplyRequest { path, callback ->
		submitted += path
		finish = callback
	}

	@Test
	fun `duplicate taps submit once and a rejected request can be retried`() {
		request.apply("first.jpg", delivered::add)
		request.apply("second.jpg", delivered::add)

		assertEquals(listOf("first.jpg"), submitted)
		assertTrue(request.pending)
		assertTrue(delivered.isEmpty())

		finish(WallpaperApplyResult.FAILED)
		assertFalse(request.pending)
		assertEquals(listOf(WallpaperApplyResult.FAILED), delivered)

		request.apply("second.jpg", delivered::add)
		finish(WallpaperApplyResult.APPLIED)

		assertEquals(listOf("first.jpg", "second.jpg"), submitted)
		assertEquals(listOf(WallpaperApplyResult.FAILED, WallpaperApplyResult.APPLIED), delivered)
	}

	@Test
	fun `leaving discards navigation without resubmitting or canceling the pending request`() {
		request.apply("first.jpg", delivered::add)
		request.leavePreview()
		request.apply("second.jpg", delivered::add)
		finish(WallpaperApplyResult.APPLIED)

		assertTrue(delivered.isEmpty())
		assertFalse(request.pending)
		assertEquals(listOf("first.jpg"), submitted)
	}
}
