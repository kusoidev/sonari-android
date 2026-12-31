package app.music.backend.sonari.ui.launch

import android.graphics.Bitmap
import android.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LaunchIconTest {
  @Test fun opaqueSquareGetsTransparentCornersAndKeepsCenter() {
    for (side in listOf(108, 432)) {
      val source = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
      source.eraseColor(Color.MAGENTA)
      val icon = roundedLaunchIcon(source)
      val edges = listOf(0, side - 1)
      for (x in edges) for (y in edges) assertEquals(0, Color.alpha(icon.getPixel(x, y)))
      assertEquals(Color.MAGENTA, icon.getPixel(side / 2, side / 2))
      assertEquals(Color.MAGENTA, icon.getPixel(side / 2, 0))
      assertTrue((0 until side / 4).any { Color.alpha(icon.getPixel(it, it)) in 1..254 })
    }
  }
}
