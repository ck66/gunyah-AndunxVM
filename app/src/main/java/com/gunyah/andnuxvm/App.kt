package com.gunyah.andnuxvm

import android.app.Application
import android.util.Log
import com.gunyah.andnuxvm.core.GunyahManager
import com.gunyah.andnuxvm.core.ToolchainService

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        // 手机重启后内核模块是空的（Android 没有 init.d，gunyah-host-share 不会自己回来），
        // 冷启动时静默补一次；已加载的会跳过，重复调用无副作用。
        Thread {
            runCatching { Thread.sleep(1500) }
            // 工具链不完整时启动带灵动岛通知的前台服务下载（可见进度），已就绪则仅静默加载模块。
            // 这样用户能直观看到「正在自动下载工具链与内核模块」，不再以为是静默卡住。
            ToolchainService.startIfNeeded(this)
        }.start()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                java.io.File(filesDir, "crash.log").writeText(
                    "time: ${java.util.Date()}\nthread: ${thread.name}\n\n${throwable.stackTraceToString()}"
                )
            }
            previous?.uncaughtException(thread, throwable)
        }
    }
}
