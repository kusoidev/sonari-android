package app.music.backend.sonari.db.entities

import androidx.compose.runtime.Immutable
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * A song the user deleted, kept so its row is never written back.
 *
 * This lives in the database, written in the same transaction as the delete, so it cannot be lost
 * by the app being killed halfway or by anything that happens in memory. Every insert of a song
 * row checks it, which is what makes a delete permanent rather than something a browse, a sync or
 * a download repair can undo.
 */
@Immutable
@Entity(tableName = "deleted_song")
data class DeletedSongEntity(
  @PrimaryKey val songId: String,
  val deletedAtMillis: Long,
)
