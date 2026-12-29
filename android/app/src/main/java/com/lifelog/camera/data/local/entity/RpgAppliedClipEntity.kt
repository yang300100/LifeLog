package com.lifelog.camera.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

/** Durable per-clip RPG application ledger; separate from diary analysis. */
@Entity(tableName = "rpg_applied_clips")
data class RpgAppliedClipEntity(@PrimaryKey val clipId: Long)
