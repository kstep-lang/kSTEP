package dev.kstep.desktop.ui

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.floats.plusOrMinus
import io.kotest.matchers.floats.shouldBeGreaterThanOrEqual
import io.kotest.matchers.floats.shouldBeLessThan
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.seconds

/** Secondary text is measured, not estimated (ADR-0189 D3, WCAG 2.2 1.4.3: 4.5:1 for text below 18 pt). */
class SecondaryTextContrastTest :
    StringSpec({
        val limit = 30.seconds
        val required = 4.5f

        // The surfaces text is drawn on: window, panels, dialogs and the find bar. surfaceVariant (chips, outlines)
        // is not used by any desktop source, so it is not a text surface.
        fun surfaces(dark: Boolean): Map<String, Color> {
            val scheme = if (dark) darkColorScheme() else lightColorScheme()
            return mapOf(
                "background" to scheme.background,
                "surface" to scheme.surface,
                "surfaceContainer" to scheme.surfaceContainer,
                "surfaceContainerHigh" to scheme.surfaceContainerHigh,
                "surfaceContainerHighest" to scheme.surfaceContainerHighest,
                "findBar" to (if (dark) EditorColors.DARK.bar else EditorColors.LIGHT.bar),
            )
        }

        "the contrast function reproduces the WCAG reference values".config(timeout = limit) {
            Wcag.contrast(Color.Black, Color.White) shouldBe (21f plusOrMinus 0.01f)
            Wcag.contrast(Color.White, Color.White) shouldBe (1f plusOrMinus 0.001f)
            // #767676 on white is the documented smallest grey that passes (4.54:1)
            Wcag.contrast(Color(0xFF767676), Color.White) shouldBe (4.54f plusOrMinus 0.02f)
        }

        "secondary text reaches 4.5:1 on every light surface".config(timeout = limit) {
            surfaces(dark = false).forEach { (name, surface) ->
                withClue("light $name") {
                    Wcag.contrast(secondaryText(dark = false), surface) shouldBeGreaterThanOrEqual required
                }
            }
        }

        "secondary text reaches 4.5:1 on every dark surface".config(timeout = limit) {
            surfaces(dark = true).forEach { (name, surface) ->
                withClue("dark $name") {
                    Wcag.contrast(secondaryText(dark = true), surface) shouldBeGreaterThanOrEqual required
                }
            }
        }

        "comments and the gutter of the editor reach 4.5:1 on the editor background".config(timeout = limit) {
            val lightBackground = lightColorScheme().surface
            val darkBackground = darkColorScheme().surface
            Wcag.contrast(EditorColors.LIGHT.gutter, lightBackground) shouldBeGreaterThanOrEqual required
            Wcag.contrast(EditorColors.DARK.gutter, darkBackground) shouldBeGreaterThanOrEqual required
            Wcag.contrast(secondaryText(false), lightBackground) shouldBeGreaterThanOrEqual required
        }

        "the former grey stays measured as failing, so the reason for the change is on record".config(timeout = limit) {
            val old = Color(0xFF8A8A8A)
            Wcag.contrast(old, darkColorScheme().surfaceContainerHighest) shouldBeLessThan required
            Wcag.contrast(old, lightColorScheme().surface) shouldBeLessThan required
        }
    })
