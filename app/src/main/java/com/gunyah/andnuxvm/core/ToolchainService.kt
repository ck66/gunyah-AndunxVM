package com.gunyah.andnuxvm.core

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import com.gunyah.andnuxvm.R

/**
 * 工具链 + 内核模块后台下载服务。
 * 开机/冷启动检测到工具链不完整时自动启动：前台保活 + Android 16 灵动岛进度通知，
 * 下载解压完成后自动加载内核模块，并广播状态给主界面。解决此前「静默下载看不到进度、
 * 用户以为没下载」的问题。
 */
class ToolchainService : Service() {

    companion object {
        const val TAG = "ToolchainSvc"
        const val ACTION_START = "com.gunyah.andnuxvm.toolchain.START"
        const val ACTION_STATE = "com.gunyah.andnuxvm.toolchain.STATE"
        const val CHANNEL_ID = "linux_toolchain"
        const val NOTIF_ID = 20240703
        /** v3.0.7：工具链已就绪、只缺大页模块时置 true，跳过重复下载工具链，直接装模块。 */
        const val EXTRA_SKIP_TOOLCHAIN = "skip_toolchain"

        @Volatile var running = false
        @Volatile var percent = 0
        @Volatile var msg = ""
        @Volatile var ok = false
        @Volatile var needReboot = false   // 首次装模块(/data/adb/modules，Magisk/KernelSU/APatch 通用) → 需重启；已存在 → 免重启

        /**
         * v3.0.7：工具链不完整 **或** 大页池模块未装到 /data/adb/modules 时，启动带通知的补齐流程。
         * 旧版只看工具链，导致「工具链齐了但大页模块从没装过」——界面提示重启，重启后模块依然不在。
         */
        fun startIfNeeded(ctx: Context) {
            if (running) return
            val toolOk = runCatching { GunyahManager.checkToolchain(ctx).ok }.getOrDefault(false)
            val moduleOk = runCatching { GunyahManager.hpModuleInstalled() }.getOrDefault(false)
            if (toolOk && moduleOk) {
                // 全部就绪：仅静默补加载内核模块
                Thread { runCatching { GunyahManager.autoLoadModules(ctx) } }.start()
                return
            }
            val i = Intent(ctx, ToolchainService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_SKIP_TOOLCHAIN, toolOk)
            }
            try {
                if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
            } catch (t: Throwable) {
                // 后台启动前台服务受限时回退静默下载，保证仍能补齐
                Log.w(TAG, "前台启动受限，回退静默下载: ${t.message}")
                Thread {
                    runCatching { GunyahManager.ensureToolchain(ctx) }
                    if (!runCatching { GunyahManager.hpModuleInstalled() }.getOrDefault(false)) {
                        runCatching {
                            GunyahManager.installHpModule(ctx, onState = {}, onProgress = { _, _ -> })
                        }
                    }
                }.start()
            }
        }
    }

    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action != ACTION_START || running) return START_NOT_STICKY
        running = true; percent = 0; ok = false; msg = "正在准备下载工具链…"
        acquireWakeLock()
        startForegroundCompat()
        val skipToolchain = intent.getBooleanExtra(EXTRA_SKIP_TOOLCHAIN, false)
        Thread { doDownload(skipToolchain) }.apply { isDaemon = false; name = "toolchain-dl" }.start()
        return START_NOT_STICKY
    }

    private fun doDownload(skipToolchain: Boolean) {
        // v3.0.7：工具链已齐、只缺大页模块时不重复下载工具链，直接走模块安装。
        try {
            broadcast(); updateNotification()
            var success = true
            var result = ""
            if (skipToolchain) {
                msg = "工具链已就绪，正在安装大页池内核模块…"
            } else {
                val r = GunyahManager.downloadAndExtract(
                    this,
                    onProgress = { done, total ->
                        if (total > 0) percent = (done * 100 / total).toInt().coerceIn(0, 100)
                        msg = if (total > 0) "$percent% · ${done / 1024 / 1024}/${total / 1024 / 1024}MB"
                              else "已下载 ${done / 1024 / 1024}MB"
                        broadcast(); updateNotification()
                    },
                    onState = { s ->
                        msg = s
                        broadcast(); updateNotification()
                    },
                )
                success = r.first; result = r.second
            }
            ok = success
            if (success) {
                percent = 100; msg = "工具链就绪，正在加载内核模块…"
                broadcast(); updateNotification()
                val loaded = runCatching { GunyahManager.autoLoadModules(this) }.getOrDefault(emptyList())
                Log.i(TAG, "模块加载: ${loaded.joinToString()}")

                // ★ v3.0.7 核心修复：工具链就绪后**真正安装**大页池模块到 /data/adb/modules。
                // 旧版只调用 hpModuleInstalled() 判断「在不在」，不在就提示重启，
                // 但从未调用 installHpModule() → 重启后模块依然不在，用户以为装好了。
                val moduleAbsentBefore = !runCatching { GunyahManager.hpModuleInstalled() }.getOrDefault(false)
                if (moduleAbsentBefore) {
                    msg = "正在安装大页池内核模块到 /data/adb/modules…"
                    broadcast(); updateNotification()
                    val (modOk, modMsg) = GunyahManager.installHpModule(
                        this,
                        onState = { s ->
                            msg = s
                            broadcast(); updateNotification()
                        },
                        onProgress = { done, total ->
                            msg = if (total > 0)
                                "大页模块 ${done / 1024 / 1024}/${total / 1024 / 1024}MB"
                            else "大页模块 已下载 ${done / 1024 / 1024}MB"
                            broadcast(); updateNotification()
                        },
                    )
                    Log.i(TAG, "大页池模块安装: ok=$modOk msg=$modMsg")
                    if (!modOk) {
                        msg = "工具链已就绪；大页模块安装失败：$modMsg"
                        broadcast(); updateNotification()
                    }
                }
                // 只有「本次确实新装成功」才提示重启；模块本来就在、或安装失败都不误导。
                val moduleAbsentAfter = !runCatching { GunyahManager.hpModuleInstalled() }.getOrDefault(false)
                needReboot = moduleAbsentBefore && !moduleAbsentAfter
                msg = if (needReboot) "大页池模块已装到 /data/adb/modules，需重启手机生效"
                      else "工具链与内核模块已就绪"
                broadcast(); updateNotification()
                runCatching {
                    getSharedPreferences("andnuxvm_vm", Context.MODE_PRIVATE)
                        .edit().putBoolean("need_reboot_after_module", needReboot).apply()
                }
            } else {
                msg = "工具链下载失败：$result"
            }
        } catch (t: Throwable) {
            ok = false; msg = "工具链下载异常：${t.message}"
        } finally {
            // ★关键：先置 running=false，再广播一次终态。
            //   旧逻辑在 running=true 时就广播完成消息，主界面只走"下载中"分支显示100%，
            //   且 finally 置 false 后没有再广播 → 圈永远卡在100%不切"需重启"。
            running = false
            broadcast(); updateNotification()
            runCatching { wakeLock?.release() }
            wakeLock = null
            Thread {
                try { Thread.sleep(3500) } catch (_: InterruptedException) {}
                stopSelf()
            }.start()
        }
    }

    private fun acquireWakeLock() {
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "andnuxvm:toolchain").apply {
            setReferenceCounted(false)
            acquire(30 * 60 * 1000L)
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "工具链下载", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "工具链与内核模块自动下载进度（灵动岛实时更新）"
            }
        )
    }

    private fun piFlag(): Int =
        if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        else PendingIntent.FLAG_UPDATE_CURRENT

    private fun startForegroundCompat() {
        val n = buildNotification()
        if (Build.VERSION.SDK_INT >= 29)
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(NOTIF_ID, n)
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, com.gunyah.andnuxvm.LinuxHomeActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            piFlag(),
        )
        val done = ok || (!running && msg.contains("已就绪"))
        val title = if (done) "工具链已就绪" else "正在下载工具链与内核模块"
        val text = if (done) "核心组件齐全，可启动虚拟机" else msg
        val b = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(running)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setContentIntent(open)
            .setWhen(System.currentTimeMillis())

        if (running) {
            if (Build.VERSION.SDK_INT >= 36) {
                try {
                    b.setStyle(
                        Notification.ProgressStyle()
                            .setProgress(percent.coerceIn(0, 100))
                            .setStyledByProgress(true)
                    )
                    b.setShortCriticalText("$percent%")
                } catch (t: Throwable) {
                    b.setProgress(100, percent, false)
                }
                b.addExtras(Bundle().apply {
                    putBoolean("android.requestPromotedOngoing", true)
                    putCharSequence("android.shortCriticalText", "$percent%")
                })
            } else {
                b.setProgress(100, percent, false)
            }
        }
        return b.build()
    }

    private fun updateNotification() {
        try {
            getSystemService(NotificationManager::class.java)?.notify(NOTIF_ID, buildNotification())
        } catch (e: Exception) {
            Log.w(TAG, "更新通知失败: ${e.message}")
        }
    }

    private fun broadcast() {
        val i = Intent(ACTION_STATE).setPackage(packageName).apply {
            putExtra("percent", percent)
            putExtra("msg", msg)
            putExtra("ok", ok)
            putExtra("running", running)
            putExtra("need_reboot", needReboot)
        }
        sendBroadcast(i)
    }
}
