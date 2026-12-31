package app.music.backend.sonari.lyrics

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

internal enum class TranslationFailure { OFFLINE, UNREACHABLE, OTHER }

internal fun translationFailure(error: Throwable, online: Boolean?): TranslationFailure {
  if (online == false) return TranslationFailure.OFFLINE
  val networkError = generateSequence(error) { it.cause }.take(10).any {
    it is UnknownHostException || it is SocketException || it is SocketTimeoutException ||
      it.message?.contains("Unable to resolve host", ignoreCase = true) == true
  }
  return when {
    !networkError -> TranslationFailure.OTHER
    online == null -> TranslationFailure.OFFLINE
    else -> TranslationFailure.UNREACHABLE
  }
}

internal fun Context.translationErrorMessage(error: Throwable): String {
  val online = runCatching {
    val manager = getSystemService(ConnectivityManager::class.java) ?: return@runCatching null
    val network = manager.activeNetwork ?: return@runCatching false
    manager.getNetworkCapabilities(network)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
  }.getOrNull()
  return getString(
    when (translationFailure(error, online)) {
      TranslationFailure.OFFLINE -> R.string.translation_offline
      TranslationFailure.UNREACHABLE -> R.string.translation_unreachable
      TranslationFailure.OTHER -> R.string.ai_error_translation_failed
    }
  )
}
