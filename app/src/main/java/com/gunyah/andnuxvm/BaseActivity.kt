package com.gunyah.andnuxvm

import android.app.Activity
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent

/**
 * 全局点击震动反馈（v1.8.4）。
 * 所有 APP 界面统一继承它：任何一次轻点都给一次短震，滑动/长按不震。
 * 事件照常 super 分发，不拦截、不消费，零干扰原有点击逻辑。
 *
 * v3.0.6：额外做两件防误触防护——
 *  1) 拦截宿主机媒体键。系统录屏胶囊（灵动岛）的「暂停/继续/停止」按钮会发出
 *     媒体键（MEDIA_PLAY_PAUSE / MEDIA_STOP 等）；部分 ROM 会把它转成
 *     ENTER/DPAD_CENTER 交给前台 Activity，误触发当前焦点按钮（典型就是主界面
 *     RUNNING 态的「停止」），表现为「点灵动岛暂停，虚拟机跟着停了」。
 *  2) 记录真实触摸 DOWN 时间。[guardedClick] 只允许「紧跟着真实触摸」的点击生效，
 *     杜绝任何非触摸来源（媒体键、焦点导航、悬浮窗合成事件）误触发控制按钮。
 * 虚拟机的键盘输入走自己的 evdev socket 通道，APP 本身不需要宿主机媒体键。
 */
open class BaseActivity : Activity() {
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            lastRealDownMs = SystemClock.elapsedRealtime()
        }
        ClickHaptic.onTouch(this, ev)
        return super.dispatchTouchEvent(ev)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (isHostMediaKey(event.keyCode)) return true   // 吞掉，避免误触发焦点按钮
        return super.dispatchKeyEvent(event)
    }

    /** 控制按钮只认「紧跟着一次真实屏幕触摸」的点击，防媒体键/焦点/悬浮窗误触发。 */
    fun guardedClick(windowMs: Long = 800L, action: () -> Unit) {
        if (SystemClock.elapsedRealtime() - lastRealDownMs > windowMs) return
        action()
    }

    companion object {
        @Volatile private var lastRealDownMs: Long = 0L

        /** 宿主机媒体控制键：录屏灵动岛 / 耳机 / 系统媒体面板都会发这些。 */
        fun isHostMediaKey(code: Int): Boolean = when (code) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_MEDIA_PLAY,
            KeyEvent.KEYCODE_MEDIA_PAUSE,
            KeyEvent.KEYCODE_MEDIA_STOP,
            KeyEvent.KEYCODE_MEDIA_NEXT,
            KeyEvent.KEYCODE_MEDIA_PREVIOUS,
            KeyEvent.KEYCODE_MEDIA_RECORD,
            KeyEvent.KEYCODE_HEADSETHOOK -> true
            else -> false
        }
    }
}
