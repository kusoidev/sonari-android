package app.music.backend.sonari.viewmodels

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.widget.Toast
import androidx.core.app.NotificationCompat
import app.music.backend.sonari.MainActivity
import app.music.backend.sonari.R
import app.music.backend.sonari.db.MusicDatabase
import app.music.backend.sonari.playback.MusicService
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlin.system.exitProcess
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

@AndroidEntryPoint
class BackupService : Service() {
  @Inject lateinit var database: MusicDatabase
  enum class Operation { BACKUP, RESTORE, RECOVER }
  data class Status(val running: Boolean = false, val progress: String = "", val canCancel: Boolean = false, val lastResult: String? = null)

  companion object {
    private const val CHANNEL = "sonari_backups"
    private const val ID = 9041
    private val status = MutableStateFlow(Status())
    val state = status.asStateFlow()
    private var task: Job? = null
    private fun Context.results() = getSharedPreferences(CHANNEL, MODE_PRIVATE)

    fun loadLastResult(context: Context) {
      if (status.value.running) return
      val root = context.noBackupFilesDir.resolve("sonari-restore")
      if (root.resolve("failed").exists()) root.resolve("done").delete()
      val message = when {
        root.resolve("failed").delete() -> "Restore failed. The previous library was kept."
        root.resolve("done").delete() -> "Restore completed."
        else -> context.results().getString("last", null)
      }
      status.value = Status(lastResult = message)
      context.results().edit().putString("last", message).apply()
    }

    fun start(context: Context, uri: Uri, operation: Operation) {
      if (status.value.running) return
      loadLastResult(context)
      status.value = Status(true, "Starting…")
      try {
        check(uri.scheme == "content")
        checkNotNull(context.startForegroundService(Intent(context, BackupService::class.java).apply {
          action = operation.name
          data = uri
          addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }))
      } catch (_: Exception) {
        status.value = Status(lastResult = "Could not start transfer. Reopen Sonari and pick the file again.")
      }
    }

    @Synchronized fun cancel() {
      if (status.value.canCancel) {
        status.value = Status(true, "Cancelling…")
        task?.cancel()
      }
    }

    @Synchronized private fun committing() {
      task?.ensureActive()
      status.value = Status(true, "Finishing restore…")
    }
  }

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private var lastUpdate = 0L
  private fun notification(message: String) = NotificationCompat.Builder(this, CHANNEL)
    .setSmallIcon(R.drawable.backup).setContentTitle("Sonari · Backup and restore")
    .setContentText(message).setOnlyAlertOnce(true).setOngoing(true).setProgress(0, 0, true).build()

  private fun progress(message: String) {
    val now = SystemClock.elapsedRealtime()
    if (now - lastUpdate < 500) return
    lastUpdate = now
    val before = status.value
    if (before.canCancel && status.compareAndSet(before, before.copy(progress = message))) {
      runCatching { getSystemService(NotificationManager::class.java).notify(ID, notification(message)) }
    }
  }

  override fun onBind(intent: Intent?) = null
  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    if (task != null) return START_NOT_STICKY
    try {
      getSystemService(NotificationManager::class.java).createNotificationChannel(
        NotificationChannel(CHANNEL, "Backup and restore", NotificationManager.IMPORTANCE_LOW))
      startForeground(ID, notification("Starting…"))
      val uri = requireNotNull(intent?.data)
      val operation = Operation.valueOf(requireNotNull(intent.action))
      task = scope.launch(start = CoroutineStart.LAZY) {
        val result = try {
          withContext(Dispatchers.IO) {
            results().edit().putString("last", "Transfer interrupted. Do not use an unfinished backup.").commit()
            val engine = BackupEngine(applicationContext, database, ::progress, Companion::committing)
            if (operation == Operation.BACKUP) engine.backup(uri)
            else {
              engine.restore(uri, operation == Operation.RECOVER)
              restart()
            }
          }
          "Backup saved and verified."
        } catch (_: CancellationException) {
          "Cancelled. Discard any incomplete output file."
        } catch (e: BackupProblem) {
          e.message ?: "Invalid backup."
        } catch (_: SecurityException) {
          "Access denied. Allow Music and audio access and select the file again."
        } catch (e: Exception) {
          when {
            e is android.database.sqlite.SQLiteFullException || e.message?.contains("ENOSPC") == true -> "Not enough storage. Free space and retry."
            e is android.database.sqlite.SQLiteException -> "Could not read or validate the library database."
            else -> "Transfer failed. Check free space and file access, then try a local folder."
          }
        }
        finish(result)
      }
      status.value = Status(true, "Preparing…", true)
      task?.start()
    } catch (_: Exception) {
      finish("Android could not start the transfer. Reopen Sonari and try again.")
    }
    return START_NOT_STICKY
  }

  private fun finish(message: String) {
    results().edit().putString("last", message).apply()
    status.value = Status(lastResult = message)
    Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    task = null
    stopForeground(STOP_FOREGROUND_REMOVE)
    stopSelf()
  }

  private fun restart(): Nothing {
    runCatching { stopService(Intent(this, MusicService::class.java)) }
    runCatching { filesDir.resolve(MusicService.PERSISTENT_QUEUE_FILE).delete() }
    runCatching { startActivity(Intent(this, MainActivity::class.java).apply {
      flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
    }) }
    exitProcess(0)
  }

  override fun onTimeout(startId: Int, fgsType: Int) {
    cancel()
    stopSelf()
  }

  override fun onDestroy() {
    scope.cancel()
    super.onDestroy()
  }
}
