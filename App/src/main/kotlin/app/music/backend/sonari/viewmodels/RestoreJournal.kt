package app.music.backend.sonari.viewmodels

import android.content.Context
import android.os.Build
import java.io.File
import java.io.IOException

/** The active Room and DataStore instances must never see their files swapped under them. */
internal class RestoreJournal(private val context: Context) {
  private val root = context.noBackupFilesDir.resolve("sonari-restore")
  private val ready = root.resolve("ready")
  private val applying = root.resolve("applying")
  private val rollback = root.resolve("rollback")
  private val previous = root.resolve("previous")
  val work = root.resolve("work")
  val staged = context.getDatabasePath("sonari-staging.db")
  private val library = context.getDatabasePath(DB)
  private val prefs = context.filesDir.resolve("datastore/$SETTINGS")
  private val settings = work.resolve(SETTINGS)
  private val parts get() = listOf(library) + listOf("-wal", "-shm", "-journal").map { File(library.path + it) }

  fun prepare() {
    if (ready.exists() || applying.exists() || rollback.exists()) problem("Restart Sonari to finish the previous restore.")
    check(!work.exists() || work.deleteRecursively())
    discard()
    check(!staged.exists())
    check(work.mkdirs())
    check(library.parentFile!!.isDirectory || library.parentFile!!.mkdirs())
  }

  fun discard() {
    work.deleteRecursively()
    android.database.sqlite.SQLiteDatabase.deleteDatabase(staged)
  }

  fun schedule() {
    check(staged.isFile && !File(staged.path + "-wal").exists())
    java.io.RandomAccessFile(staged, "rw").use { it.fd.sync() }
    if (settings.exists()) java.io.RandomAccessFile(settings, "rw").use { it.fd.sync() }
    if (settings.exists()) check(prefs.parentFile!!.isDirectory || prefs.parentFile!!.mkdirs())
    val flag = root.resolve("next")
    flag.outputStream().use {
      it.write(if (settings.exists()) 1 else 0)
      it.fd.sync()
    }
    flag.move(ready)
  }

  private fun File.move(to: File) {
    if (!renameTo(to)) throw IOException("Cannot move restore file")
  }

  private fun undo() {
    val restoreSettings = rollback.inputStream().use { it.read() == 1 }
    for (file in parts + if (restoreSettings) listOf(prefs) else emptyList()) {
      val saved = previous.resolve(file.name)
      if (saved.exists()) saved.move(file)
      else if (previous.resolve(file.name + ".absent").exists() && file.exists()) check(file.delete())
    }
    check(rollback.delete())
    root.resolve("failed").createNewFile()
  }

  fun finish() {
    if (rollback.exists()) undo()
    if (!ready.exists() && !applying.exists()) return
    try {
      if (ready.exists()) {
        check(previous.deleteRecursively() && previous.mkdirs())
        ready.move(applying)
      }
      val restoreSettings = applying.inputStream().use { it.read() == 1 }
      // Every move is replayable if the process dies between any two renames.
      for (file in parts + if (restoreSettings) listOf(prefs) else emptyList()) {
        val saved = previous.resolve(file.name)
        val absent = previous.resolve(file.name + ".absent")
        if (!saved.exists() && !absent.exists()) {
          if (file.exists()) file.move(saved) else check(absent.createNewFile())
        }
      }
      if (staged.exists()) staged.move(library)
      check(library.isFile)
      if (restoreSettings) {
        if (settings.exists()) settings.move(prefs)
        check(prefs.isFile)
        context.filesDir.resolve("clear_export_state").createNewFile()
      }
      context.filesDir.resolve("legacy_local_import_done_v4").createNewFile()
      applying.move(root.resolve("done"))
    } catch (error: Exception) {
      if (applying.exists()) {
        applying.move(rollback)
        undo()
      } else {
        ready.move(root.resolve("failed"))
      }
    }
  }

  companion object {
    fun onStart(context: Context) {
      val name = if (Build.VERSION.SDK_INT >= 28) android.app.Application.getProcessName()
        else runCatching { File("/proc/self/cmdline").readText().substringBefore('\u0000') }.getOrNull()
      if (name == context.packageName) RestoreJournal(context).finish()
    }
  }
}
