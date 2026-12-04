package com.gunyah.andnuxvm.core

import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * 通用 ARM64 Linux ISO 下载引擎。
 *
 * 与 Win11IsoDownloader 的区别：Linux 发行版官方直链是静态的，无需握手/签发，
 * 所以这里只保留「多线程 Range 分片 + 断点续传 + 合并校验」这段已验证的核心。
 * 每个发行版用 resumeKey=文件名 区分分片缓存，换源不会续错文件。
 *
 * 稳定性修复：
 *  - 进度按「分片文件真实长度之和」统计，重试/续传绝不回退（旧的增量 done 会卡在低百分比）。
 *  - 全局无进展看门狗：任一分片长时间无字节推进就断开全部连接强制重连，不再无限假死。
 *  - 严格校验 206 / Content-Range，服务器不支持 Range 时自动退化为单线程整文件下载。
 */
object LinuxIsoDownloader {
    private const val TAG = "LinuxIsoDownloader"
    private const val UA = "Mozilla/5.0 (Linux; Android 14; aarch64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/122.0.0.0 Mobile Safari/537.36"
    private const val STALL_MS = 45_000L          // 全局无进展阈值
    private const val READ_TIMEOUT = 25_000       // 单分片读超时
    private const val CONNECT_TIMEOUT = 15_000

    /**
     * 多线程 HTTP Range 分段下载官方 ISO。
     * @param onProgress (已下载字节, 总字节)
     * @param onState 阶段文字
     * @param cancelled 取消标志，外部置 true 后各段线程会退出
     * @return 成功返回目标文件，失败返回 null
     */
    fun download(
        uri: String,
        target: File,
        threads: Int = 8,
        resumeKey: String = "",
        onProgress: (Long, Long) -> Unit,
        onState: (String) -> Unit,
        cancelled: AtomicBoolean,
    ): File? {
        target.parentFile?.mkdirs()
        runCatching { File(target.absolutePath + ".part").delete() }

        onState("正在获取镜像信息…")
        val probe = probe(uri)
        if (probe.length <= 0L) {
            onState("无法获取镜像大小，请检查网络后重试")
            return null
        }
        val total = probe.length

        val segDir = File(target.parentFile, "_segments_${safeName(resumeKey.ifBlank { target.name })}")
        segDir.mkdirs()

        // 服务器不支持 Range：退化为单线程整文件下载，避免错位写坏数据
        val n = if (probe.rangeSupported) threads.coerceIn(1, 16) else 1
        val chunk = total / n
        val failed = AtomicBoolean(false)
        val conns = Collections.synchronizedList(mutableListOf<HttpURLConnection>())
        val lastAdvance = AtomicLong(System.currentTimeMillis())
        val threadsList = mutableListOf<Thread>()

        val segFiles = (0 until n).map { File(segDir, "p$it") }
        // 清掉长度异常的超额分片（如旧版不支持 Range 时写坏的文件）
        segFiles.forEach { f ->
            val expect = expectLen(f.name.removePrefix("p").toIntOrNull() ?: 0, chunk, total, n)
            if (f.exists() && f.length() > expect + 1) runCatching { f.delete() }
        }

        onState("开始下载官方镜像（${n} 线程加速）…")
        for (i in 0 until n) {
            val start = chunk * i
            val end = if (i == n - 1) total - 1 else chunk * (i + 1) - 1
            val expect = end - start + 1L
            val segFile = segFiles[i]
            val t = Thread {
                var ok = false
                try {
                    if (segFile.exists() && segFile.length() == expect) return@Thread
                    for (attempt in 0 until 5) {
                        if (cancelled.get() || failed.get()) break
                        var c: HttpURLConnection? = null
                        try {
                            val already = if (segFile.exists()) segFile.length().coerceAtMost(expect) else 0L
                            val from = start + already
                            c = (URL(uri).openConnection() as HttpURLConnection).apply {
                                requestMethod = "GET"
                                connectTimeout = CONNECT_TIMEOUT
                                readTimeout = READ_TIMEOUT
                                instanceFollowRedirects = true
                                setRequestProperty("User-Agent", UA)
                                setRequestProperty("Range", "bytes=$from-$end")
                                setRequestProperty("Accept-Encoding", "identity")
                            }
                            conns.add(c)
                            val code = c.responseCode
                            // 分片续传必须拿到 206 且 Content-Range 从 from 起，否则写坏数据
                            if (from > start || n > 1) {
                                val cr = c.getHeaderField("Content-Range")
                                if (code != 206 || cr == null || !cr.startsWith("bytes $from-")) {
                                    throw RuntimeException("段 $i 服务器未正确响应 Range(HTTP $code)")
                                }
                            } else if (code !in 200..299) {
                                throw RuntimeException("段 $i HTTP $code")
                            }
                            RandomAccessFile(segFile, "rw").use { f ->
                                f.seek(already)
                                c.inputStream.use { ins ->
                                    val buf = ByteArray(256 * 1024)
                                    var pos = from
                                    while (!cancelled.get() && !failed.get()) {
                                        val want = (end - pos + 1).coerceAtMost(buf.size.toLong()).toInt()
                                        if (want <= 0) break
                                        val read = ins.read(buf, 0, want)
                                        if (read < 0) break
                                        f.write(buf, 0, read)
                                        pos += read
                                        lastAdvance.set(System.currentTimeMillis())
                                        if (pos > end) break
                                    }
                                }
                            }
                            if (segFile.length() == expect) { ok = true; break }
                        } catch (e: Exception) {
                            if (!cancelled.get()) Log.w(TAG, "段 $i 第 ${attempt + 1} 次失败: ${e.message?.take(70)}")
                        } finally {
                            c?.let { runCatching { conns.remove(it) }; runCatching { it.disconnect() } }
                        }
                        if (!cancelled.get()) Thread.sleep(400L * (attempt + 1))
                    }
                    if (!ok && !cancelled.get()) failed.set(true)
                } catch (e: Exception) {
                    if (!cancelled.get()) Log.w(TAG, "段 $i 异常: ${e.message?.take(70)}")
                    failed.set(true)
                }
            }
            t.isDaemon = true
            threadsList.add(t)
            t.start()
        }

        // 进度上报 + 全局无进展看门狗
        var lastReport = 0L
        val reporter = Thread {
            while (threadsList.any { it.isAlive } && !cancelled.get() && !failed.get()) {
                // 进度按真实分片总长度统计，重试/续传不回退
                var nowBytes = 0L
                for (k in segFiles.indices) {
                    nowBytes += segFiles[k].length().coerceAtMost(expectLen(k, chunk, total, n))
                }
                if (nowBytes > lastReport) { lastReport = nowBytes; lastAdvance.set(System.currentTimeMillis()) }
                val now = System.currentTimeMillis()
                if (now - lastAdvance.get() > STALL_MS) {
                    Log.w(TAG, "全局无进展 ${STALL_MS / 1000}s，断开所有连接重试")
                    onState("网络卡顿，正在自动重连…")
                    // 快照遍历，避免与分片线程的 remove 并发触发 ConcurrentModificationException
                    val snapshot = synchronized(conns) { conns.toList() }
                    snapshot.forEach { runCatching { it.disconnect() } }
                    lastAdvance.set(now)
                }
                onProgress(nowBytes.coerceAtMost(total), total)
                try { Thread.sleep(400) } catch (_: InterruptedException) { break }
            }
        }
        reporter.isDaemon = true
        reporter.start()
        try { for (t in threadsList) t.join() } catch (_: Exception) {}
        try { reporter.join(500) } catch (_: Exception) {}

        var finalBytes = 0L
        for (k in segFiles.indices) finalBytes += segFiles[k].length().coerceAtMost(expectLen(k, chunk, total, n))
        onProgress(finalBytes.coerceAtMost(total), total)

        if (cancelled.get()) {
            segFiles.forEach { runCatching { it.delete() } }
            segDir.delete()
            onState("已取消下载")
            return null
        }
        val incomplete = segFiles.any { f ->
            val i = f.name.removePrefix("p").toIntOrNull() ?: 0
            !f.exists() || f.length() != expectLen(i, chunk, total, n)
        }
        if (failed.get() || incomplete) {
            onState("部分分片未完成，已保留进度，点重试可续传")
            return null
        }

        onState("正在合并镜像文件…")
        if (target.exists()) target.delete()
        try {
            FileOutputStream(target).use { out ->
                segFiles.forEach { f -> f.inputStream().use { ins -> ins.copyTo(out) } }
            }
        } catch (e: Exception) {
            Log.w(TAG, "合并失败: ${e.message}")
            onState("合并失败，请重试")
            return null
        }
        if (target.length() != total) {
            target.delete()
            onState("下载不完整，请重试")
            return null
        }
        segFiles.forEach { runCatching { it.delete() } }
        segDir.delete()
        return target
    }

    private fun expectLen(i: Int, chunk: Long, total: Long, n: Int): Long =
        if (i == n - 1) total - chunk * i else chunk

    private fun safeName(s: String): String = s.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80)

    private data class Probe(val length: Long, val rangeSupported: Boolean)

    private fun probe(uri: String): Probe {
        var c: HttpURLConnection? = null
        return try {
            c = (URL(uri).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT
                readTimeout = 20_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", UA)
                setRequestProperty("Range", "bytes=0-0")
                setRequestProperty("Accept-Encoding", "identity")
            }
            val code = c.responseCode
            val cr = c.getHeaderField("Content-Range")
            if (code == 206 && cr != null && cr.contains("/")) {
                Probe(cr.substringAfterLast('/').toLongOrNull() ?: -1L, true)
            } else {
                // 没有 206 → 服务器不支持 Range，用完整 Content-Length，单线程下载
                Probe(c.contentLengthLong, false)
            }
        } catch (e: Exception) {
            Log.w(TAG, "probe: ${e.message}")
            Probe(-1L, false)
        } finally {
            c?.disconnect()
        }
    }

    /**
     * 把下载好的 ISO 从 app 私有目录搬到 sdcard 普通目录（/sdcard/AndnuxVM/disks/ISO）。
     * /storage/emulated/0 是 FUSE 挂载，app 进程直接写会 EPERM；必须走 root 写
     * 真实路径 /data/media/0，再 chown media_rw 让 FUSE 视图可写。
     * @return 用户可见的完整路径。
     */
    fun publishIso(tmp: File, fileName: String): String {
        val realDir = LinuxDistros.REAL_ISO_DIR
        val realPath = "$realDir/$fileName"
        val visiblePath = "${LinuxDistros.PUBLIC_ISO_DIR}/$fileName"
        val r = RootShell.exec(buildString {
            append("mkdir -p '${RootShell.shEscape(realDir)}'\n")
            LinuxDistros.APP_DIR_CHAIN.forEach { d ->
                append("chown media_rw:media_rw '${RootShell.shEscape(d)}' 2>/dev/null\n")
                append("chmod 0775 '${RootShell.shEscape(d)}' 2>/dev/null\n")
            }
            append("rm -f '${RootShell.shEscape(realPath)}'\n")
            append("mv '${RootShell.shEscape(tmp.absolutePath)}' '${RootShell.shEscape(realPath)}'\n")
            append("chown media_rw:media_rw '${RootShell.shEscape(realPath)}' 2>/dev/null\n")
            append("chmod 0666 '${RootShell.shEscape(realPath)}' 2>/dev/null\n")
        }, timeoutMs = 600000)
        if (!r.success) throw RuntimeException("搬运到 AndnuxVM 目录失败: ${r.stderr.take(100)}")
        return visiblePath
    }

    fun humanSize(bytes: Long): String = when {
        bytes >= 1024L * 1024 * 1024 -> String.format("%.2f GB", bytes / (1024.0 * 1024 * 1024))
        bytes >= 1024L * 1024 -> String.format("%.0f MB", bytes / (1024.0 * 1024))
        else -> "${bytes / 1024} KB"
    }
}
