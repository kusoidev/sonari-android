package app.music.backend.sonari.utils

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.LinkedBlockingQueue
import timber.log.Timber

/**
 * The last lines this app logged, kept on the phone so a bug can be handed over instead of
 * described.
 *
 * `adb logcat` is not there when a song fails on someone else's phone, and Timber's own tree writes
 * to a log that is gone as soon as the process is. Every line is copied to a file here, and the file
 * is trimmed as it grows, so what is exported is what happened just before the trouble started.
 */
object AppLog {
  private const val FileName = "sonari.log"

  /** Lines the file is allowed to grow to before it is trimmed back. */
  private const val MaxLines = 2000

  /** Lines kept when it is trimmed: room to spare over what is exported. */
  private const val KeepLines = 1000

  /** How many lines an export holds. */
  const val ExportLines = 500

  private val queue = LinkedBlockingQueue<String>(4096)

  @Volatile private var writer: Thread? = null

  @Volatile private var logFile: File? = null

  /** Called once from the app, before anything else has a chance to log. */
  fun install(context: Context) {
    if (writer != null) return
    val directory = File(context.filesDir, "logs").apply { mkdirs() }
    logFile = File(directory, FileName)
    // Whatever the last run left behind counts towards the trim, or a file that is already full
    // would keep growing for another two thousand lines.
    written = runCatching { logFile!!.readLines().size }.getOrDefault(0)
    writer =
      Thread(
          {
            while (true) {
              val line = runCatching { queue.take() }.getOrNull() ?: continue
              runCatching { append(line) }
            }
          },
          "sonari-log"
        )
        .apply {
          isDaemon = true
          priority = Thread.MIN_PRIORITY
          start()
        }
    Timber.plant(FileTree())
  }

  /** Handed a line from anywhere, including from a thread that must not wait for the disk. */
  fun offer(line: String) {
    // A full queue means the disk is far behind: the oldest line is worth less than the newest.
    if (!queue.offer(line)) {
      queue.poll()
      queue.offer(line)
    }
  }

  /** Empties the file, for when the user starts over on a clean log. */
  fun clear(context: Context) {
    val file = logFile ?: File(File(context.filesDir, "logs"), FileName)
    runCatching { file.writeText("") }
    written = 0
  }

  /** The last [ExportLines] lines, oldest first. */
  fun tail(context: Context, lines: Int = ExportLines): List<String> {
    val file = logFile ?: File(File(context.filesDir, "logs"), FileName)
    val all =
      runCatching { file.readLines() }.getOrDefault(emptyList()).filter { it.isNotBlank() }
    return all.takeLast(lines)
  }

  /**
   * Writes the last [ExportLines] lines to a file of their own, under the app's own external folder,
   * where a file manager can reach it, and returns it.
   */
  fun export(context: Context): File? {
    val lines = tail(context)
    val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
    val name = "sonari-logs-$stamp.txt"

    val directories =
      listOfNotNull(
        context.getExternalFilesDir("logs"),
        File(context.filesDir, "logs"),
      )
    val file =
      directories
        .map { File(it, name) }
        .firstOrNull { target ->
          runCatching {
              target.parentFile?.mkdirs()
              target.writeText(buildString {
                appendLine("Sonari ${app.music.backend.sonari.BuildConfig.VERSION_NAME}")
                appendLine(
                  "${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} " +
                    "(API ${Build.VERSION.SDK_INT})"
                )
                appendLine("Exported ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())}")
                appendLine("--- last ${lines.size} lines ---")
                lines.forEach { appendLine(it) }
              })
            }
            .isSuccess
        }
    return file
  }

  /** Where the exported files go, for showing the user a path they can open. */
  fun exportDirectory(context: Context): File =
    context.getExternalFilesDir("logs") ?: File(context.filesDir, "logs")

  /** Shares one exported file, which is the way it leaves the phone. */
  fun share(context: Context, file: File) {
    val uri =
      FileProvider.getUriForFile(context, "${context.packageName}.FileProvider", file)
    val intent =
      Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, file.name)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
      }
    runCatching {
      context.startActivity(Intent.createChooser(intent, file.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
  }

  /**
   * Opens the folder the exports are in, in whatever file manager takes a folder. Nothing is
   * guaranteed to accept one, so the caller is told whether it worked and can fall back to the path.
   */
  fun openFolder(context: Context, directory: File): Boolean {
    val uri: Uri =
      runCatching {
          FileProvider.getUriForFile(context, "${context.packageName}.FileProvider", directory)
        }
        .getOrNull() ?: return false
    val intent =
      Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, "resource/folder")
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
      }
    return runCatching {
        context.startActivity(intent)
        true
      }
      .getOrDefault(false)
  }

  /** Lines written since the file was last trimmed, so the file is not read on every line. */
  private var written = 0

  private fun append(line: String) {
    val file = logFile ?: return
    runCatching { file.appendText(line + "\n") }
    written++
    if (written > MaxLines) {
      trim(file)
    }
  }

  /** Keeps the file from growing without an end: the newest lines are the ones worth keeping. */
  private fun trim(file: File) {
    val kept = runCatching { file.readLines() }.getOrDefault(emptyList()).takeLast(KeepLines)
    runCatching { file.writeText(kept.joinToString("\n", postfix = "\n")) }
    written = kept.size
  }

  /** Every Timber line, copied to the file. */
  private class FileTree : Timber.Tree() {
    private val timeFormat = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
      val level =
        when (priority) {
          android.util.Log.VERBOSE -> "V"
          android.util.Log.DEBUG -> "D"
          android.util.Log.INFO -> "I"
          android.util.Log.WARN -> "W"
          android.util.Log.ERROR -> "E"
          else -> "A"
        }
      val text = buildString {
        append(timeFormat.format(Date()))
        append(' ')
        append(level)
        append('/')
        append(tag ?: "Sonari")
        append(": ")
        append(message)
        if (t != null) {
          append('\n')
          append(t.stackTraceToString())
        }
      }
      offer(text)
    }
  }
}
