package com.clickflow.app

import android.content.Context
import android.content.res.Configuration
import androidx.appcompat.app.AppCompatDelegate

/**
 * 全局应用设置（主题、悬浮球缩放、各积木/快照默认初始参数）。
 * 统一持久化到 SharedPreferences("cf_settings")。
 */
object AppPrefs {
    private const val PREF_NAME = "cf_settings"

    const val THEME_FOLLOW = 0
    const val THEME_LIGHT = 1
    const val THEME_DARK = 2

    private const val KEY_THEME = "theme_mode"
    private const val KEY_BAR_SCALE = "bar_scale"

    private const val KEY_TAP_DUR = "def_tap_dur"
    private const val KEY_TAP_JIT = "def_tap_jitter"
    private const val KEY_TAP_BLOCK = "def_tap_blocking"

    private const val KEY_DRAG_DUR = "def_drag_dur"
    private const val KEY_DRAG_JIT = "def_drag_jitter"
    private const val KEY_DRAG_BLOCK = "def_drag_blocking"

    private const val KEY_DELAY_MS = "def_delay_ms"
    private const val KEY_DELAY_JIT = "def_delay_jitter"

    private const val KEY_UNTIL_MAX = "def_until_max_ms"
    private const val KEY_UNTIL_INT = "def_until_interval_ms"

    private const val KEY_WHILE_ROUNDS = "def_while_rounds"
    private const val KEY_WHILE_TIME = "def_while_time_ms"
    private const val KEY_WHILE_INT = "def_while_interval_ms"

    private const val KEY_MULTI_TAP_COUNT = "def_multi_tap_count"
    private const val KEY_MULTI_TAP_INT = "def_multi_tap_interval_ms"

    private const val KEY_SNAP_THRESHOLD = "def_snap_threshold"

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    // ---------------- 外观主题 ----------------

    fun getThemeMode(ctx: Context): Int = sp(ctx).getInt(KEY_THEME, THEME_LIGHT)

    fun setThemeMode(ctx: Context, mode: Int) {
        val m = mode.coerceIn(THEME_FOLLOW, THEME_DARK)
        sp(ctx).edit().putInt(KEY_THEME, m).apply()
        applyTheme(m)
    }

    fun applyTheme(ctx: Context) {
        applyTheme(getThemeMode(ctx))
    }

    private fun applyTheme(mode: Int) {
        val target = when (mode) {
            THEME_FOLLOW -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            THEME_DARK -> AppCompatDelegate.MODE_NIGHT_YES
            else -> AppCompatDelegate.MODE_NIGHT_NO
        }
        AppCompatDelegate.setDefaultNightMode(target)
    }

    /** 判断当前是否处于深色模式（兼容 Service 上下文，如悬浮编辑层弹窗） */
    fun isDark(ctx: Context): Boolean = when (getThemeMode(ctx)) {
        THEME_DARK -> true
        THEME_LIGHT -> false
        else -> (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    }

    // ---------------- 悬浮球大小 ----------------

    fun getBarScale(ctx: Context): Float = sp(ctx).getFloat(KEY_BAR_SCALE, 1.0f).coerceIn(0.75f, 1.40f)

    fun setBarScale(ctx: Context, scale: Float) {
        sp(ctx).edit().putFloat(KEY_BAR_SCALE, scale.coerceIn(0.75f, 1.40f)).apply()
    }

    // ---------------- 组件默认初始参数 ----------------

    data class Defaults(
        val tapDur: Int = 40,
        val tapJitter: Int = 0,
        val tapBlocking: Boolean = true,
        val dragDur: Int = 300,
        val dragJitter: Int = 0,
        val dragBlocking: Boolean = true,
        val delayMs: Int = 500,
        val delayJitter: Int = 0,
        val untilMaxMs: Int = 0,
        val untilIntervalMs: Int = 200,
        val whileMaxRounds: Int = 0,
        val whileMaxTimeMs: Int = 0,
        val whileIntervalMs: Int = 0,
        val multiTapCount: Int = 5,
        val multiTapInterval: Int = 50,
        val snapThreshold: Float = 0.85f
    )

    fun getDefaults(ctx: Context): Defaults {
        val p = sp(ctx)
        return Defaults(
            tapDur = p.getInt(KEY_TAP_DUR, 40).coerceAtLeast(1),
            tapJitter = p.getInt(KEY_TAP_JIT, 0).coerceAtLeast(0),
            tapBlocking = p.getBoolean(KEY_TAP_BLOCK, true),
            dragDur = p.getInt(KEY_DRAG_DUR, 300).coerceAtLeast(1),
            dragJitter = p.getInt(KEY_DRAG_JIT, 0).coerceAtLeast(0),
            dragBlocking = p.getBoolean(KEY_DRAG_BLOCK, true),
            delayMs = p.getInt(KEY_DELAY_MS, 500).coerceAtLeast(0),
            delayJitter = p.getInt(KEY_DELAY_JIT, 0).coerceAtLeast(0),
            untilMaxMs = p.getInt(KEY_UNTIL_MAX, 0).coerceAtLeast(0),
            untilIntervalMs = p.getInt(KEY_UNTIL_INT, 200).coerceAtLeast(1),
            whileMaxRounds = p.getInt(KEY_WHILE_ROUNDS, 0).coerceAtLeast(0),
            whileMaxTimeMs = p.getInt(KEY_WHILE_TIME, 0).coerceAtLeast(0),
            whileIntervalMs = p.getInt(KEY_WHILE_INT, 0).coerceAtLeast(0),
            multiTapCount = p.getInt(KEY_MULTI_TAP_COUNT, 5).coerceAtLeast(1),
            multiTapInterval = p.getInt(KEY_MULTI_TAP_INT, 50).coerceAtLeast(0),
            snapThreshold = p.getFloat(KEY_SNAP_THRESHOLD, 0.85f).coerceIn(0.50f, 1.00f)
        )
    }

    fun saveDefaults(ctx: Context, d: Defaults) {
        sp(ctx).edit()
            .putInt(KEY_TAP_DUR, d.tapDur.coerceAtLeast(1))
            .putInt(KEY_TAP_JIT, d.tapJitter.coerceAtLeast(0))
            .putBoolean(KEY_TAP_BLOCK, d.tapBlocking)
            .putInt(KEY_DRAG_DUR, d.dragDur.coerceAtLeast(1))
            .putInt(KEY_DRAG_JIT, d.dragJitter.coerceAtLeast(0))
            .putBoolean(KEY_DRAG_BLOCK, d.dragBlocking)
            .putInt(KEY_DELAY_MS, d.delayMs.coerceAtLeast(0))
            .putInt(KEY_DELAY_JIT, d.delayJitter.coerceAtLeast(0))
            .putInt(KEY_UNTIL_MAX, d.untilMaxMs.coerceAtLeast(0))
            .putInt(KEY_UNTIL_INT, d.untilIntervalMs.coerceAtLeast(1))
            .putInt(KEY_WHILE_ROUNDS, d.whileMaxRounds.coerceAtLeast(0))
            .putInt(KEY_WHILE_TIME, d.whileMaxTimeMs.coerceAtLeast(0))
            .putInt(KEY_WHILE_INT, d.whileIntervalMs.coerceAtLeast(0))
            .putInt(KEY_MULTI_TAP_COUNT, d.multiTapCount.coerceAtLeast(1))
            .putInt(KEY_MULTI_TAP_INT, d.multiTapInterval.coerceAtLeast(0))
            .putFloat(KEY_SNAP_THRESHOLD, d.snapThreshold.coerceIn(0.50f, 1.00f))
            .apply()
    }

    fun resetDefaults(ctx: Context) {
        saveDefaults(ctx, Defaults())
    }
}
