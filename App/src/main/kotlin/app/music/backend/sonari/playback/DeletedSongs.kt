package app.music.backend.sonari.playback

import app.music.backend.sonari.db.MusicDatabase
import kotlinx.coroutines.runBlocking

/**
 * Lifts the mark a delete leaves, for the user putting a song back on purpose.
 *
 * Deleting a song writes a row in the `deleted_song` table in the same transaction that takes the
 * song out, and every write of a song row checks it, so a delete holds until it is lifted here.
 * Only adding the song to the library or downloading it by hand does that.
 */
object DeletedSongs {
  /** For a caller that cannot suspend, such as a menu's click handler. */
  fun clearBlocking(database: MusicDatabase, songId: String) {
    runBlocking { database.withTransaction { unmarkSongDeleted(songId) } }
  }
}
