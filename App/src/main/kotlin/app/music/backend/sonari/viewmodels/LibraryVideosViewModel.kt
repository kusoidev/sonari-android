package app.music.backend.sonari.viewmodels

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import app.music.backend.sonari.db.MusicDatabase
import java.time.LocalDateTime
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn

@HiltViewModel
class LibraryVideosViewModel
@Inject
constructor(
  database: MusicDatabase,
) : ViewModel() {
  val videos =
    database
      .videos()
      .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
}
