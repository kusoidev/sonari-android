package app.music.backend.sonari.viewmodels

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.RoomDatabase
import app.music.backend.sonari.db.MusicDatabase
import app.music.backend.sonari.di.AppModule
import app.music.backend.sonari.utils.isLocalMediaId
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.NonCancellable

internal data class LocalRow(val id: String, val bytes: Long, val seconds: Long)

internal suspend fun validateSettings(file: File) {
  if (!file.exists()) return
  if (file.length() > MAX_PREFS) problem("Backup settings are too large.")
  val worker = Job()
  try {
    PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + worker)) { file }.data.first()
  } catch (_: androidx.datastore.core.CorruptionException) {
    problem("Invalid Sonari settings. Choose a different backup.")
  } finally {
    withContext(NonCancellable) { worker.cancelAndJoin() }
  }
}

internal object LibrarySnapshot {
  fun capture(database: MusicDatabase, file: File, job: Job) {
    val live = database.openHelper.writableDatabase
    val path = requireNotNull(live.path)
    live.beginTransaction()
    try {
      // Copy the matching WAL while writers are locked out. A busy checkpoint can leave committed rows there.
      for (suffix in listOf("", "-wal")) {
        val source = File(path + suffix)
        if (suffix.isNotEmpty() && !source.isFile) continue
        source.inputStream().use { input ->
          File(file.path + suffix).outputStream().use { input.transfer(it, MAX_DB, job, file.parentFile) }
        }
      }
    } finally {
      live.endTransaction()
    }
    open(file).use { checkIntegrity(it) }
    if (file.length() > MAX_DB) problem("Library is too large to back up.")
  }

  private fun open(file: File): SQLiteDatabase {
    val db = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE)
    try {
      db.rawQuery("PRAGMA journal_mode=DELETE", null).use {
        check(it.moveToFirst() && it.getString(0).equals("delete", true))
      }
      return db
    } catch (error: Exception) {
      db.close()
      throw error
    }
  }

  private fun checkIntegrity(db: SQLiteDatabase) {
    db.rawQuery("PRAGMA quick_check(1)", null).use {
      if (!it.moveToFirst() || it.getString(0) != "ok") problem("The library database is damaged.")
    }
    db.rawQuery("PRAGMA foreign_key_check", null).use {
      if (it.moveToFirst()) problem("The library contains broken references. Choose another backup.")
    }
  }

  fun validate(context: Context, file: File, version: Int) {
    if (file.length() < 100L) problem("The backup has no usable library.")
    open(file).use { db ->
      if (db.version > version) problem("This backup needs a newer version of Sonari.")
      if (db.version < 1) problem("Not a Sonari database.")
      db.rawQuery("SELECT name FROM sqlite_master WHERE type='trigger' OR lower(sql) LIKE 'create virtual table%'", null).use {
        if (it.moveToFirst()) problem("Unexpected database objects in backup.")
      }
      checkIntegrity(db)
      // Force Room to check the actual tables instead of trusting the supplied identity hash.
      db.execSQL("DROP TABLE IF EXISTS room_master_table")
    }
    try {
      val room = AppModule.libraryBuilder(context, file.name)
        .setJournalMode(RoomDatabase.JournalMode.TRUNCATE).build()
      try {
        check(room.openHelper.writableDatabase.version == version)
      } finally {
        room.close()
      }
    } catch (_: IllegalStateException) {
      problem("This library cannot be migrated to the installed Sonari version.")
    }
    open(file).use { checkIntegrity(it) }
  }

  fun rows(file: File): List<LocalRow> = open(file).use { db ->
    checkIntegrity(db)
    db.rawQuery("SELECT s.id, f.contentLength, s.duration FROM song s LEFT JOIN format f ON f.id=s.id WHERE s.isLocal=1", null).use { c ->
      buildList {
        while (c.moveToNext()) {
          val id = c.getString(0)
          if (!id.isLocalMediaId()) problem("A local song has an invalid media ID.")
          if (size >= MAX_TRACKS) problem("Too many local tracks for one backup.")
          add(LocalRow(id, c.getLong(1), c.getLong(2)))
        }
      }
    }
  }
}
