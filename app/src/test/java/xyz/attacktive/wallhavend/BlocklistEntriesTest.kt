package xyz.attacktive.wallhavend

import org.junit.Assert.assertEquals
import org.junit.Test
import xyz.attacktive.wallhavend.ui.blocklist.toBlocklistEntries

class BlocklistEntriesTest {
	@Test
	fun `legacy aliases collapse without merging providers that share an id`() {
		val ids = setOf("openverse_abc123", "abc123", "wallhaven_abc123")

		assertEquals(listOf("wallhaven_abc123", "openverse_abc123"), ids.toBlocklistEntries().map { it.qualified })
	}

	@Test
	fun `each provider's ids stay together and sort within the group`() {
		val ids = setOf("pexafy_b", "openverse_z", "wallhaven_d", "openverse_a", "wallhaven_c")
		val expected = listOf("wallhaven_c", "wallhaven_d", "openverse_a", "openverse_z", "pexafy_b")

		assertEquals(expected, ids.toBlocklistEntries().map { it.qualified })
	}
}
