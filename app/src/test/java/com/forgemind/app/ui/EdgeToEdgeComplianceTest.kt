package com.forgemind.app.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Guards Android 15/16 edge-to-edge compliance, modern display cutout APIs,
 * and 16 KB uncompressed native library packaging against regressions.
 */
class EdgeToEdgeComplianceTest {

    private fun appDir(): File {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        return when {
            File(cwd, "src/main/res/values/themes.xml").isFile -> cwd
            File(cwd, "app/src/main/res/values/themes.xml").isFile -> File(cwd, "app")
            else -> error("Could not locate app module directory from ${cwd.absolutePath}")
        }
    }

    @Test
    fun themesXmlHasNoDeprecatedEdgeToEdgeBarColorAttributes() {
        val themes = File(appDir(), "src/main/res/values/themes.xml").readText()
        val forbidden = listOf(
            "android:statusBarColor",
            "android:navigationBarColor",
            "android:navigationBarDividerColor",
            "windowOptOutEdgeToEdgeEnforcement"
        )
        forbidden.forEach { attr ->
            assertFalse("themes.xml must not use deprecated $attr", themes.contains(attr))
        }
    }

    @Test
    fun mainSourcesHaveNoDeprecatedEdgeToEdgeOrCutoutApis() {
        val srcMain = File(appDir(), "src/main/java")
        val forbidden = listOf(
            "LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES",
            "SYSTEM_UI_FLAG_",
            ".statusBarColor =",
            ".navigationBarColor =",
            ".navigationBarDividerColor ="
        )
        val violations = mutableListOf<String>()
        srcMain.walkTopDown()
            .filter { it.isFile && (it.extension == "kt" || it.extension == "java") }
            .forEach { file ->
                val text = file.readText()
                forbidden.forEach { token ->
                    if (text.contains(token)) {
                        violations += "${file.relativeTo(srcMain)}: contains $token"
                    }
                }
            }
        assertTrue("Deprecated edge-to-edge/cutout APIs found:\n${violations.joinToString("\n")}", violations.isEmpty())
    }

    @Test
    fun allComposeActivitiesCallEnableEdgeToEdge() {
        val srcMain = File(appDir(), "src/main/java/com/forgemind/app")
        val activities = listOf(
            "MainActivity.kt",
            "edge/EdgeWorkspaceActivity.kt",
            "ui/recovery/StorageRecoveryActivity.kt"
        )
        activities.forEach { rel ->
            val text = File(srcMain, rel).readText()
            assertTrue("$rel must call enableEdgeToEdge(...)", text.contains("enableEdgeToEdge("))
        }
    }

    @Test
    fun buildGradleExplicitlyDisablesLegacyJniPackagingFor16KbAlignment() {
        val buildGradle = File(appDir(), "build.gradle.kts").readText()
        assertTrue(
            "app/build.gradle.kts should explicitly lock useLegacyPackaging = false for 16 KB alignment",
            buildGradle.contains("useLegacyPackaging = false")
        )
    }
}
