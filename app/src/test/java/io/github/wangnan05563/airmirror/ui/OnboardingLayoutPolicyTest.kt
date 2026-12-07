package io.github.wangnan05563.airmirror.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** T08593：横屏/矮视口下向导的版面预算，保证底部按钮始终可达。 */
class OnboardingLayoutPolicyTest {

    @Test
    fun wideScreensKeepOriginalSideMargin() {
        assertEquals(48, OnboardingLayoutPolicy.sideMarginDp(960))
        assertEquals(48, OnboardingLayoutPolicy.sideMarginDp(380))
    }

    @Test
    fun narrowPhonesTightenTo24dp() {
        assertEquals(24, OnboardingLayoutPolicy.sideMarginDp(360))
        assertEquals(24, OnboardingLayoutPolicy.sideMarginDp(379))
    }

    @Test
    fun landscapeAndShortViewportsUseCompactVerticalPadding() {
        // 手机横屏 853x384dp
        assertEquals(16, OnboardingLayoutPolicy.cardPaddingVDp(853, 384))
        // 平板横屏 1280x800dp 也不该再吃 28dp
        assertEquals(16, OnboardingLayoutPolicy.cardPaddingVDp(1280, 800))
        // 竖屏保持原值，不破坏既有观感
        assertEquals(28, OnboardingLayoutPolicy.cardPaddingVDp(384, 853))
    }

    @Test
    fun skipReserveLeavesRoomForTheTopRightButton() {
        // 48dp 触控区 + 20dp 外边距 + 8dp 间隔
        assertTrue(OnboardingLayoutPolicy.SKIP_RESERVE_DP >= OnboardingLayoutPolicy.TOUCH_TARGET_DP + 20)
    }

    @Test
    fun shortViewportBottomPaddingIsNonZero() {
        assertTrue(OnboardingLayoutPolicy.scrollBottomDp(false) > 0)
        assertTrue(OnboardingLayoutPolicy.scrollBottomDp(true) >= OnboardingLayoutPolicy.scrollBottomDp(false))
    }

    @Test
    fun scrollOnlyWhenContentExceedsViewport() {
        assertTrue(OnboardingLayoutPolicy.needsScroll(600, 360))
        assertFalse(OnboardingLayoutPolicy.needsScroll(360, 360))
        assertFalse(OnboardingLayoutPolicy.needsScroll(300, 360))
    }
}
