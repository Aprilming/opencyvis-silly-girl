package ai.sillygirl.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * An installed skill: a folder containing a `SKILL.md` plus optional scripts/assets.
 *
 * The primary key is the slugified skill name and is also the on-disk folder name.
 * Files live in `filesDir/sillygirl-global/skills/<id>/`, which the Linux sandbox
 * sees as `/var/sillygirl/skills/<id>/`.
 */
@Entity(
    tableName = "skills",
    indices = [Index(value = ["name"])]
)
data class SkillEntity(
    @PrimaryKey val id: String,
    val name: String,
    val description: String = "",
    val version: String = "1.0.0",
    /** Where the skill came from: user / github / minis / skillhub / bundled. */
    val source: String = SOURCE_USER,
    /** URL the skill was imported from, when applicable. */
    val sourceUrl: String? = null,
    val enabled: Boolean = true,
    val useCount: Int = 0,
    /** Wall-clock time of the last `load_skill` call; null if never used. */
    val lastUsedAt: Long? = null,
    val createdAt: Long,
    val updatedAt: Long
) {
    companion object {
        const val SOURCE_USER = "user"
        const val SOURCE_GITHUB = "github"
        const val SOURCE_MINIS = "minis"
        const val SOURCE_SKILLHUB = "skillhub"
        const val SOURCE_BUNDLED = "bundled"
    }
}
