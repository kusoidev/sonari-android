package app.music.backend.sonari.viewmodels

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class LocalAudioRestoreTest {
  private val context: Context get() = RuntimeEnvironment.getApplication()
  private val first = "content://media/external/audio/media/1"
  private val second = "content://media/external/audio/media/2"

  private class AudioProvider(private val dir: File) : ContentProvider() {
    val names = mutableListOf<String>()
    val files = mutableMapOf<String, File>()
    override fun onCreate() = true
    override fun getType(uri: Uri) = "audio/mpeg"
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
      selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri {
      names.add(requireNotNull(values).getAsString(MediaStore.MediaColumns.DISPLAY_NAME))
      val id = (3 - names.size).toString()
      files[id] = File.createTempFile("track", ".mp3", dir)
      return Uri.withAppendedPath(uri, id)
    }
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor =
      ParcelFileDescriptor.open(files.getValue(requireNotNull(uri.lastPathSegment)), ParcelFileDescriptor.parseMode(mode))
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 1
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
      files.remove(uri.lastPathSegment)?.delete()
      return 1
    }
  }

  private fun provider() = AudioProvider(context.cacheDir).also {
    it.attachInfo(context, android.content.pm.ProviderInfo().apply { authority = "media" })
    ShadowContentResolver.registerProviderInternal("media", it)
  }

  @Test fun zipRestoresBytesAndSwapsCollidingIdsAcrossLibrary() {
    val provider = provider()
    val file = context.cacheDir.resolve("library.db")
    SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
      db.execSQL("CREATE TABLE song(id TEXT PRIMARY KEY, liked INTEGER, thumbnailUrl TEXT)")
      db.execSQL("CREATE TABLE playlist_song_map(songId TEXT REFERENCES song(id))")
      db.execSQL("CREATE TABLE event(songId TEXT)")
      db.execSQL("CREATE TABLE playCount(song TEXT)")
      db.execSQL("CREATE TABLE related_song_map(songId TEXT, relatedSongId TEXT)")
      db.execSQL("INSERT INTO song VALUES ('$first',1,'$first'),('$second',0,NULL),('stream',0,NULL)")
      db.execSQL("INSERT INTO playlist_song_map VALUES ('$second')")
      db.execSQL("INSERT INTO event VALUES ('$first')")
      db.execSQL("INSERT INTO playCount VALUES ('$first')")
      db.execSQL("INSERT INTO related_song_map VALUES ('$first','$second')")
    }
    val bytes = ByteArrayOutputStream()
    ZipOutputStream(bytes).use { zip ->
      listOf(first to "A + 100%.mp3", second to "二.mp3").forEach { (id, name) ->
        zip.putNextEntry(ZipEntry("local_audio/${Uri.encode(id)}/$name"))
        zip.write(id.toByteArray())
        zip.closeEntry()
      }
    }
    val audio = LocalAudioRestore(context)
    ZipInputStream(ByteArrayInputStream(bytes.toByteArray())).use { zip ->
      repeat(2) { audio.extract(zip.nextEntry.name, zip) }
    }
    audio.relink(file)
    assertEquals(listOf("A + 100%.mp3", "二.mp3"), provider.names)
    assertEquals(first, provider.files.getValue("2").readText())
    assertEquals(second, provider.files.getValue("1").readText())
    SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
      fun value(sql: String) = db.rawQuery(sql, null).use { check(it.moveToFirst()); it.getString(0) }
      assertEquals(second, value("SELECT id FROM song WHERE liked=1"))
      assertEquals(second, value("SELECT thumbnailUrl FROM song WHERE liked=1"))
      assertEquals(first, value("SELECT songId FROM playlist_song_map"))
      assertEquals(second, value("SELECT songId FROM event"))
      assertEquals(second, value("SELECT song FROM playCount"))
      assertEquals(first, value("SELECT relatedSongId FROM related_song_map"))
      assertEquals("stream", value("SELECT id FROM song WHERE id='stream'"))
    }
  }

  @Test fun invalidNamesAndEmptyAudioCannotReplaceExistingMusic() {
    val provider = provider()
    val audio = LocalAudioRestore(context)
    val prefix = "local_audio/${Uri.encode(first)}/"
    assertTrue(runCatching { audio.extract(prefix + "../lost.mp3", "x".byteInputStream()) }.isFailure)
    assertTrue(provider.names.isEmpty())
    assertTrue(runCatching { audio.extract(prefix + "empty.mp3", "".byteInputStream()) }.isFailure)
    audio.rollback()
    assertTrue(provider.files.isEmpty())
  }
}
