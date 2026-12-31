package app.music.backend.sonari.viewmodels

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import app.music.backend.sonari.utils.isLocalMediaId
import java.io.File
import java.io.InputStream
import java.util.UUID

internal const val LOCAL_AUDIO_PREFIX = "local_audio/"

internal class LocalAudioRestore(private val context: Context) {
  private val created = mutableListOf<Uri>()
  private val ids = linkedMapOf<String, String>()

  fun reuse(original: String, target: Uri) {
    require(original !in ids)
    ids[original] = target.toString()
  }

  fun extract(path: String, input: InputStream, job: kotlinx.coroutines.Job = kotlinx.coroutines.Job()): Uri {
    val relative = path.removePrefix(LOCAL_AUDIO_PREFIX)
    val original = Uri.decode(relative.substringBefore('/'))
    val name = relative.substringAfter('/', "")
    require(original.isLocalMediaId() && original !in ids)
    require(name.isNotBlank() && name != "." && name != ".." &&
      name.none { it == '/' || it == '\\' || it.isISOControl() })
    val target = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      val resolver = context.contentResolver
      val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
      val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
        put(MediaStore.MediaColumns.MIME_TYPE, mime?.takeIf { it.startsWith("audio/") } ?: "audio/mpeg")
        put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/Sonari")
        put(MediaStore.MediaColumns.IS_PENDING, 1)
      }
      val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
      val uri = checkNotNull(resolver.insert(collection, values))
      created.add(uri)
      checkNotNull(resolver.openOutputStream(uri, "w")).use { check(input.transfer(it, MAX_AUDIO, job) > 0) }
      val ready = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
      check(resolver.update(uri, ready, null, null) == 1)
      // LocalSongScanner reads the merged external volume, not external_primary.
      ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, ContentUris.parseId(uri))
    } else {
      val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: context.filesDir, "Sonari")
      check(dir.isDirectory || dir.mkdirs())
      var file = File(dir, name)
      var suffix = 0
      while (!file.createNewFile()) file = File(dir, "${++suffix}_$name")
      val uri = Uri.fromFile(file)
      created.add(uri)
      file.outputStream().use { check(input.transfer(it, MAX_AUDIO, job) > 0) }
      uri
    }
    checkNotNull(context.contentResolver.openFileDescriptor(target, "r")).close()
    ids[original] = target.toString()
    return target
  }

  fun rollback() {
    created.forEach { uri ->
      runCatching {
        if (uri.scheme == "file") File(requireNotNull(uri.path)).delete()
        else context.contentResolver.delete(uri, null, null)
      }
    }
  }

  fun relink(staged: File?) {
    if (ids.isEmpty()) return
    requireNotNull(staged)
    require(staged.isFile)
    SQLiteDatabase.openDatabase(staged.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
      db.rawQuery("PRAGMA journal_mode=DELETE", null).use {
        check(it.moveToFirst() && it.getString(0).equals("delete", ignoreCase = true))
      }
      db.setForeignKeyConstraintsEnabled(false)
      db.beginTransaction()
      try {
        remap(db, ids)
        db.setTransactionSuccessful()
      } finally {
        db.endTransaction()
      }
    }
  }

  companion object {
    private val references = mapOf(
      "song" to listOf("id", "thumbnailUrl"),
      "artist" to listOf("thumbnailUrl"),
      "album" to listOf("thumbnailUrl"),
      "playlist" to listOf("thumbnailUrl"),
      "song_artist_map" to listOf("songId"),
      "song_album_map" to listOf("songId"),
      "playlist_song_map" to listOf("songId"),
      "event" to listOf("songId"),
      "related_song_map" to listOf("songId", "relatedSongId"),
      "playCount" to listOf("song"),
      "format" to listOf("id", "playbackUrl"),
      "lyrics" to listOf("id"),
      "beat_info" to listOf("songId"),
      "set_video_id" to listOf("videoId"),
      "speed_dial_item" to listOf("id", "secondaryId", "thumbnailUrl"),
      "song_play_stats" to listOf("videoId", "artworkUrl"),
    )

    // A newly allocated ID may itself be an old ID in this backup. Never cascade replacements.
    internal fun remap(db: SQLiteDatabase, ids: Map<String, String>) {
      db.execSQL("CREATE TEMP TABLE restore_ids (old TEXT PRIMARY KEY, tmp TEXT UNIQUE, fresh TEXT UNIQUE)")
      val prefix = "restore:${UUID.randomUUID()}:"
      db.compileStatement("INSERT INTO restore_ids VALUES (?, ?, ?)").use { insert ->
        ids.entries.forEachIndexed { index, (old, fresh) ->
          insert.bindString(1, old)
          insert.bindString(2, "$prefix$index")
          insert.bindString(3, fresh)
          insert.executeInsert()
        }
      }
      db.rawQuery("SELECT count(*) FROM song JOIN restore_ids ON song.id = restore_ids.old", null).use {
        check(it.moveToFirst() && it.getInt(0) == ids.size)
      }
      references.forEach { (table, columns) ->
        // Older Room schemas don't have every table or column yet.
        db.rawQuery("PRAGMA table_info(`$table`)", null).use { info ->
          while (info.moveToNext()) {
            val column = info.getString(1)
            if (column !in columns) continue
            fun replace(from: String, to: String) {
              db.execSQL("UPDATE `$table` SET `$column` = " +
                "(SELECT $to FROM restore_ids WHERE $from = `$table`.`$column`) " +
                "WHERE `$column` IN (SELECT $from FROM restore_ids)")
            }
            replace("old", "tmp")
            replace("tmp", "fresh")
          }
        }
      }
      db.execSQL("DROP TABLE restore_ids")
    }
  }
}
