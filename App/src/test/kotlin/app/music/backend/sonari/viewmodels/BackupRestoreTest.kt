package app.music.backend.sonari.viewmodels

import android.content.Context
import android.net.Uri
import app.music.backend.sonari.db.MusicDatabase
import app.music.backend.sonari.di.AppModule
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class BackupRestoreTest {
  private val app: Context get() = RuntimeEnvironment.getApplication()
  private val old = "content://media/external/audio/media/109"
  private val path = "local_audio/${Uri.encode(old)}/one.mp3"
  private fun zip(vararg files: Pair<String, String>): File {
    val source = File.createTempFile("sonari", ".zip", app.cacheDir)
    ZipOutputStream(source.outputStream()).use { out ->
      files.forEach { (name, value) ->
        out.putNextEntry(ZipEntry(name))
        out.write(value.toByteArray())
        out.closeEntry()
      }
    }
    return source
  }
  private fun read(source: File, recover: Boolean = false): BackupArchive {
    val folder = java.nio.file.Files.createTempDirectory(app.cacheDir.toPath(), "work").toFile()
    return BackupArchive(folder, Job()).apply { read(source, recover) {} }
  }

  @Test fun truncatedDirectoryIsNotSuccess() {
    val source = zip(DB to "database", path to "sound")
    assertEquals("sound", read(source).tracks.getValue(old).file.readText())
    source.writeBytes(source.readBytes().dropLast(22).toByteArray())
    assertThrows(BackupProblem::class.java) { read(source) }
    assertEquals(1, read(source, true).tracks.size)
  }

  @Test fun incompleteAudioIsNeverPublished() {
    val source = zip(DB to "database", path to "sound".repeat(100))
    val bytes = source.readBytes()
    val start = String(bytes, Charsets.ISO_8859_1).indexOf(path) + path.length
    source.writeBytes(bytes.copyOf(start + 3))
    assertThrows(BackupProblem::class.java) { read(source) }
    assertTrue(read(source, true).tracks.isEmpty())
  }

  @Test fun incompleteDatabaseStopsEvenExplicitRecovery() {
    val source = zip(DB to "database")
    source.writeBytes(source.readBytes().copyOf(40))
    assertThrows(BackupProblem::class.java) { read(source, true) }
    assertThrows(BackupProblem::class.java) { read(zip(SETTINGS to "settings"), true) }
  }

  @Test fun duplicateIdAndUnsafePathStopBothModes() {
    for (recover in listOf(false, true)) {
      assertThrows(BackupProblem::class.java) { read(zip(DB to "db", path to "a", path + "2" to "b"), recover) }
      assertThrows(BackupProblem::class.java) { read(zip(DB to "db", path + "/evil" to "a"), recover) }
    }
  }

  @Test fun recoveryToleranceRequiresOneMatch() {
    val row = LocalRow(old, 2451310, 197)
    val candidate = Candidate(Uri.parse("content://media/external/audio/media/1"), 198)
    assertEquals(candidate.uri, row.match(listOf(candidate)))
    assertNull(row.match(listOf(candidate.copy(seconds = 199))))
    assertNull(row.match(listOf(candidate, candidate.copy(uri = Uri.parse(old)))))
    assertNull(row.copy(bytes = 0).match(listOf(candidate)))
  }

  @Test fun journalDefersSwapAndKeepsPreviousFiles() {
    val journal = RestoreJournal(app)
    journal.prepare()
    val live = app.getDatabasePath(DB)
    val wal = File(live.path + "-wal")
    live.writeText("original")
    wal.writeText("pending")
    journal.staged.writeText("replacement")
    journal.work.resolve(SETTINGS).writeText("prefs")
    journal.schedule()
    assertEquals("original", live.readText())
    journal.finish()
    journal.finish()
    assertTrue(app.filesDir.resolve("legacy_local_import_done_v4").exists())
    assertEquals("replacement", live.readText())
    assertEquals("prefs", app.filesDir.resolve("datastore/$SETTINGS").readText())
    assertFalse(wal.exists())
    assertEquals("pending", app.noBackupFilesDir.resolve("sonari-restore/previous/$DB-wal").readText())
  }

  @Test fun brokenStagingRestoresOriginal() {
    val journal = RestoreJournal(app)
    journal.prepare()
    val live = app.getDatabasePath(DB)
    live.writeText("original")
    journal.staged.writeText("new")
    journal.schedule()
    journal.staged.delete()
    journal.finish()
    assertEquals("original", live.readText())
    assertTrue(app.noBackupFilesDir.resolve("sonari-restore/failed").exists())
  }

  @Test fun recoveryReusesExistingBytesWithoutInsertingMedia() = runBlocking(Dispatchers.IO) {
    val target = "content://media/external/audio/media/900"
    val track = File.createTempFile("existing", ".mp3", app.cacheDir).apply { writeText("audio") }
    val provider = object : android.content.ContentProvider() {
      override fun onCreate() = true
      override fun getType(uri: Uri) = "audio/mpeg"
      override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?) =
        android.database.MatrixCursor(arrayOf("_id", "_size", "duration")).apply { addRow(arrayOf(900L, 5L, 198000L)) }
      override fun openFile(uri: Uri, mode: String): android.os.ParcelFileDescriptor {
        assertEquals(target, uri.toString())
        return android.os.ParcelFileDescriptor.open(track, android.os.ParcelFileDescriptor.MODE_READ_ONLY)
      }
      override fun insert(uri: Uri, values: android.content.ContentValues?): Uri = error("Duplicate insertion")
      override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = error("Existing track deleted")
      override fun update(uri: Uri, values: android.content.ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = error("Existing track edited")
    }
    provider.attachInfo(app, android.content.pm.ProviderInfo().apply { authority = "media" })
    org.robolectric.shadows.ShadowContentResolver.registerProviderInternal("media", provider)
    val live = AppModule.libraryBuilder(app, DB).build()
    val db = live.openHelper.writableDatabase
    db.execSQL("INSERT INTO song(id,title,duration,liked,totalPlayTime,isLocal) VALUES('$old','one',197,1,0,1)")
    db.execSQL("INSERT INTO format(id,itag,mimeType,codecs,bitrate,contentLength) VALUES('$old',-1,'audio/mpeg','',0,5)")
    val engine = BackupEngine(app, MusicDatabase(live), {}, {})
    val copy = app.cacheDir.resolve("test-snapshot.db")
    LibrarySnapshot.capture(MusicDatabase(live), copy, Job())
    val source = File.createTempFile("local", ".backup", app.cacheDir)
    fun archive(music: Boolean) {
      ZipOutputStream(source.outputStream()).use { zip ->
        zip.putNextEntry(ZipEntry(DB)); zip.write(copy.readBytes()); zip.closeEntry()
        if (music) { zip.putNextEntry(ZipEntry(path)); zip.write(track.readBytes()); zip.closeEntry() }
      }
    }
    archive(false)
    val failure = runCatching { engine.restore(Uri.fromFile(source), false) }.exceptionOrNull()
    assertTrue(failure is BackupProblem)
    assertFalse(app.noBackupFilesDir.resolve("sonari-restore/ready").exists())
    for (recover in listOf(true, false)) {
      archive(!recover)
      engine.restore(Uri.fromFile(source), recover)
      val staged = RestoreJournal(app).staged
      assertEquals(target, LibrarySnapshot.rows(staged).single().id)
      assertEquals("audio", track.readText())
      assertTrue(app.noBackupFilesDir.resolve("sonari-restore/ready").delete())
    }
    live.close()
  }

  @Test fun currentRoomLibrarySurvivesBackupAndColdStart() = runBlocking(Dispatchers.IO) {
    val live = AppModule.libraryBuilder(app, DB).build()
    val engine = BackupEngine(app, MusicDatabase(live), {}, {})
    val db = live.openHelper.writableDatabase
    db.execSQL("INSERT INTO deleted_song(songId,deletedAtMillis) VALUES('before',1)")
    val output = File.createTempFile("library", ".backup", app.cacheDir)
    engine.backup(Uri.fromFile(output))
    db.execSQL("INSERT INTO deleted_song(songId,deletedAtMillis) VALUES('after',2)")
    engine.restore(Uri.fromFile(output), false)
    fun count(database: androidx.sqlite.db.SupportSQLiteDatabase) = database.query("SELECT count(*) FROM deleted_song").use { it.moveToFirst(); it.getInt(0) }
    assertEquals(2, count(db))
    live.close()
    RestoreJournal(app).finish()
    val restored = AppModule.libraryBuilder(app, DB).build()
    try { assertEquals(1, count(restored.openHelper.writableDatabase)) } finally { restored.close() }
  }
}
