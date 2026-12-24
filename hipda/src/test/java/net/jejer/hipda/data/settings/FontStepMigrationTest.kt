package net.jejer.hipda.data.settings

import androidx.datastore.preferences.core.mutablePreferencesOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 字号档位扩容（新增 19sp/21sp）后的旧值迁移测试：
 * 旧 10 档索引必须继续对应原来的字号，不能因为插档而让老用户字号变小。
 */
class FontStepMigrationTest {

    @Test
    fun legacyIndexesKeepSameFontSizeAfterInserting19And21() {
        // 旧表索引 -> 新表等价索引：14..18 不变，20->6，22->8，24->9，27->10，30->11
        val expected = mapOf(0 to 0, 1 to 1, 2 to 2, 3 to 3, 4 to 4, 5 to 6, 6 to 8, 7 to 9, 8 to 10, 9 to 11)
        assertEquals(10, FontStepTable.LEGACY_BASE_SP.size)
        assertEquals(12, FontStepTable.CURRENT_BASE_SP.size)
        for ((legacy, newIndex) in expected) {
            val remapped = FontStepTable.remapLegacyIndex(legacy)
            assertEquals("旧索引 $legacy 应映射到新索引 $newIndex", newIndex, remapped)
            assertEquals(
                "旧索引 $legacy 迁移后字号应保持不变",
                FontStepTable.LEGACY_BASE_SP[legacy],
                FontStepTable.CURRENT_BASE_SP[remapped],
                0.001f,
            )
        }
        // 新增档位：19sp 在索引 5，21sp 在索引 7
        assertEquals(19f, FontStepTable.CURRENT_BASE_SP[5], 0.001f)
        assertEquals(21f, FontStepTable.CURRENT_BASE_SP[7], 0.001f)
        assertEquals(20f, FontStepTable.CURRENT_BASE_SP[6], 0.001f)
        assertEquals(22f, FontStepTable.CURRENT_BASE_SP[8], 0.001f)
    }

    @Test
    fun outOfRangeLegacyIndexesAreClampedToTableBounds() {
        assertEquals(0, FontStepTable.remapLegacyIndex(-5))
        assertEquals(11, FontStepTable.remapLegacyIndex(42))
        assertEquals(11, FontStepTable.remapLegacyIndex(9))
    }

    @Test
    fun migrationRemapsLegacyFontStepOnceAndIsIdempotent() = runBlocking {
        val migration = FontStepSchemaMigration()
        val legacyKey = SettingsPreferenceKeys.FONT_STEP
        val schemaKey = SettingsPreferenceKeys.FONT_STEP_SCHEMA

        // 旧数据：没有 schema 标记，font_step=9（旧 30sp）
        val legacyPrefs = mutablePreferencesOf(legacyKey to 9)
        assertTrue(migration.shouldMigrate(legacyPrefs))

        val migrated = migration.migrate(legacyPrefs)
        assertEquals(11, migrated[legacyKey])
        assertEquals(FontStepTable.SCHEMA_VERSION, migrated[schemaKey])
        assertFalse("迁移完成后不应再次触发", migration.shouldMigrate(migrated))

        // 再次迁移保持稳定
        val again = migration.migrate(migrated)
        assertEquals(11, again[legacyKey])
        assertEquals(FontStepTable.SCHEMA_VERSION, again[schemaKey])

        // 全新安装没有旧值：只写 schema，不伪造 font_step
        val fresh = mutablePreferencesOf()
        assertTrue(migration.shouldMigrate(fresh))
        val freshMigrated = migration.migrate(fresh)
        assertNull(freshMigrated[legacyKey])
        assertFalse(migration.shouldMigrate(freshMigrated))
    }
}
