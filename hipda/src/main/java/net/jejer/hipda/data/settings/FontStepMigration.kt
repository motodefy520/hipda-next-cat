package net.jejer.hipda.data.settings

import androidx.datastore.core.DataMigration
import androidx.datastore.preferences.core.Preferences

/**
 * 字号档位表与旧值迁移。
 *
 * 0.6.5 在 18sp/20sp 与 20sp/22sp 之间插入了 19sp、21sp 两档，档位索引由 0..9 扩为 0..11。
 * 直接读取旧索引会让老用户的字号被动变小（如旧 9 → 30sp 变成 24sp），因此首读时把旧索引
 * 按字号等价映射到新索引并写入 schema 标记，之后不再迁移。
 */
internal object FontStepTable {
    /** 旧 10 档：14, 15, 16, 17, 18, 20, 22, 24, 27, 30。 */
    val LEGACY_BASE_SP: List<Float> = listOf(14f, 15f, 16f, 17f, 18f, 20f, 22f, 24f, 27f, 30f)

    /** 新 12 档：14, 15, 16, 17, 18, 19, 20, 21, 22, 24, 27, 30。 */
    val CURRENT_BASE_SP: List<Float> = listOf(14f, 15f, 16f, 17f, 18f, 19f, 20f, 21f, 22f, 24f, 27f, 30f)

    const val SCHEMA_VERSION: Int = 2

    /** 将旧表索引映射到新表中等价字号的索引；越界值按旧表边界夹取。 */
    fun remapLegacyIndex(legacyIndex: Int): Int {
        val clampedLegacy = legacyIndex.coerceIn(0, LEGACY_BASE_SP.lastIndex)
        val sp = LEGACY_BASE_SP[clampedLegacy]
        val mapped = CURRENT_BASE_SP.indexOf(sp)
        return if (mapped >= 0) mapped else clampedLegacy
    }
}

/** 一次性迁移：旧 `font_step` 索引 → 新表索引，并写入 `font_step_schema = 2`。 */
internal class FontStepSchemaMigration : DataMigration<Preferences> {
    override suspend fun shouldMigrate(currentData: Preferences): Boolean =
        currentData[SettingsPreferenceKeys.FONT_STEP_SCHEMA] != FontStepTable.SCHEMA_VERSION

    override suspend fun migrate(currentData: Preferences): Preferences {
        val mutable = currentData.toMutablePreferences()
        val legacy = mutable[SettingsPreferenceKeys.FONT_STEP]
        if (legacy != null) {
            mutable[SettingsPreferenceKeys.FONT_STEP] = FontStepTable.remapLegacyIndex(legacy)
        }
        mutable[SettingsPreferenceKeys.FONT_STEP_SCHEMA] = FontStepTable.SCHEMA_VERSION
        return mutable.toPreferences()
    }

    override suspend fun cleanUp() = Unit
}
