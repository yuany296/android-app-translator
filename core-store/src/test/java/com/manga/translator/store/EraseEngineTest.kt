package com.manga.translator.store

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 擦字引擎三档纯逻辑单测（2026-11-20）。
 *
 * 重点在两件事：
 * 1. **旧布尔到新档位的映射**（`browser_inpaint_clean` true→OPENCV / false→FAST）——
 *    这段迁移在 `SettingsRepository` 里依赖 SharedPreferences 跑不了 JVM 单测，
 *    所以把它等价的判定放在枚举这里测：默认档 = OPENCV，未知/空 id 回退默认。
 * 2. **两个派生属性**（要不要清理图 / 要不要模型）不能写反，它们直接决定擦字走哪条路径。
 */
class EraseEngineTest {

    @Test
    fun defaultIsOpencvSoOldUsersSeeNoChange() {
        // 旧默认是 browser_inpaint_clean = true，等价「精细擦字」。
        assertEquals(EraseEngine.OPENCV, EraseEngine.DEFAULT)
        assertEquals(EraseEngine.OPENCV, EraseEngine.fromId(null))
        assertEquals(EraseEngine.OPENCV, EraseEngine.fromId(""))
        assertEquals(EraseEngine.OPENCV, EraseEngine.fromId("   "))
        assertEquals(EraseEngine.OPENCV, EraseEngine.fromId("bogus"))
    }

    @Test
    fun fromIdIsCaseInsensitiveAndTrimmed() {
        assertEquals(EraseEngine.FAST, EraseEngine.fromId(" FAST "))
        assertEquals(EraseEngine.OPENCV, EraseEngine.fromId("OpenCV"))
        // AOT 已撤下（2026-11-20 实测不可用）：老设置读到它的 id 必须静默回落默认档，
        // 否则界面会显示一个下拉里根本没有的选项。
        assertEquals(EraseEngine.OPENCV, EraseEngine.fromId("AOT"))
    }

    @Test
    fun dropdownOnlyShowsSelectableTiers() {
        assertEquals(
            listOf(EraseEngine.FAST, EraseEngine.OPENCV),
            EraseEngine.selectableEntries()
        )
        assertTrue("AOT 必须保留在枚举里（老设置要能解析出来）", EraseEngine.entries.contains(EraseEngine.AOT))
        assertFalse(EraseEngine.AOT.selectable)
    }

    @Test
    fun cleanedImageIsNeededByEveryTierExceptFast() {
        assertFalse(EraseEngine.FAST.needsCleanedImage)
        assertTrue(EraseEngine.OPENCV.needsCleanedImage)
        // AOT 档也要：旁白/无框文字没有逐行框，模型无处下手，只能靠整页清理图做底纹。
        assertTrue(EraseEngine.AOT.needsCleanedImage)
    }

    @Test
    fun onlyAotTierRunsTheModel() {
        assertFalse(EraseEngine.FAST.usesModel)
        assertFalse(EraseEngine.OPENCV.usesModel)
        assertTrue(EraseEngine.AOT.usesModel)
    }

    @Test
    fun idsAreStableBecauseTheyArePersisted() {
        // id 会落进 EncryptedSharedPreferences，改名等于让所有老用户设置失效。
        assertEquals(listOf("fast", "opencv", "aot"), EraseEngine.entries.map { it.id })
    }

    @Test
    fun labelsAndHintsAreNonEmptyForTheDropdown() {
        EraseEngine.selectableEntries().forEach { engine ->
            assertTrue(engine.label.isNotBlank())
            assertTrue(engine.hint.isNotBlank())
        }
    }
}
