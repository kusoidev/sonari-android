package app.music.backend.sonari.dsp.audio

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/**
 * A Freeverb-style room reverb, the other half of the "slowed + reverb" sound.
 *
 * Eight damped comb filters in parallel feed four allpass filters in series, per channel, with the
 * right channel's delay lines offset slightly so the tail spreads out instead of collapsing to the
 * middle. [mix], [roomSize] and [damping] are the three knobs the effect is built around: how much
 * reverb is heard, how long the tail rings, and how fast its high end dies away.
 *
 * At [mix] = 0 the signal is passed through untouched, so a reverb that is not in use costs nothing
 * and toggling it needs no rebuild of the player's audio chain.
 */
@UnstableApi
class ReverbAudioProcessor : AudioProcessor {

  /** 0 = dry, 1 = as much reverb as the effect gives. */
  @Volatile
  var mix: Float = 0f
    set(value) {
      field = value.coerceIn(0f, 1f)
    }

  /** 0 = a small room, 1 = a long, cavernous tail. */
  @Volatile
  var roomSize: Float = 0.55f
    set(value) {
      field = value.coerceIn(0f, 1f)
    }

  /** 0 = bright tail, 1 = dark tail. */
  @Volatile
  var damping: Float = 0.45f
    set(value) {
      field = value.coerceIn(0f, 1f)
    }

  private var channelCount = 0
  private var encoding = C.ENCODING_INVALID
  private var isActive = false

  private var left: ReverbCore? = null
  private var right: ReverbCore? = null

  private var outputBuffer: ByteBuffer = EMPTY_BUFFER
  private var inputEnded = false

  companion object {
    private val EMPTY_BUFFER: ByteBuffer =
      ByteBuffer.allocateDirect(0).order(ByteOrder.nativeOrder())

    /** Freeverb's comb delays, in samples at 44.1 kHz. */
    private val COMB_TUNINGS = intArrayOf(1116, 1188, 1277, 1356, 1422, 1491, 1557, 1617)

    /** Freeverb's allpass delays, in samples at 44.1 kHz. */
    private val ALLPASS_TUNINGS = intArrayOf(556, 441, 341, 225)

    /** Freeverb's stereo spread: the right channel's delays, in samples. */
    private const val STEREO_SPREAD = 23
  }

  override fun configure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
    channelCount = inputAudioFormat.channelCount
    encoding = inputAudioFormat.encoding

    if (encoding != C.ENCODING_PCM_16BIT || channelCount > 2) {
      throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
    }

    left = ReverbCore(inputAudioFormat.sampleRate, 0)
    right = ReverbCore(inputAudioFormat.sampleRate, STEREO_SPREAD)
    applyTuning()

    isActive = channelCount > 0
    return inputAudioFormat
  }

  // Media3 asks isActive() around configure() only, so the effect stays in the chain and mix = 0
  // is handled by passing the samples straight through below.
  override fun isActive(): Boolean = isActive

  override fun queueInput(inputBuffer: ByteBuffer) {
    val inputSize = inputBuffer.remaining()
    if (inputSize == 0) return

    if (outputBuffer.capacity() < inputSize) {
      outputBuffer = ByteBuffer.allocateDirect(inputSize).order(ByteOrder.nativeOrder())
    } else {
      outputBuffer.clear()
    }

    val mixNow = mix
    val leftCore = left
    val rightCore = right

    if (mixNow <= 0f || leftCore == null || rightCore == null) {
      while (inputBuffer.remaining() >= 2) {
        outputBuffer.putShort(inputBuffer.short)
      }
    } else {
      applyTuning()
      // Pulling the dry signal back a little as the reverb comes up is what keeps the sum from
      // clipping; the reverb itself is already unity-gain per channel (the comb outputs are
      // averaged), so the crossfade stays balanced.
      // The wet signal is pulled down a little against the dry one: at an even crossfade the tail
      // sits as loud as the song and the mix turns into a wash.
      val wetGain = mixNow * 0.85f
      val dryGain = 1f - mixNow * 0.35f
      if (channelCount == 2) {
        while (inputBuffer.remaining() >= 4) {
          val l = inputBuffer.short / 32768f
          val r = inputBuffer.short / 32768f
          outputBuffer.putShort(toPcm16(l * dryGain + leftCore.process(l) * wetGain))
          outputBuffer.putShort(toPcm16(r * dryGain + rightCore.process(r) * wetGain))
        }
      } else {
        while (inputBuffer.remaining() >= 2) {
          val sample = inputBuffer.short / 32768f
          outputBuffer.putShort(toPcm16(sample * dryGain + leftCore.process(sample) * wetGain))
        }
      }
      // An odd trailing byte or sample (a malformed frame) goes through untouched rather than being
      // dropped, so the chain never loses audio.
      while (inputBuffer.remaining() >= 2) {
        outputBuffer.putShort(inputBuffer.short)
      }
    }

    outputBuffer.flip()
  }

  override fun getOutput(): ByteBuffer {
    val buffer = outputBuffer
    outputBuffer = EMPTY_BUFFER
    return buffer
  }

  override fun isEnded(): Boolean = inputEnded && outputBuffer.remaining() == 0

  @Deprecated("Deprecated in Java")
  override fun flush() {
    outputBuffer = EMPTY_BUFFER
    inputEnded = false
    clearTails()
  }

  override fun reset() {
    @Suppress("DEPRECATION") flush()
    channelCount = 0
    encoding = C.ENCODING_INVALID
    isActive = false
    left = null
    right = null
  }

  override fun queueEndOfStream() {
    inputEnded = true
  }

  private fun applyTuning() {
    // Freeverb's own range is 0.7..0.98, but at the top of that the tail never dies and the comb
    // filters ring like a metal pipe. Stopping at 0.88 keeps it a room, even at Room size 100%.
    val feedback = 0.62f + roomSize * 0.26f
    val damp = damping * 0.4f
    left?.applyTuning(feedback, damp)
    right?.applyTuning(feedback, damp)
  }

  private fun clearTails() {
    left?.clear()
    right?.clear()
  }

  private fun toPcm16(sample: Float): Short =
    (sample.coerceIn(-1f, 1f) * 32767f).roundToInt().toShort()

  /** One channel's comb/allpass network. */
  private class ReverbCore(sampleRate: Int, spread: Int) {
    private val combs =
      Array(COMB_TUNINGS.size) { index ->
        Comb(scale(COMB_TUNINGS[index], sampleRate) + spread)
      }
    private val allpasses =
      Array(ALLPASS_TUNINGS.size) { index ->
        Allpass(scale(ALLPASS_TUNINGS[index], sampleRate) + spread)
      }

    fun applyTuning(feedback: Float, damp: Float) {
      combs.forEach { comb ->
        comb.feedback = feedback
        comb.damping = damp
      }
    }

    fun clear() {
      combs.forEach(Comb::clear)
      allpasses.forEach(Allpass::clear)
    }

    fun process(input: Float): Float {
      var out = 0f
      combs.forEach { out += it.process(input) }
      // Eight combs summed would be eight times too loud; average them so the wet signal sits at
      // roughly the level of the dry one and [ReverbAudioProcessor.mix] is a plain crossfade.
      out /= combs.size
      allpasses.forEach { out = it.process(out) }
      return out
    }

    /** Freeverb's tunings are for 44.1 kHz; the delay lines follow the player's sample rate. */
    private fun scale(samples: Int, sampleRate: Int): Int =
      (samples.toFloat() * sampleRate / 44_100f).roundToInt().coerceAtLeast(1)
  }

  /** A damped comb filter: the part that gives the tail its length. */
  private class Comb(size: Int) {
    private val buffer = FloatArray(size.coerceAtLeast(1))
    private var index = 0
    private var filterStore = 0f

    @Volatile var feedback = 0.84f

    @Volatile
    var damping = 0.2f
      set(value) {
        field = value.coerceIn(0f, 0.99f)
      }

    fun clear() {
      buffer.fill(0f)
      filterStore = 0f
      index = 0
    }

    fun process(input: Float): Float {
      val output = buffer[index]
      // One-pole lowpass inside the feedback loop: each pass round the delay loses a little high
      // end,
      // which is what a real room does to a tail.
      filterStore = output * (1f - damping) + filterStore * damping
      buffer[index] = input + filterStore * feedback
      index++
      if (index >= buffer.size) index = 0
      return output
    }
  }

  /** An allpass filter: spreads the comb echoes into a dense tail without colouring the sound. */
  private class Allpass(size: Int) {
    private val buffer = FloatArray(size.coerceAtLeast(1))
    private var index = 0

    fun clear() {
      buffer.fill(0f)
      index = 0
    }

    fun process(input: Float): Float {
      val buffered = buffer[index]
      val output = buffered - input
      buffer[index] = input + buffered * 0.5f
      index++
      if (index >= buffer.size) index = 0
      return output
    }
  }
}
