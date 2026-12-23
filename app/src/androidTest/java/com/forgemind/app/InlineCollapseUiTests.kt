package com.forgemind.app

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.forgemind.app.data.model.UiThemeSettings
import com.forgemind.app.ui.components.CodeSnippetCard
import com.forgemind.app.ui.components.ThinkingAccordion
import com.forgemind.app.ui.screens.settings.POPULAR_UI_THEME_PRESETS
import com.forgemind.app.ui.theme.ForgeColors
import com.forgemind.app.ui.theme.ForgeMindTheme
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.Rule
import org.junit.Test

/** Real shared components, synthetic content only. No chat DB, providers, microphone or owner UI. */
class InlineCollapseUiTests {
    @get:Rule val ui = createComposeRule()
    private lateinit var scroll: LazyListState
    private lateinit var scope: CoroutineScope
    private var pixelsPerDp = 1f
    private val code = (1..150).joinToString("\n") { "val line$it = $it // synthetic QA" }
    private val thoughts = (1..150).joinToString("\n") { "Synthetic reasoning line $it." }

    @Test fun codeInClassicDarkViewport() = checkBlock(false, false, false)
    @Test fun codeInSmallLightWindow() = checkBlock(false, true, true)
    @Test fun thoughtsInClassicLightViewport() = checkBlock(true, false, true)
    @Test fun thoughtsInSmallDarkWindow() = checkBlock(true, true, false)

    private fun checkBlock(thinking: Boolean, windowed: Boolean, light: Boolean) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val preset = POPULAR_UI_THEME_PRESETS.first { it.id == if(light) "github_light" else "github_dark" }
        ui.runOnUiThread {
            ForgeColors.applyTheme(UiThemeSettings(presetId=preset.id, bgDeepHex=preset.bgDeepHex,
                surfaceDarkHex=preset.surfaceDarkHex, surfaceCardHex=preset.surfaceCardHex,
                userBubbleHex=preset.userBubbleHex, aiBubbleHex=preset.aiBubbleHex,
                accentHex=preset.accentHex, borderHex=preset.borderHex))
        }
        ui.setContent {
            ForgeMindTheme {
                scroll = rememberLazyListState()
                scope = rememberCoroutineScope()
                pixelsPerDp = LocalDensity.current.density
                Box(Modifier.fillMaxSize().background(ForgeColors.BgDeep).padding(12.dp)) {
                    LazyColumn(state=scroll,modifier=Modifier.widthIn(max=if(windowed) 260.dp else 440.dp)
                        .height(if(windowed) 320.dp else 560.dp).clip(RoundedCornerShape(20.dp))
                        .background(ForgeColors.SurfaceCard).testTag("collapse-viewport")) {
                        item(key="block") {
                            if(thinking) ThinkingAccordion(thoughts)
                            else CodeSnippetCard("kotlin",code,onCopy={})
                        }
                        // Retain scroll room after collapsing: the original row must be brought back.
                        item {Spacer(Modifier.height(900.dp))}
                    }
                }
            }
        }
        val title = if (thinking) context.getString(R.string.thinking_card_header, thoughts.length) else "kotlin"
        val viewport = ui.onNodeWithTag("collapse-viewport")
        for ((round, offsetDp) in listOf(20, 600, 1200).withIndex()) {
            if (thinking || round > 0) ui.onNodeWithContentDescription(context.getString(R.string.inline_expand_block))
                .performTouchInput { click() }
            ui.runOnIdle { scope.launch { scroll.scrollToItem(0, (offsetDp * pixelsPerDp).toInt()) } }
            ui.waitForIdle()
            val arrow = ui.onNodeWithContentDescription(context.getString(R.string.inline_collapse_block))
            arrow.assertIsDisplayed()
            ui.onNodeWithText(title).assertIsDisplayed()
            val control = arrow.getUnclippedBoundsInRoot()
            val visible = viewport.getUnclippedBoundsInRoot()
            check(control.top >= visible.top && control.bottom <= visible.bottom &&
                control.left >= visible.left && control.right <= visible.right) {
                "Collapse arrow extends past viewport at $offsetDp dp: $control vs $visible"
            }
            if (round == 2) capture("${if(thinking) "thoughts" else "code"}-${if(windowed) "window" else "classic"}-expanded")
            arrow.performTouchInput { click() }
            ui.waitForIdle()
            if (thinking) ui.onNodeWithText(thoughts).assertDoesNotExist()
            else ui.onNodeWithText("val line150", substring = true).assertDoesNotExist()
            ui.onNodeWithContentDescription(context.getString(R.string.inline_expand_block)).assertIsDisplayed()
            ui.onNodeWithText(title).assertIsDisplayed()
            if (round == 2) capture("${if(thinking) "thoughts" else "code"}-${if(windowed) "window" else "classic"}-collapsed")
        }
    }
    private fun capture(name: String) {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val directory=File(context.filesDir,"inline-qa").apply {mkdirs()}
        File(directory,"$name.png").outputStream().use {
            ui.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG,100,it)
        }
    }
}
