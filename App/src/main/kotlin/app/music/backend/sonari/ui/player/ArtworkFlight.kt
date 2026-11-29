package app.music.backend.sonari.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.toSize
import coil3.compose.AsyncImage
import kotlin.math.roundToInt

/** Where a cover is drawn: its rectangle in root pixels, and the corner radius it is clipped to. */
data class ArtworkSlot(val rect: Rect, val cornerRadius: Dp)

/**
 * The cover's hand-off from the player into the queue's header.
 *
 * The player's artwork and the 48dp slot in the queue header are the same cover, so the queue no
 * longer fades its own copy in while the player throws its copy away into the corner: one cover
 * travels from the artwork's place on the player to the slot, and the header's own copy only takes
 * over once it has landed, exactly on top of it.
 *
 * Both rectangles are measured, in root pixels, so nothing has to know the layout of either screen:
 * [player] is the artwork as the player draws it, [queue] is the slot as the queue draws it - and the
 * slot moves with the sheet, which is what lets the cover ride along and stay on it.
 */
@Stable
class ArtworkFlight {
  var player by mutableStateOf<ArtworkSlot?>(null)
  var queue by mutableStateOf<ArtworkSlot?>(null)
}

/**
 * Reports where the player's artwork is drawn, for [ArtworkFlight] to carry the cover from.
 *
 * The radius reported is the one the cover is actually drawn with, so the travelling copy starts out
 * with the same soft corners instead of growing them as it flies.
 */
fun Modifier.reportArtworkSlot(flight: ArtworkFlight?, cornerRadius: Dp): Modifier =
  onGloballyPositioned { coordinates ->
    if (flight == null) return@onGloballyPositioned
    flight.player =
      ArtworkSlot(
        rect = Rect(coordinates.positionInRoot(), coordinates.size.toSize()),
        cornerRadius = cornerRadius,
      )
  }

/** A smooth S from 0 at [edge0] to 1 at [edge1], flat at both ends. */
internal fun smoothStep(edge0: Float, edge1: Float, value: Float): Float {
  if (edge1 <= edge0) return if (value < edge1) 0f else 1f
  val t = ((value - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
  return t * t * (3f - 2f * t)
}

/** How far into the move the player's own copy has been taken over by the travelling one. */
private const val COVER_HANDED_OVER = 0.06f

/**
 * How far the cover has moved at a given sheet progress.
 *
 * The sheet is animated on a spring, which crosses most of its travel in the first frames: read
 * straight off that, the cover jumped to halfway at once and then crawled the rest of the way. The
 * square spreads the move over the whole animation, so it starts gently, carries the cover along and
 * settles as the sheet lands.
 */
internal fun artworkMove(progress: Float): Float {
  val p = progress.coerceIn(0f, 1f)
  return p * p
}

/** From here the queue header's own copy is solid under the travelling one. */
internal const val SLOT_TAKES_COVER = 0.85f

/** How far into the drag the queue's slot has become the solid copy of the cover. */
internal fun artworkHandoff(progress: Float): Float = smoothStep(0.9f, 1f, artworkMove(progress))

/** Has the travelling copy taken the cover over from the player's own? */
internal fun artworkCarried(progress: Float): Boolean = artworkMove(progress) >= COVER_HANDED_OVER

/** Is the queue header's copy of the cover solid yet? */
internal fun slotHoldsCover(progress: Float): Boolean = artworkMove(progress) >= SLOT_TAKES_COVER

/**
 * The travelling copy's opacity: it fades in over the player's copy, stays solid while it flies,
 * and fades out over the queue's copy in the header.
 */
internal fun artworkFlightAlpha(progress: Float): Float {
  val move = artworkMove(progress)
  return if (move < COVER_HANDED_OVER) smoothStep(0f, COVER_HANDED_OVER, move)
  else 1f - artworkHandoff(progress)
}

/**
 * The one cover that travels. Drawn on top of the sheet, so it is never clipped by the queue rising
 * under it, and driven entirely by [progress] - the queue sheet's own drag progress. It holds on the
 * player while the sheet climbs towards it, then flies into the header slot and shrinks into it, so
 * pushing the sheet back down simply brings it home again, and tapping while it is still moving picks
 * it up from wherever it is.
 */
@Composable
fun ArtworkFlightOverlay(
  flight: ArtworkFlight,
  progress: () -> Float,
  url: String?,
  crop: Boolean,
  modifier: Modifier = Modifier,
) {
  val from = flight.player ?: return
  val to = flight.queue ?: from
  if (url.isNullOrEmpty()) return

  val density = LocalDensity.current
  var origin by remember { mutableStateOf(Offset.Zero) }

  // The cover keeps the size it was measured at and is only scaled: the move then lives entirely in
  // the placement and layer lambdas below, which are re-run per frame, so a drag never recomposes this
  // overlay (and the image inside it) - which is what made the move stutter.
  val fromWidth = from.rect.width.coerceAtLeast(1f)
  val fromHeight = from.rect.height.coerceAtLeast(1f)
  val toWidth = to.rect.width.coerceAtLeast(1f)
  val toHeight = to.rect.height.coerceAtLeast(1f)

  // Even at zero alpha the cover stays composed: the image is loaded and ready while the queue is
  // still shut, so the first frame it is needed in is a frame it can already draw. Unmounting it
  // would mean loading it the moment the drag starts, and the empty frame that shows up as a blink.
  Box(modifier = modifier.onGloballyPositioned { origin = it.positionInRoot() }) {
    Box(
      modifier =
        Modifier.size(
            width = with(density) { fromWidth.toDp() },
            height = with(density) { fromHeight.toDp() },
          )
          .offset {
            // Read in here, not in the composition: the cover is re-placed every frame of the drag
            // without anything recomposing.
            val move = artworkMove(progress())
            IntOffset(
              (from.rect.center.x +
                  (to.rect.center.x - from.rect.center.x) * move -
                  origin.x -
                  fromWidth / 2f)
                .roundToInt(),
              (from.rect.center.y +
                  (to.rect.center.y - from.rect.center.y) * move -
                  origin.y -
                  fromHeight / 2f)
                .roundToInt(),
            )
          }
          .graphicsLayer {
            // Scaling from the centre keeps the middle of the cover exactly where the offset put it,
            // so size and position can be driven separately without either drifting.
            val move = artworkMove(progress())
            scaleX = 1f + (toWidth / fromWidth - 1f) * move
            scaleY = 1f + (toHeight / fromHeight - 1f) * move
            alpha = artworkFlightAlpha(progress())
            shape =
              RoundedCornerShape(
                from.cornerRadius + (to.cornerRadius - from.cornerRadius) * move
              )
            clip = true
          }
          // The same backing the player draws behind its artwork. A thumbnail that is not square
          // leaves bars either side of it in that colour, and a travelling copy without them would
          // make those bars disappear while the picture is in the air.
          .background(MaterialTheme.colorScheme.surfaceVariant)
    ) {
      AsyncImage(
        model = url,
        contentDescription = null,
        contentScale = if (crop) ContentScale.Crop else ContentScale.Fit,
        modifier = Modifier.fillMaxSize(),
      )
    }
  }
}
