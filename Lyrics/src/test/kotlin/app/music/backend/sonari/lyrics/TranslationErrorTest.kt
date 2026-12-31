package app.music.backend.sonari.lyrics

import java.net.SocketTimeoutException
import java.net.UnknownHostException
import org.junit.Assert.assertEquals
import org.junit.Test

class TranslationErrorTest {
  @Test fun disconnectedPhoneGetsOfflineGuidance() {
    val dns = UnknownHostException("Unable to resolve host translate.googleapis.com")
    assertEquals(TranslationFailure.OFFLINE, translationFailure(dns, false))
    assertEquals(TranslationFailure.OFFLINE, translationFailure(Exception("network failure"), false))
    assertEquals(TranslationFailure.OFFLINE, translationFailure(Exception(dns), null))
  }

  @Test fun workingMobileDataIsNotReportedAsOffline() {
    assertEquals(TranslationFailure.UNREACHABLE, translationFailure(SocketTimeoutException(), true))
    assertEquals(TranslationFailure.UNREACHABLE, translationFailure(Exception("Unable to resolve host"), true))
    assertEquals(TranslationFailure.UNREACHABLE, translationFailure(Exception(UnknownHostException()), true))
  }

  @Test fun providerFailuresDoNotClaimWifiIsMissing() {
    assertEquals(TranslationFailure.OTHER, translationFailure(Exception("HTTP 429"), true))
    assertEquals(TranslationFailure.OTHER, translationFailure(IllegalArgumentException(), null))
  }
}
