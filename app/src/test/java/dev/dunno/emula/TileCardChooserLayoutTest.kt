package dev.dunno.emula

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.roundToInt

class TileCardChooserLayoutTest {
    private fun dp(value: Int, density: Float): Int = (value * density).roundToInt()

    private fun layout(
        boundsWidth: Int,
        boundsHeight: Int,
        safeLeft: Int,
        safeTop: Int,
        safeRight: Int,
        safeBottom: Int,
        originalWidth: Int,
        originalHeight: Int,
        keyboardVisible: Boolean,
        keyboardBottom: Int,
        density: Float,
    ): TileCardChooser.WindowLayout = TileCardChooser.computeLayout(
        boundsWidth, boundsHeight,
        safeLeft, safeTop, safeRight, safeBottom,
        originalWidth, originalHeight,
        keyboardVisible, keyboardBottom, density,
    )

    @Test
    fun keyboardHiddenKeepsOriginalSizeAndNormalMode() {
        val density = 3.5f
        val result = layout(
            boundsWidth = 1440,
            boundsHeight = 3120,
            safeLeft = 0,
            safeTop = 145,
            safeRight = 0,
            safeBottom = 84,
            originalWidth = dp(520, density),
            originalHeight = dp(600, density),
            keyboardVisible = false,
            keyboardBottom = 1100,
            density = density,
        )
        assertEquals(TileCardChooser.LayoutMode.NORMAL, result.mode())
        assertEquals(dp(520, density), result.width())
        assertEquals(dp(600, density), result.height())
    }

    @Test
    fun floatingOrHardwareKeyboardWithZeroBottomDoesNotShrinkOrSwitchMode() {
        val density = 3.5f
        val result = layout(
            boundsWidth = 3120,
            boundsHeight = 1440,
            safeLeft = 145,
            safeTop = 98,
            safeRight = 84,
            safeBottom = 84,
            originalWidth = dp(520, density),
            originalHeight = dp(380, density),
            keyboardVisible = true,
            keyboardBottom = 0,
            density = density,
        )
        assertEquals(TileCardChooser.LayoutMode.NORMAL, result.mode())
        assertEquals(dp(520, density), result.width())
        assertEquals(dp(380, density), result.height())
    }

    @Test
    fun portraitFewCardsRemainUnchangedWhenKeyboardOpens() {
        val density = 3.5f
        val originalWidth = dp(375, density)
        val originalHeight = dp(310, density)
        val result = layout(
            boundsWidth = 1440,
            boundsHeight = 3120,
            safeLeft = 0,
            safeTop = 145,
            safeRight = 0,
            safeBottom = 84,
            originalWidth = originalWidth,
            originalHeight = originalHeight,
            keyboardVisible = true,
            keyboardBottom = 1100,
            density = density,
        )
        // rawAvailable = 3120 - 145 - 1100 = 1875 px (~536 dp) >= 280 dp.
        assertEquals(TileCardChooser.LayoutMode.NORMAL, result.mode())
        assertEquals(originalWidth, result.width())
        assertEquals(originalHeight, result.height())
    }

    @Test
    fun portraitManyCardsClampHeightAndStayInNormalMode() {
        val density = 3.5f
        val originalWidth = dp(375, density)
        val originalHeight = dp(720, density)
        val result = layout(
            boundsWidth = 1440,
            boundsHeight = 3120,
            safeLeft = 0,
            safeTop = 145,
            safeRight = 0,
            safeBottom = 84,
            originalWidth = originalWidth,
            originalHeight = originalHeight,
            keyboardVisible = true,
            keyboardBottom = 1100,
            density = density,
        )
        val expectedHeight = 3120 - 145 - 1100 - dp(8, density)
        assertEquals(TileCardChooser.LayoutMode.NORMAL, result.mode())
        assertEquals(originalWidth, result.width())
        assertEquals(expectedHeight, result.height())
    }

    @Test
    fun pixelLandscapeWithKeyboardUsesSideBySideStackedAndWidensTo760Dp() {
        val density = 3.5f
        val result = layout(
            boundsWidth = 3120,
            boundsHeight = 1440,
            safeLeft = 145,
            safeTop = 98,
            safeRight = 84,
            safeBottom = 84,
            originalWidth = dp(520, density),
            originalHeight = dp(375, density),
            keyboardVisible = true,
            keyboardBottom = 880,
            density = density,
        )
        // rawAvailable = 1440 - 98 - 880 = 462 px (~132 dp) < 280 dp.
        // available = 462 - dp(4) = 448 px (128 dp) >= 112 dp.
        // safeWidth = 3120 - 145 - 84 = 2891 px (~826 dp); clamped width = min(safeWidth - 24dp, 760dp).
        assertEquals(TileCardChooser.LayoutMode.SIDE_BY_SIDE_STACKED, result.mode())
        assertEquals(dp(760, density), result.width())
        assertEquals(462 - dp(4, density), result.height())
    }

    @Test
    fun compactPhoneLandscapeWithKeyboardUsesSideBySideInline() {
        val density = 2.625f
        val result = layout(
            boundsWidth = 2340,
            boundsHeight = 1080,
            safeLeft = 100,
            safeTop = 64,
            safeRight = 64,
            safeBottom = 48,
            originalWidth = dp(520, density),
            originalHeight = dp(360, density),
            keyboardVisible = true,
            keyboardBottom = 735,
            density = density,
        )
        // rawAvailable = 1080 - 64 - 735 = 281 px (~107 dp) < 280 dp.
        // available = 281 - dp(4) = 270 px (~103 dp) < 112 dp.
        assertEquals(TileCardChooser.LayoutMode.SIDE_BY_SIDE_INLINE, result.mode())
        assertEquals(dp(760, density), result.width())
        assertEquals(281 - dp(4, density), result.height())
    }

    @Test
    fun portraitSplitScreenWithKeyboardUsesCompactStacked() {
        val density = 3.0f
        val originalWidth = dp(360, density)
        val result = layout(
            boundsWidth = 1080,
            boundsHeight = 1200,
            safeLeft = 0,
            safeTop = 90,
            safeRight = 0,
            safeBottom = 60,
            originalWidth = originalWidth,
            originalHeight = dp(400, density),
            keyboardVisible = true,
            keyboardBottom = 600,
            density = density,
        )
        // safeWidth = 1080 px (360 dp) < 500 dp.
        // rawAvailable = 1200 - 90 - 600 = 510 px (170 dp) < 280 dp.
        assertEquals(TileCardChooser.LayoutMode.COMPACT_STACKED, result.mode())
        assertEquals(originalWidth, result.width())
        assertEquals(510 - dp(4, density), result.height())
    }
}
