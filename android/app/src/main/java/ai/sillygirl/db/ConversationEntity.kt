package ai.sillygirl.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "conversations")
data class ConversationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val status: String,   // "running", "completed", "failed", "stopped"
    val createdAt: Long,
    val updatedAt: Long,
    /** Pinned conversations sort above the date groups in the history list. */
    @ColumnInfo(defaultValue = "0")
    val pinned: Boolean = false,
    /** Token/timing accounting as JSON, written by the context inspector. */
    val metricsJson: String? = null
)
