package xyz.attacktive.wallhavend.ui.blocklist

import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import xyz.attacktive.wallhavend.domain.model.WallpaperIdentity
import xyz.attacktive.wallhavend.domain.model.WallpaperMetadata
import xyz.attacktive.wallhavend.domain.repository.SettingsRepository

@HiltViewModel
class BlocklistViewModel @Inject constructor(private val settingsRepository: SettingsRepository): ViewModel() {
	val blockedWallpapers = settingsRepository.settings
		.map { it.blockedIds.toBlocklistEntries() }
		.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

	val wallpaperMetadata = settingsRepository.settings
		.map { it.wallpaperMetadata }
		.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

	fun unblock(identity: WallpaperIdentity) {
		viewModelScope.launch {
			settingsRepository.unblock(identity)
		}
	}
}

internal fun Set<String>.toBlocklistEntries() = mapTo(mutableSetOf(), WallpaperIdentity::parse)
	.sortedWith(compareBy(WallpaperIdentity::source, WallpaperIdentity::id))
