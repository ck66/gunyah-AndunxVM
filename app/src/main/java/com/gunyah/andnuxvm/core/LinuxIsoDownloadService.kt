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
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Linux ARM64 ISO 后台下载服务。
 * 前台服务保活 + Android 16 灵动岛进度通知；下载完自动搬到公共 ISO 目录并广播路径。
 *
 * 稳定性修复：
 *  - 每次 START 递增 epoch 并为新任务分配独立的 cancelled；旧任务（哪怕假死）的所有
 *    回调与终态都因 epoch 失效而被丢弃，彻底解决「卡住后换版本没反应」。
 *  - 临时文件名带 epoch，避免同版本重试时多个任务写同一个文件互相踩踏。
 */
class LinuxIsoDownloadService : Service() {

    companion object {
        const val TAG = "LinuxIsoDownloadSvc"
        const val ACTION_START = "com.gunyah.andnuxvm.isodl.START"
        const val ACTION_CANCEL = "com.gunyah.andnuxvm.isodl.CANCEL"
        const val ACTION_STATE = "com.gunyah.andnuxvm.isodl.STATE"
        const val EXTRA_URL = "url"
        const val EXTRA_FILE = "file"
        const val EXTRA_ID = "id"
        const val EXTRA_LABEL = "label"
        const val CHANNEL_ID = "linux_iso_download"
        const val NOTIF_ID = 20240701

        @Volatile var running = false
        @Volatile var phase = ""
        @Volatile var phaseMsg = ""
        @Volatile var percent = 0
        @Volatile var doneBytes = 0L
        @Volatile var totalBytes = 0L
        @Volatile var speedBps = 0f
        @Volatile var etaSec = -1L
        @Volatile var label = ""
        @Volatile var resultPath = ""
        @Volatile var error = ""

        /** 任务代次：每次新 START 递增，旧任务的回调一律作废。 */
        @Volatile var epoch = 0
        /** 当前任务的取消标志（供 cancel() 使用）。 */
        @Volatile private var taskCancel = AtomicBoolean(false)

        fun start(ctx: Context, url: String, fileName: String, id: String, label: String) {
            val i = Intent(ctx, LinuxIsoDownloadService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_URL, url)
                putExtra(EXTRA_FILE, fileName)
                putExtra(EXTRA_ID, id)
                putExtra(EXTRA_LABEL, label)
            }
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }

        fun cancel(ctx: Context) {
            taskCancel.set(true)
            ctx.startService(Intent(ctx, LinuxIsoDownloadService::class.java).apply { action = ACTION_CANCEL })
        }
    }

    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL -> {
                taskCancel.set(true)
                phase = "cancelled"; phaseMsg = "正在取消并清除临时文件…"
                broadcast(); updateNotification()
            }
            ACTION_START -> {
                val url = intent.getStringExtra(EXTRA_URL) ?: return START_NOT_STICKY
                val fileName = intent.getStringExtra(EXTRA_FILE) ?: return START_NOT_STICKY
                val id = intent.getStringExtra(EXTRA_ID) ?: fileName
                val lbl = intent.getStringExtra(EXTRA_LABEL) ?: fileName

                // 无论旧任务是否假死，都强制开启新任务：先取消旧任务 + 作废旧代次。
                taskCancel.set(true)   // 让旧下载引擎的循环尽快退出
                val myEpoch = ++epoch
                val myCancel = AtomicBoolean(false)
                taskCancel = myCancel

                percent = 0; doneBytes = 0; totalBytes = 0; speedBps = 0f; etaSec = -1L
                label = lbl; resultPath = ""; error = ""
                phase = "downloading"; phaseMsg = "正在连接官方服务器…"
                running = true
                acquireWakeLock()
                startForegroundCompat()
                Thread { doDownload(url, fileName, id, myEpoch, myCancel) }
                    .apply { isDaemon = false; name = "linux-iso-download-$myEpoch" }.start()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        runCatching { wakeLock?.release() }
        wakeLock = null
        super.onDestroy()
    }

    /** 判断本任务是否已过期（被新 START 顶掉）。 */
    private fun stale(myEpoch: Int): Boolean = myEpoch != epoch

    private fun doDownload(url: String, fileName: String, id: String, myEpoch: Int, myCancel: AtomicBoolean) {
        try {
            broadcast(); updateNotification()
            if (myCancel.get() || stale(myEpoch)) { finishCancelled(myEpoch); return }

            // 临时文件名带 epoch：同版本重试也不会与旧任务的残留文件互相踩踏
            val tmp = File(GunyahManager.imagesDir(this), "dl_${myEpoch}_$fileName")
            runCatching { tmp.delete(); File(tmp.absolutePath + ".part").delete() }

            phase = "downloading"; phaseMsg = "开始下载（8 线程加速）…"
            broadcast(); updateNotification()

            var lastT = System.currentTimeMillis(); var lastB = 0L
            val file = LinuxIsoDownloader.download(
                uri = url,
                target = tmp,
                threads = 8,
                resumeKey = fileName,
                onProgress = { done, total ->
                    if (!stale(myEpoch) && !myCancel.get()) {
                        doneBytes = done; totalBytes = total
                        val now = System.currentTimeMillis()
                        if (now - lastT >= 600L) {
                            speedBps = (done - lastB) * 1000f / (now - lastT).coerceAtLeast(1L)
                            lastT = now; lastB = done
                            etaSec = if (speedBps > 1000f) ((total - done) / speedBps).toLong() else -1L
                        }
                        percent = if (total > 0) (done * 100 / total).toInt().coerceIn(0, 100) else 0
                        broadcast(); updateNotification()
                    }
                },
                onState = { s ->
                    if (!stale(myEpoch) && !myCancel.get()) {
                        phaseMsg = s; broadcast(); updateNotification()
                    }
                },
                cancelled = myCancel,
            )

            if (stale(myEpoch)) { finishCommon(myEpoch); return }
            if (myCancel.get()) { finishCancelled(myEpoch); return }
            if (file == null || file.length() <= 0) {
                // 失败不清分片：保留断点，点圈圈重试可直接续传
                phase = "failed"; error = "下载不完整或中断"; phaseMsg = "下载失败，点圈圈可续传"
                broadcast(); updateNotification()
                finishCommon(myEpoch); return
            }

            phase = "publishing"; phaseMsg = "正在保存到 AndnuxVM 镜像目录…"
            broadcast(); updateNotification()
            val visible = LinuxIsoDownloader.publishIso(file, fileName)
            // 保存为当前发行版的 ISO 路径 + 全局 ISO 路径
            getSharedPreferences("andnuxvm_vm", Context.MODE_PRIVATE).edit()
                .putString("iso_path", visible)
                .putString("iso_distro", id)
                .apply()

            resultPath = visible
            phase = "done"; percent = 100; error = ""
            phaseMsg = "下载完成，已设为安装光盘"
            broadcast(); updateNotification()
            Log.i(TAG, "ISO 下载完成: $visible")
        } catch (e: Exception) {
            if (stale(myEpoch)) { finishCommon(myEpoch); return }
            Log.w(TAG, "下载异常: ${e.message}", e)
            if (myCancel.get()) { finishCancelled(myEpoch); return }
            phase = "failed"; error = e.message?.take(120) ?: "未知错误"
            phaseMsg = "失败：$error（点圈圈可续传）"
            broadcast(); updateNotification()
        } finally {
            finishCommon(myEpoch)
        }
    }

    private fun finishCancelled(myEpoch: Int) {
        if (stale(myEpoch)) return
        cleanTempFiles()
        phase = "cancelled"; phaseMsg = "已取消并清除下载缓存"
        broadcast(); updateNotification()
        finishCommon(myEpoch)
    }

    private fun finishCommon(myEpoch: Int) {
        if (stale(myEpoch)) return
        running = false
        try { stopForeground(Service.STOP_FOREGROUND_REMOVE) } catch (_: Exception) {}
        stopSelf()
    }

    private fun cleanTempFiles() {
        runCatching {
            GunyahManager.imagesDir(this).listFiles { f -> f.name.startsWith("dl_") }
                ?.forEach { runCatching { it.delete() } }
            // 一并清掉所有 epoch 的分片缓存目录，避免换版本后续错文件
            GunyahManager.imagesDir(this).listFiles { f -> f.isDirectory && f.name.startsWith("_segments_") }
                ?.forEach { d -> runCatching { d.listFiles()?.forEach { runCatching { it.delete() } }; d.delete() } }
        }
    }

    private fun acquireWakeLock() {
        val pm = getSystemService(PowerManager::class.java) ?: return
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "andnuxvm:iso_download")
            .apply { setReferenceCounted(false); acquire(60 * 60 * 1000L) }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val ch = NotificationChannel(CHANNEL_ID, "镜像下载", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Linux ARM64 官方镜像下载进度（灵动岛实时更新）"
        }
        nm.createNotificationChannel(ch)
    }

    private fun piFlag(): Int =
        if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        else PendingIntent.FLAG_UPDATE_CURRENT

    private fun startForegroundCompat() {
        val n = buildNotification()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, n)
        }
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, com.gunyah.andnuxvm.LinuxHomeActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            piFlag(),
        )
        val cancel = PendingIntent.getService(
            this, 1,
            Intent(this, LinuxIsoDownloadService::class.java).apply { action = ACTION_CANCEL },
            piFlag(),
        )
        val title = "下载 Linux ARM64 镜像"
        val text = when (phase) {
            "publishing" -> "正在保存到 AndnuxVM 镜像目录…"
            "done" -> "下载完成 · 已设为安装光盘"
            "cancelled" -> "已取消并清除下载缓存"
            "failed" -> "下载失败：$error"
            else -> "$percent% · $label"
        }
        val b = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle(title)
            .setContentText(text)
            .setSubText(label)
            .setOngoing(phase in setOf("downloading", "publishing"))
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setContentIntent(open)
            .setWhen(System.currentTimeMillis())

        if (phase in setOf("downloading", "publishing")) {
            b.addAction(R.drawable.ic_stat_download, "取消", cancel)
        }

        if (Build.VERSION.SDK_INT >= 36) {
            try {
                val style = Notification.ProgressStyle()
                    .setProgress(percent.coerceIn(0, 100))
                    .setStyledByProgress(true)
                b.setStyle(style)
                b.setShortCriticalText("$percent%")
            } catch (t: Throwable) {
                Log.w(TAG, "ProgressStyle 不可用: ${t.message}")
                b.setProgress(100, percent, false)
            }
            b.addExtras(Bundle().apply {
                putBoolean("android.requestPromotedOngoing", true)
                putCharSequence("android.shortCriticalText", "$percent%")
            })
        } else {
            b.setProgress(100, percent, false)
        }
        return b.build()
    }

    private fun updateNotification() {
        try {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            nm.notify(NOTIF_ID, buildNotification())
        } catch (e: Exception) {
            Log.w(TAG, "更新通知失败: ${e.message}")
        }
    }

    private fun broadcast() {
        val p = phase
        val i = Intent(ACTION_STATE).setPackage(packageName).apply {
            putExtra("phase", p)
            putExtra("label", label)
            putExtra("phaseMsg", phaseMsg)
            putExtra("percent", percent)
            putExtra("done", doneBytes)
            putExtra("total", totalBytes)
            putExtra("speed", speedBps)
            putExtra("eta", etaSec)
            putExtra("path", resultPath)
            putExtra("error", error)
        }
        sendBroadcast(i)
    }
}
