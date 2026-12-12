package io.theficos.ereader.data.local.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "progress",
    foreignKeys = [
        ForeignKey(
            entity = DocumentEntity::class,
            parentColumns = ["id"],
            childColumns = ["documentId"],
            onDelete = ForeignKey.CASCADE,
        )
    ],
    indices = [Index(value = ["documentId", "ownerScope"], unique = true)],
)
data class ProgressEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val documentId: Long,
    @ColumnInfo(defaultValue = "''") val ownerScope: String = "",
    val locator: String,
    val percent: Double,
    val updatedAt: Long,
    val localUpdatedAt: Long,
    val syncedAt: Long,
    val finishedAt: Long? = null,
    // pr-α (Bundle 3) / coordinator §3.10: terminal-state invariant.
    // Mutually exclusive with `finishedAt` on write — `ProgressDao.markAbandoned`
    // clears `finishedAt`, and the sync-pull path drops `abandonedAt` if the
    // server emits both flags on a legacy row (finished wins).
    val abandonedAt: Long? = null,
    // Local only. The document FK and owner scope also govern recovery history.
    val previousLocator: String? = null,
    val previousPercent: Double? = null,
    val previousUntil: Long? = null,
    @ColumnInfo(defaultValue = "0") val userPosition: Boolean = false,
)
