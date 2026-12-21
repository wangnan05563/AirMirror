package io.github.wangnan05563.airmirror.ui

import android.media.AudioManager
import android.media.ToneGenerator
import android.view.HapticFeedbackConstants
import android.view.View

/**
 * 控制浮层按钮的统一按压反馈：轻震 + 按键音，两个开关各自独立。
 *
 * 2026-12-22 用户要求：快捷操作面板、底部工具栏、鼠标条等按钮提供「震动反馈 / 音效反馈」开关，
 * 设置项落在 Remote Control Sheet，开关状态由 ReceiverActivity 同步到浮层。
 * 默认两者全开；任一动作失败只静默跳过，不能因为设备没有震动马达或音频不可用而影响点击。
 */
class ButtonFeedback(
    @Volatile var hapticEnabled: Boolean = true,
    @Volatile var soundEnabled: Boolean = true,
    private val hapticAction: (View) -> Unit = {
        it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
    },
    private val soundAction: (View) -> Unit = { ButtonClickSound.play() },
) {
    fun onPress(view: View) {
        if (hapticEnabled) runCatching { hapticAction(view) }
        if (soundEnabled) runCatching { soundAction(view) }
    }
}

/** 应用内按键音：不走系统 Touch sounds，避免系统静音触控音时开关看似失效。 */
private object ButtonClickSound {
    private var tone: ToneGenerator? = null

    @Synchronized
    fun play() {
        val generator = tone ?: runCatching {
            ToneGenerator(AudioManager.STREAM_SYSTEM, 30)
        }.getOrNull()?.also { tone = it } ?: return
        generator.startTone(ToneGenerator.TONE_PROP_BEEP, 16)
    }
}