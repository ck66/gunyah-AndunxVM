package com.gunyah.andnuxvm

import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.gunyah.andnuxvm.core.GunyahManager
import com.gunyah.andnuxvm.core.ToolchainService
import com.gunyah.andnuxvm.core.LinuxDistros
import com.gunyah.andnuxvm.core.LinuxIsoDownloadService
import com.gunyah.andnuxvm.core.AppUpdater
import com.gunyah.andnuxvm.core.UpdateService
import java.io.File

/**
 * AndnuxVM 主界面 v2 —— 终端风环形仪表盘。
 * 顶栏 + 四步指示器 + 环形进度 + 当前镜像卡(集成选版入口) + 状态驱动主按钮 + 快捷操作。
 * 复用 GunyahLauncher 已真机验证的全部底座：crosvm Gunyah 启动链、原生显示、
 * BootActivity 启动控制台、qemu-img 建盘、root 输入桥接。本页只负责流程编排与 UI。
 */
class LinuxHomeActivity : BaseActivity() {

    private val ui = Handler(Looper.getMainLooper())
    private val sp by lazy { getSharedPreferences("andnuxvm_vm", Context.MODE_PRIVATE) }

    private lateinit var root: LinearLayout
    private lateinit var stepsRow: LinearLayout
    private lateinit var ring: RingView
    private lateinit var ringIcon: TextView
    private lateinit var ringPct: TextView
    private lateinit var ringState: TextView
    private lateinit var ringSub: TextView
    private lateinit var metaCard: LinearLayout
    private lateinit var metaName: TextView
    private lateinit var metaPick: TextView
    private lateinit var primaryBtn: Button
    private lateinit var metaHint: TextView
    private lateinit var hintCard: LinearLayout
    private lateinit var quickRow: LinearLayout   // 从盘启动/停止 快捷行（RUNNING 态隐藏，避免与主按钮「停止虚拟机」重复）

    private var dlReceiver: BroadcastReceiver? = null
    private var tcReceiver: BroadcastReceiver? = null
    private lateinit var toolStatus: TextView
    private var distroDialog: AlertDialog? = null

    // 状态：idle / toolchain_dl / need_reboot / unsupported / downloading / ready / starting / running / dl_failed
    // POOL_SETUP：模块已装但大页池容量未达目标（如 5G），圈内引导「设置 + 重启」
    private enum class Phase { IDLE, TOOLCHAIN_DL, NEED_REBOOT, POOL_SETUP, UNSUPPORTED, DOWNLOADING, READY, STARTING, RUNNING, DL_FAILED }
    private var phase = Phase.IDLE
    private var current: LinuxDistros.Distro? = null
    private var deviceSupported = true   // 是否高通/Gunyah 设备（冷启动检测）
    private var lastToolPhase = Phase.IDLE // 工具链下载前的界面状态，下载完恢复
    // 下载失败态：记录失败原因与类型，供「点圈圈重试」使用（toolchain / iso）
    private var failMsg = ""
    private var failKind = ""
    private var failDistro: LinuxDistros.Distro? = null

    // 启动轮询：主界面内等待 UEFI，不再进控制台
    private var bootPolling = false
    private var bootStartAt = 0L
    // VM 运行状态检测代次：划后台/切页面会触发多个异步检测，只接受最新一次结果，
    // 避免旧结果迟到回写导致「停止虚拟机 / 启动安装」按钮来回闪跳。
    private var vmCheckSeq = 0
    // v3.0.16：状态切换防抖 + 淡入淡出，避免「停止虚拟机/启动安装」秒闪
    private var phaseSwitchRunnable: Runnable? = null

    companion object {
        private const val K_ISO = "iso_path"
        private const val K_DISTRO = "iso_distro"
        private const val K_TARGET = "target_disk"
        private const val K_BOOTED = "booted_disk"
        private const val K_NEED_REBOOT = "need_reboot_after_module"  // 首次下载内核模块后待重启
        private const val REQ_LOCAL_ISO = 7301   // 内嵌文件管理选择本地 ISO
        private const val CARD_GAP_DP = 12f      // 统一卡片间距：所有卡片之间一致，避免忽大忽小
    }

    // ---------------- 主题色：跟随宿主机系统深色/浅色 ----------------
    private val nightMode: Boolean
        get() = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES
    private fun theme(light: String, dark: String): Int = Color.parseColor(if (nightMode) dark else light)

    private val C_BG get() = theme("#F4F6F9", "#12161F")          // 页面背景
    private val C_PANEL get() = theme("#FFFFFF", "#1E2430")        // 卡片/弹框底
    private val C_LINE get() = theme("#CDD3DB", "#4B525D")         // 描边（中性灰，加深但不过蓝）
    private val C_TXT get() = theme("#1E2C3A", "#E8EDF5")          // 主文字
    private val C_SUB get() = theme("#8895A6", "#93A0B4")          // 次文字
    private val C_CY get() = theme("#2E9FE0", "#4FB0F5")           // 主色蓝
    private val C_IN get() = theme("#6E8CE6", "#6F8FF0")           // 渐变蓝
    private val C_DANGER get() = theme("#E86A7A", "#FF7A8A")       // 危险红
    private val C_FAINT get() = theme("#A6B2C0", "#6F7E93")        // 页脚淡字
    private val C_TAG_BG get() = theme("#EAF5FD", "#1C3040")       // 标签底
    private val C_TAG_LINE get() = theme("#CBE7F8", "#2E5870")     // 标签描边
    private val C_BTN_TXT get() = theme("#06121A", "#0B1620")      // 渐变主按钮上的深色字
    private val C_OK get() = theme("#18A06B", "#3FD192")           // 成功绿
    private val C_TRACK get() = theme("#E0E7EF", "#2A3442")        // 环形/步骤轨道
    private val C_DIVIDER get() = theme("#E6ECF3", "#2A3442")      // 列表分隔线
    private val C_DANGER_BG get() = theme("#FDECEF", "#3A2028")    // 危险按钮底
    private val C_DANGER_LINE get() = theme("#F5C2CB", "#6E3340")  // 危险按钮描边

    override fun onCreate(savedInstanceState: Bundle?) {
        // 必须在 super.onCreate 前设置主题，否则窗口背景/弹框样式来不及应用
        setTheme(if (nightMode) R.style.Theme_App_Night else R.style.Theme_App_Light)
        super.onCreate(savedInstanceState)
        // 状态栏/导航栏：夜间用浅色图标，浅色用深色图标（兼容国产 ROM）
        window.statusBarColor = C_BG
        window.navigationBarColor = C_BG
        androidx.core.view.WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = !nightMode
            isAppearanceLightNavigationBars = !nightMode
        }
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(C_BG)
        }
        val scroll = ScrollView(this).apply {
            setBackgroundColor(C_BG)
            addView(root, ViewGroup.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        setContentView(scroll)

        buildHeader()
        buildSteps()
        buildRing()
        buildMetaCard()
        buildPrimaryButton()
        buildQuickActions()
        buildFoot()

        restorePhase()
        registerDownloadReceiver()
        // 冷启动统一检测：设备是否支持 → 是否待重启 → 工具链是否缺失
        bootCheckDevice()
        // v2.1.1：首次使用自动弹一次使用说明，避免新用户不知道怎么调功能
        if (!sp.getBoolean("help_seen", false)) {
            ui.postDelayed({
                if (!isFinishing && !isDestroyed) {
                    showHelpDialog()
                    sp.edit().putBoolean("help_seen", true).apply()
                }
            }, 600)
        }
        // v3.0.20：每次启动检测 GitHub Release 新版本（有更新才弹，静默失败）
        ui.postDelayed({ checkForUpdate() }, 900)
    }

    /** 系统深色/浅色切换时跟随重建 UI（配合 Manifest 的 configChanges="uiMode"）。 */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        recreate()
    }

    /**
     * 从显示器返回首页时，实时校正圈圈状态——不再只信启动时设置一次的静态文案。
     * 用 crosvm 进程为准：VM 实际在跑就显示「运行中」，已停止/崩溃就回落到就绪态。
     */
    override fun onResume() {
        super.onResume()
        refreshVmStatus()
    }

    private fun refreshVmStatus() {
        val seq = ++vmCheckSeq
        Thread {
            var running = runCatching { GunyahManager.isVmRunning() }.getOrDefault(false)
            // v3.0.15：从任务栏划掉后台再回来时，进程刚被调度回来，pidof crosvm 可能
            // 瞬时读不到 → 误判「未运行」从而把按钮从「停止虚拟机」切成「启动安装」。
            // 首次读到未运行时延迟复检一次，两次都未运行才确认已停。
            if (!running) {
                Thread.sleep(500)
                running = runCatching { GunyahManager.isVmRunning() }.getOrDefault(false)
            }
            ui.post {
                if (isFinishing || isDestroyed || seq != vmCheckSeq) return@post
                when {
                    running && phase != Phase.RUNNING -> animateToPhase(Phase.RUNNING)
                    !running && phase == Phase.RUNNING ->
                        animateToPhase(if (sp.getString(K_ISO, "").isNullOrBlank()) Phase.IDLE else Phase.READY)
                    running && phase == Phase.RUNNING -> updateRunningMemory()  // 刷新真实内存显示
                }
            }
        }.start()
    }

    /**
     * v3.0.16：VM 状态校正走「淡出→切换→淡入」慢动画，取代瞬间硬切。
     * 切换前先短暂淡出整块内容，setPhase 后再淡入，连续触发时通过清除旧任务合并，
     * 这样即便检测偶有抖动，视觉上也是平滑过渡而不是秒闪。
     */
    private fun animateToPhase(target: Phase) {
        phaseSwitchRunnable?.let { ui.removeCallbacks(it) }
        val targets = listOfNotNull(
            if (::ringIcon.isInitialized) ringIcon else null,
            if (::ringPct.isInitialized) ringPct else null,
            if (::ringState.isInitialized) ringState else null,
            if (::ringSub.isInitialized) ringSub else null,
            if (::primaryBtn.isInitialized) primaryBtn else null,
            if (::quickRow.isInitialized) quickRow else null,
            if (::metaHint.isInitialized) metaHint else null,
        )
        // 淡出
        targets.forEach { v -> v.animate().cancel(); v.animate().alpha(0f).setDuration(160).start() }
        val r = Runnable {
            if (isFinishing || isDestroyed) return@Runnable
            setPhase(target)
            // 淡入（新 setPhase 可能改了 visibility，只淡入仍可见的）
            targets.forEach { v ->
                if (v.visibility == View.VISIBLE) {
                    v.alpha = 0f
                    v.animate().alpha(1f).setDuration(280).start()
                }
            }
        }
        phaseSwitchRunnable = r
        ui.postDelayed(r, 170)   // 等淡出完成再切内容
    }

    /** RUNNING 态副标题：显示真实内存（含降档情况），避免用户误以为固定 2G。 */
    private fun updateRunningMemory() {
        if (!::ringSub.isInitialized) return
        ringSub.text = "${current?.name ?: "系统"} · ${vmMemoryLabel()}"
    }

    /** 本次 VM 实际内存描述：读 mem_downgrade 标记，降档则标注，否则用配置值。 */
    private fun vmMemoryLabel(): String {
        val configured = runCatching { GunyahManager.loadConfig(this).memMB }.getOrDefault(6144)
        val dgFile = java.io.File(GunyahManager.privateDir(this), "mem_downgrade")
        val down = runCatching { if (dgFile.exists()) dgFile.readText().trim().toIntOrNull() else null }.getOrNull()
        val actual = if (down != null && down in 256..65536) down else configured
        val gb = if (actual % 1024 == 0) "${actual / 1024}G" else "%.1fG".format(actual / 1024f)
        return if (down != null && down < configured) "运行内存 $gb（已自动降档）" else "运行内存 $gb"
    }

    /**
     * 冷启动环境检测：
     * 1) 非高通/Gunyah 平台 → UNSUPPORTED，禁用启动；
     * 2) 已下载内核模块但还没重启（K_NEED_REBOOT）→ NEED_REBOOT 提示重启；
     * 3) 工具链缺失 → 启动带通知的下载（进度经广播联动环形圈）；
     * 4) 其余按镜像/安装盘状态恢复。
     */
    private fun bootCheckDevice() {
        Thread {
            // 设备支持检测：Gunyah 仅高通骁龙平台具备
            val soc = runCatching { GunyahManager.socInfo() }.getOrDefault("")
            val supported = isQualcommSoc(soc)
            // v3.0.7：旧版「只提示重启、从不真正安装」会留下脏状态——标记了待重启，
            // 但 /data/adb/modules 里根本没有模块。这里校验，脏状态直接清掉走安装流程。
            var needReboot = sp.getBoolean(K_NEED_REBOOT, false)
            if (needReboot && !runCatching { GunyahManager.hpModuleInstalled() }.getOrDefault(false)) {
                sp.edit().putBoolean(K_NEED_REBOOT, false).apply()
                needReboot = false
            }
            // 仅高通且非待重启时才查工具链/大页模块，避免 unsupported 设备做无谓扫描。
            // 模块缺失也算「未就绪」，会走 startIfNeeded 真正安装到 /data/adb/modules。
            val toolOk = if (supported && !needReboot) {
                val t = runCatching { GunyahManager.checkToolchain(this).ok }.getOrDefault(false)
                val h = runCatching { GunyahManager.hpModuleInstalled() }.getOrDefault(false)
                t && h
            } else true
            // v3.0.7：模块已装但 settings.prop 池容量仍低于目标档（如 5G）→ 圈内引导「设置 + 重启」。
            // 首次 installHpModule 里已设过池，这里主要覆盖「用户手动刷模块 / 换机 / 旧版残留」场景。
            val poolPending = if (supported && !needReboot && toolOk)
                runCatching { GunyahManager.poolSetupPending() }.getOrDefault(false)
            else false
            ui.post {
                deviceSupported = supported
                when {
                    !supported -> setPhase(Phase.UNSUPPORTED)
                    needReboot -> setPhase(Phase.NEED_REBOOT)
                    poolPending -> setPhase(Phase.POOL_SETUP)
                    ToolchainService.running -> {
                        // 开机时已开始下载、本页错过了广播：直接读服务静态状态恢复
                        lastToolPhase = Phase.IDLE
                        setPhase(Phase.TOOLCHAIN_DL)
                        ring.progress = ToolchainService.percent.toFloat(); ring.invalidate()
                        ringPct.text = "${ToolchainService.percent}%"
                    }
                    !toolOk -> {
                        lastToolPhase = Phase.IDLE
                        setPhase(Phase.TOOLCHAIN_DL)
                        ToolchainService.startIfNeeded(this)
                    }
                    else -> {
                        restorePhase()
                        // 冷启动若 VM 仍在跑（如从显示器杀掉页面后重进），校正圈圈为运行中。
                        // 统一走 refreshVmStatus（带代次 + 降级复检）：此处不再另起一路 pidof，
                        // 否则与 onResume 的检测竞争，会把按钮在「停止虚拟机/启动安装」间来回拉扯。
                        refreshVmStatus()
                    }
                }
            }
        }.start()
    }

    /** 是否高通平台（Gunyah 是高通 hypervisor，仅骁龙机型支持）。 */
    private fun isQualcommSoc(soc: String): Boolean {
        if (soc.isBlank()) return false
        val s = soc.lowercase()
        // 高通 SoC 编号 / 内部代号（lito、kona、elite、pineapple 等均为骁龙平台代号）
        val hit = listOf(
            "qualcomm", "qcom", "snapdragon", "kryo", "adreno", "msm", "sdm",
            "sm8", "sm7", "sm6", "sm4", "sdm8", "lito", "kona", "elite",
            "pineapple", "taro", "parasol", "bengal", "trinket", "holi", "atoll",
            "sm6150", "sm8250", "sm8350", "sm8450", "sm8550", "sm8650", "sm8750"
        )
        return hit.any { s.contains(it) } || s.matches(Regex("sc[0-9]{4}.*"))
    }

    // ---------------- 顶栏 ----------------
    private fun buildHeader() {
        val d = resources.displayMetrics.density
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(this@LinuxHomeActivity).apply {
                text = "AndnuxVM"
                textSize = 20f
                setTextColor(C_TXT)
                typeface = Typeface.DEFAULT_BOLD
            })
            addView(TextView(this@LinuxHomeActivity).apply {
                text = "ARM64 发行版 · 下载安装一体机"
                textSize = 10f
                setTextColor(C_SUB)
                setPadding(0, (3 * d).toInt(), 0, 0)
            })
        }
        val gear = TextView(this).apply {
            text = "⚙"
            textSize = 16f
            setTextColor(C_SUB)
            gravity = Gravity.CENTER
            background = rounded(C_PANEL, 50f, C_LINE)
            layoutParams = LinearLayout.LayoutParams((34 * d).toInt(), (34 * d).toInt())
            setOnClickListener { showEnvDialog() }
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((22 * d).toInt(), (10 * d).toInt(), (22 * d).toInt(), 0)
            addView(titleCol, LinearLayout.LayoutParams(WRAP, WRAP).apply { weight = 1f })
            addView(gear)
        }
        root.addView(row, MATCH to WRAP)
    }

    // ---------------- 分段进度卡片（选镜像/下载/安装/启动）----------------
    private fun buildSteps() {
        val d = resources.displayMetrics.density
        stepsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            // 透明背景 + 细线描边圆角，与其他卡片同款；内部留白让进度条不贴边
            background = rounded(Color.TRANSPARENT, 15f, C_LINE)
            setPadding((16 * d).toInt(), (13 * d).toInt(), (16 * d).toInt(), (12 * d).toInt())
        }
        val labels = arrayOf("选镜像", "下载", "安装", "启动")
        for (i in 0..3) {
            val seg = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, WRAP, 1f).apply {
                    if (i > 0) leftMargin = (6 * d).toInt()
                }
            }
            // 顶部色条
            val bar = View(this).apply {
                layoutParams = LinearLayout.LayoutParams(MATCH, (5 * d).toInt())
                tag = "bar"
            }
            // 圆点标志 + 文字
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, (8 * d).toInt(), 0, 0)
            }
            val mark = TextView(this).apply {
                text = "○"
                textSize = 11f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(C_SUB)
                tag = "mark"
            }
            val lab = TextView(this).apply {
                text = labels[i]
                textSize = 10.5f
                setTextColor(C_SUB)
                setPadding((4 * d).toInt(), 0, 0, 0)
                tag = "lab"
            }
            row.addView(mark)
            row.addView(lab)
            seg.addView(bar)
            seg.addView(row)
            stepsRow.addView(seg)
        }
        root.addView(stepsRow, cardParams(22f, CARD_GAP_DP, 22f))
        updateSteps(0)
    }

    private fun updateSteps(cur: Int) {
        for (i in 0 until stepsRow.childCount) {
            val seg = stepsRow.getChildAt(i) as LinearLayout
            val bar = seg.findViewWithTag<View>("bar")
            val mark = seg.findViewWithTag<TextView>("mark")
            val lab = seg.findViewWithTag<TextView>("lab")
            when {
                i < cur -> {
                    bar.background = roundedGradient(intArrayOf(C_CY, C_IN), 3f)
                    mark.text = "✓"; mark.setTextColor(C_CY)
                    lab.setTextColor(C_CY); lab.typeface = Typeface.DEFAULT_BOLD
                }
                i == cur -> {
                    bar.background = roundedGradient(intArrayOf(C_CY, C_IN), 3f)
                    mark.text = "●"; mark.setTextColor(C_CY)
                    lab.setTextColor(C_CY); lab.typeface = Typeface.DEFAULT_BOLD
                }
                else -> {
                    bar.background = rounded(C_TRACK, 3f)
                    mark.text = "○"; mark.setTextColor(C_SUB)
                    lab.setTextColor(C_SUB); lab.typeface = Typeface.DEFAULT
                }
            }
        }
    }

    // ---------------- 环形仪表盘 ----------------
    private fun buildRing() {
        val d = resources.displayMetrics.density
        val size = (150 * d).toInt()
        ring = RingView(this, nightMode).apply { layoutParams = FrameLayout.LayoutParams(size, size, Gravity.CENTER) }
        ringIcon = TextView(this).apply {
            text = "◈"
            textSize = 30f
            setTextColor(C_CY)
            gravity = Gravity.CENTER
        }
        ringPct = TextView(this).apply {
            text = "0%"
            textSize = 34f
            setTextColor(C_TXT)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        ringState = TextView(this).apply {
            text = "准备就绪"
            textSize = 13f
            setTextColor(C_TXT)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }
        val center = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            addView(ringIcon)
            addView(ringPct)
            addView(ringState, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = (2 * d).toInt() })
        }
        val frame = FrameLayout(this).apply {
            addView(ring)
            addView(center, FrameLayout.LayoutParams(MATCH, MATCH, Gravity.CENTER))
            // 需重启/待设池态：点圆环引导重启或设置；下载失败态：点圆环重试；其他状态忽略
            setOnClickListener {
                if (phase == Phase.DL_FAILED) {
                    retryDownload()
                } else if (phase == Phase.NEED_REBOOT) {
                    showStyledConfirm(
                        "重启手机", "重启后内核大页模块才会在开机早期预留连续 2MB 大页池，确定现在重启？",
                        "立即重启", false, "↻",
                    ) { doReboot() }
                } else if (phase == Phase.POOL_SETUP) {
                    setupPoolAndReboot()
                }
            }
        }
        root.addView(frame, LinearLayout.LayoutParams(MATCH, size).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = (10 * d).toInt()
        })
        // 圈下方一行：使用说明按钮靠左下角 + 副提示文字居中（同一行）
        ringSub = TextView(this).apply {
            text = "点下方镜像卡片选择系统"
            textSize = 10.5f
            setTextColor(C_SUB)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val subRow = FrameLayout(this).apply {
            addView(ringSub, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.CENTER).apply {
                leftMargin = (90 * d).toInt(); rightMargin = (90 * d).toInt()
            })
            // 使用说明：左下角，与副提示同行；同款灰边框 + 淡蓝影
            addView(TextView(this@LinuxHomeActivity).apply {
                text = "使用说明"
                textSize = 10.5f
                setTextColor(theme("#101820", "#EAF4FF"))
                typeface = Typeface.DEFAULT_BOLD
                setShadowLayer(3f, 0f, 0f, Color.argb(110, 46, 159, 224))
                gravity = Gravity.CENTER
                setPadding((8 * d).toInt(), (3 * d).toInt(), (8 * d).toInt(), (3 * d).toInt())
                background = rounded(C_PANEL, 9f, C_LINE)
                setOnClickListener { showHelpDialog() }
            }, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.START or Gravity.CENTER_VERTICAL).apply {
                leftMargin = (22 * d).toInt()
            })
        }
        root.addView(subRow, LinearLayout.LayoutParams(MATCH, WRAP).apply {
            topMargin = (2 * d).toInt()
        })
    }

    // ---------------- 当前镜像卡（集成选版入口） ----------------
    private fun buildMetaCard() {
        val d = resources.displayMetrics.density
        metaName = TextView(this).apply {
            text = "在线镜像下载/导入本地镜像"
            textSize = 13f
            setTextColor(C_TXT)
            typeface = Typeface.DEFAULT_BOLD
            maxWidth = (230 * d).toInt()
            ellipsize = TextUtils.TruncateAt.END
            setSingleLine(true)
        }
        metaPick = TextView(this).apply {
            text = "选择 ›"
            textSize = 10.5f
            setTextColor(C_BTN_TXT)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                colors = intArrayOf(C_CY, C_IN)
                orientation = GradientDrawable.Orientation.TL_BR
                cornerRadius = 12 * d
            }
            setPadding((10 * d).toInt(), (6 * d).toInt(), (10 * d).toInt(), (6 * d).toInt())
        }
        val left = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(this@LinuxHomeActivity).apply {
                text = "当前镜像"
                textSize = 9.5f
                setTextColor(C_SUB)
            })
            addView(metaName, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = (4 * d).toInt() })
        }
        // 两张卡片统一规格：同宽（左右 22dp）、同最小高度 60dp、同款细线边框圆角
        val cardMinH = (60 * d).toInt()
        metaCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(C_PANEL, 15f, C_LINE)
            setPadding((15 * d).toInt(), (10 * d).toInt(), (15 * d).toInt(), (10 * d).toInt())
            minimumHeight = cardMinH
            addView(left, LinearLayout.LayoutParams(0, WRAP, 1f))
            addView(metaPick)
            setOnClickListener { showDistroDialog() }
        }
        root.addView(metaCard, cardParams(22f, CARD_GAP_DP, 22f))

        metaHint = TextView(this).apply {
            text = ""
            textSize = 10.5f
            setTextColor(C_CY)
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
        }
        // 安装盘/镜像信息卡：与上方「当前镜像」卡同款细线边框，同宽同高
        hintCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(C_PANEL, 15f, C_LINE)
            setPadding((15 * d).toInt(), (8 * d).toInt(), (15 * d).toInt(), (8 * d).toInt())
            minimumHeight = cardMinH
            addView(metaHint, LinearLayout.LayoutParams(0, WRAP, 1f))
        }
        root.addView(hintCard, cardParams(22f, CARD_GAP_DP, 22f))
    }

    // ---------------- 状态驱动主按钮 ----------------
    private fun buildPrimaryButton() {
        val d = resources.displayMetrics.density
        primaryBtn = Button(this).apply {
            text = ""
            textSize = 14.5f
            isAllCaps = false
            setTextColor(C_BTN_TXT)
            typeface = Typeface.DEFAULT_BOLD
            background = roundedGradient(intArrayOf(C_CY, C_IN), 15f)
            layoutParams = LinearLayout.LayoutParams(MATCH, (50 * d).toInt())
            visibility = View.GONE
            setOnClickListener { onPrimaryClick() }
        }
        root.addView(primaryBtn, cardParams(22f, CARD_GAP_DP, 22f))
    }

    private fun onPrimaryClick() = guardedClick {
        when (phase) {
            Phase.DOWNLOADING -> LinuxIsoDownloadService.cancel(this)
            Phase.READY -> startInstall()
            Phase.STARTING -> cancelBoot()
            Phase.RUNNING -> confirmStopVm()
            Phase.DL_FAILED -> retryDownload()
            Phase.POOL_SETUP -> setupPoolAndReboot()
            Phase.NEED_REBOOT -> {
                // 用户确认已重启：清除标记，重新检测设备与工具链后恢复界面
                sp.edit().putBoolean(K_NEED_REBOOT, false).apply()
                Toast.makeText(this, "正在重新检测环境…", Toast.LENGTH_SHORT).show()
                bootCheckDevice()
            }
            Phase.IDLE, Phase.TOOLCHAIN_DL, Phase.UNSUPPORTED -> showDistroDialog()
        }
    }

    /**
     * v3.0.7：主题化确认弹窗（停止 / 重启共用）。自定义 View 按钮不是系统 Button，
     * 媒体键/焦点导航不会触发，天然防误触录屏灵动岛。
     */
    private fun showStyledConfirm(
        title: String, message: String, confirmLabel: String,
        danger: Boolean, icon: String, onConfirm: () -> Unit,
    ) {
        val d = resources.displayMetrics.density
        val pad = { dp: Int -> (dp * d).toInt() }
        var dialog: AlertDialog? = null
        val accent = if (danger) C_DANGER else C_CY
        val accentBg = if (danger) C_DANGER_BG else C_TAG_BG
        val accentLine = if (danger) C_DANGER_LINE else C_TAG_LINE

        fun pill(label: String, primary: Boolean, onClick: () -> Unit): TextView = TextView(this).apply {
            text = label
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(0, pad(11), 0, pad(11))
            background = if (primary) rounded(accentBg, 12f, accentLine) else rounded(C_TRACK, 12f, C_LINE)
            setTextColor(if (primary) accent else C_TXT)
            isClickable = true
            setOnClickListener { dialog?.dismiss(); onClick() }
        }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(C_PANEL, 20f, C_LINE)
            setPadding(pad(22), pad(20), pad(22), pad(18))
            minimumWidth = pad(280)
        }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(TextView(this).apply {
            text = icon
            textSize = 16f
            setTextColor(accent)
            gravity = Gravity.CENTER
            background = rounded(accentBg, 10f, accentLine)
        }, LinearLayout.LayoutParams(pad(38), pad(38)).apply { rightMargin = pad(12) })
        head.addView(TextView(this).apply {
            text = title
            textSize = 18f
            setTextColor(C_TXT)
            typeface = Typeface.DEFAULT_BOLD
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(head)
        card.addView(TextView(this).apply {
            text = message
            textSize = 13f
            setTextColor(C_SUB)
            setPadding(0, pad(14), 0, pad(2))
        })
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, pad(18), 0, 0)
        }
        btnRow.addView(pill("取消", false) { }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            rightMargin = pad(9)
        })
        btnRow.addView(pill(confirmLabel, true, onConfirm), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(btnRow)
        dialog = AlertDialog.Builder(this).setView(card).setCancelable(true).create()
        dialog?.show()
    }

    private fun confirmStopVm() = showStyledConfirm(
        "停止虚拟机？", "将关闭当前正在运行的 Linux 虚拟机，未保存的内容可能丢失。",
        "停止", true, "■",
    ) { stopVm() }

    /** v3.0.7：真正执行 root 重启（供「需重启」「大页池设置」两处共用）。 */
    private fun doReboot() {
        Thread {
            runCatching { com.gunyah.andnuxvm.core.RootShell.exec("reboot >/dev/null 2>&1 & echo done", timeoutMs = 8000) }
        }.start()
        Toast.makeText(this, "正在重启…", Toast.LENGTH_SHORT).show()
    }

    /** v3.0.7：模块已装但池容量未达目标 → 圈内引导「设置 5G 池 + 重启」。 */
    private fun setupPoolAndReboot() = guardedClick {
        Thread {
            val targetMB = GunyahManager.poolTargetPagesByRam() * 2
            val (changed, msg) = GunyahManager.ensurePoolSizedFor(targetMB)
            ui.post {
                if (changed) {
                    showStyledConfirm(
                        "大页池已设置", "$msg\n\n需重启手机，开机早期才会预留连续 2MB 大页池。",
                        "立即重启", false, "↻",
                    ) { doReboot() }
                } else {
                    Toast.makeText(this@LinuxHomeActivity, msg, Toast.LENGTH_LONG).show()
                    if (msg.contains("已够")) bootCheckDevice()
                }
            }
        }.start()
    }

    // ==================== 应用自更新（GitHub Release → 下载 → ROOT 静默安装） ====================

    /** 每次启动检测一次更新：有新版本才弹框；无更新或网络失败都静默，不打扰用户。 */
    private fun checkForUpdate() {
        if (isFinishing || isDestroyed) return
        AppUpdater.check(this) { result ->
            if (isFinishing || isDestroyed) return@check
            if (result.state == AppUpdater.STATE_AVAILABLE) result.info?.let { showUpdateDialog(it) }
        }
    }

    /** 发现新版本：主题化卡片弹窗（版本 / 更新日志 / 大小 + 立即更新 / 跳过 / 稍后）。 */
    private fun showUpdateDialog(info: AppUpdater.UpdateInfo) {
        val d = resources.displayMetrics.density
        val pad = { dp: Int -> (dp * d).toInt() }
        val sizeText = if (info.size > 0) "%.1f MB".format(info.size / 1024f / 1024f) else "约 2.9 MB"

        var dialog: AlertDialog? = null
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(C_PANEL, 20f, C_LINE)
            setPadding(pad(20), pad(20), pad(20), pad(16))
            minimumWidth = pad(300)
        }
        card.addView(TextView(this).apply {
            text = "发现新版本 ${info.tag}"; textSize = 18f
            setTextColor(C_TXT); typeface = Typeface.DEFAULT_BOLD
        })
        card.addView(TextView(this).apply {
            text = "当前 ${BuildConfig.VERSION_NAME} → ${info.versionName}  ·  $sizeText"
            textSize = 11.5f; setTextColor(C_SUB); setPadding(0, pad(4), 0, 0)
        })
        card.addView(TextView(this).apply {
            text = "更新内容"; textSize = 13f; setTextColor(C_CY)
            typeface = Typeface.DEFAULT_BOLD; setPadding(0, pad(14), 0, pad(4))
        })
        val logScroll = ScrollView(this).apply {
            background = rounded(C_TRACK, 10f, C_LINE)
            setPadding(pad(10), pad(8), pad(10), pad(8))
        }
        logScroll.addView(TextView(this).apply {
            text = info.body.ifBlank { "· 修复若干问题，提升稳定性" }
            textSize = 12f; setTextColor(C_TXT); setLineSpacing(3f, 1.2f)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        card.addView(logScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, pad(200)))

        fun action(label: String, primary: Boolean): TextView = TextView(this).apply {
            text = label; textSize = 13.5f; typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER; isClickable = true
            setPadding(0, pad(11), 0, pad(11))
            background = if (primary) roundedGradient(intArrayOf(C_CY, C_IN), 12f)
                         else rounded(C_TRACK, 12f, C_LINE)
            setTextColor(if (primary) C_BTN_TXT else C_TXT)
        }
        val btnInstall = action("立即更新", true)
        val btnSkip = action("跳过此版本", false)
        val btnLater = action("稍后", false)
        card.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, pad(16), 0, 0)
            addView(btnInstall, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(btnSkip, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = pad(8) })
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        card.addView(btnLater, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = pad(8) })

        dialog = AlertDialog.Builder(this).setView(card).setCancelable(true).create()
        dialog?.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        btnLater.setOnClickListener { dialog?.dismiss() }
        btnSkip.setOnClickListener {
            AppUpdater.skipThisVersion(this@LinuxHomeActivity, info.tag)
            dialog?.dismiss()
            Toast.makeText(this, "已跳过 ${info.tag}", Toast.LENGTH_SHORT).show()
        }
        btnInstall.setOnClickListener {
            dialog?.dismiss()
            showUpdateProgressDialog(info)
            UpdateService.start(this@LinuxHomeActivity, info)
        }
        dialog?.show()
    }

    /** 更新进度弹框：跟随 UpdateService 广播显示百分比 / 安装状态，完成后重启应用。 */
    private fun showUpdateProgressDialog(info: AppUpdater.UpdateInfo) {
        val d = resources.displayMetrics.density
        val pad = { dp: Int -> (dp * d).toInt() }

        var dialog: AlertDialog? = null
        val pctText = TextView(this).apply {
            text = "准备中…"; textSize = 28f; setTextColor(C_CY)
            typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
            setPadding(0, pad(18), 0, pad(6))
        }
        val pb = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        val detail = TextView(this).apply {
            text = "正在连接更新服务器…"; textSize = 12f; setTextColor(C_SUB)
            gravity = Gravity.CENTER; setPadding(0, pad(10), 0, 0)
        }
        val btnCancel = TextView(this).apply {
            text = "取消更新"; textSize = 13.5f; setTextColor(C_TXT)
            typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER; isClickable = true
            setPadding(0, pad(11), 0, pad(11)); background = rounded(C_TRACK, 12f, C_LINE)
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(C_PANEL, 20f, C_LINE)
            setPadding(pad(22), pad(22), pad(22), pad(18))
            minimumWidth = pad(300)
            addView(TextView(this@LinuxHomeActivity).apply {
                text = "正在更新到 ${info.tag}"; textSize = 18f
                setTextColor(C_TXT); typeface = Typeface.DEFAULT_BOLD
            })
            addView(pctText)
            addView(pb, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, pad(10)))
            addView(detail)
            addView(btnCancel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = pad(18) })
        }
        dialog = AlertDialog.Builder(this).setView(card).setCancelable(false).create()
        dialog?.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent == null || isFinishing || isDestroyed) return
                when (intent.getStringExtra("phase") ?: return) {
                    "downloading" -> {
                        val p = intent.getIntExtra("percent", 0)
                        pctText.text = "$p%"; pb.progress = p
                        detail.text = intent.getStringExtra("phaseMsg").takeUnless { it.isNullOrBlank() } ?: "正在下载更新包…"
                    }
                    "installing" -> {
                        pctText.text = "安装中"; pb.progress = 100
                        detail.text = "正在安装更新，请勿退出…"; btnCancel.isEnabled = false
                    }
                    "done" -> {
                        pctText.text = "完成"; pb.progress = 100
                        dialog?.dismiss(); restartAppAfterUpdate()
                    }
                    "cancelled" -> {
                        dialog?.dismiss(); Toast.makeText(this@LinuxHomeActivity, "已取消更新", Toast.LENGTH_SHORT).show()
                    }
                    "failed" -> {
                        val err = intent.getStringExtra("error") ?: "未知错误"
                        dialog?.dismiss(); Toast.makeText(this@LinuxHomeActivity, "更新失败：$err", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
        try { registerReceiver(receiver, IntentFilter(UpdateService.ACTION_STATE)) } catch (_: Exception) {}
        btnCancel.setOnClickListener {
            UpdateService.cancel(this@LinuxHomeActivity)
            Toast.makeText(this, "正在取消更新…", Toast.LENGTH_SHORT).show()
        }
        dialog?.setOnDismissListener { try { unregisterReceiver(receiver) } catch (_: Exception) {} }
        dialog?.show()
    }

    /** 安装完成后重启到冷启动页，让新版本生效。 */
    private fun restartAppAfterUpdate() {
        try {
            val i = packageManager.getLaunchIntentForPackage(packageName)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (i != null) { startActivity(i); Runtime.getRuntime().exit(0) }
        } catch (_: Exception) {}
    }

    /**
     * 下载失败态的「重试」：按失败类型重新触发。
     *  - toolchain：重新启动带通知的工具链下载服务（running 已由服务 finally 置 false）。
     *  - iso：用保存的发行版信息重新调用下载服务。
     */
    private fun retryDownload() {
        if (failKind == "iso" && failDistro != null) {
            val d = failDistro!!
            setPhase(Phase.DOWNLOADING)
            LinuxIsoDownloadService.start(this, d.url, d.fileName, d.id, "${d.name} ${d.edition}")
        } else {
            // 工具链（含首次下载失败）：重新启动下载服务
            setPhase(Phase.TOOLCHAIN_DL)
            lastToolPhase = Phase.IDLE
            ToolchainService.startIfNeeded(this)
        }
    }

    // ---------------- 快捷操作 ----------------
    private fun buildQuickActions() {
        val d = resources.displayMetrics.density
        quickRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        quickRow.addView(quickItem("▶", "从盘启动", C_CY) { guardedClick { startBootExisting() } })
        quickRow.addView(quickItem("■", "停止", C_DANGER) { guardedClick { confirmStopVm() } })
        root.addView(quickRow, cardParams(22f, CARD_GAP_DP, 22f))

        // 原生显示入口：直接进 guest 桌面（需 VM 已启动，未启动则提示）
        val displayBtn = Button(this).apply {
            text = "▣  进入原生显示"
            textSize = 13.5f
            isAllCaps = false
            setTextColor(C_CY)
            typeface = Typeface.DEFAULT_BOLD
            background = rounded(C_PANEL, 14f, C_LINE)
            layoutParams = LinearLayout.LayoutParams(MATCH, (44 * d).toInt())
            setOnClickListener {
                getSharedPreferences("native_disp", Context.MODE_PRIVATE).edit()
                    .putBoolean("fullscreen_mode", true).apply()
                startActivity(Intent(this@LinuxHomeActivity, VmDisplayActivity::class.java))
            }
        }
        root.addView(displayBtn, cardParams(22f, CARD_GAP_DP, 22f))
    }

    private fun quickItem(icon: String, label: String, color: Int, click: () -> Unit): LinearLayout {
        val d = resources.displayMetrics.density
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = rounded(C_PANEL, 14f, C_LINE)
            layoutParams = LinearLayout.LayoutParams(0, WRAP, 1f).apply {
                rightMargin = if (label == "停止") 0 else (8 * d).toInt()
            }
            setPadding((4 * d).toInt(), (11 * d).toInt(), (4 * d).toInt(), (11 * d).toInt())
            addView(TextView(this@LinuxHomeActivity).apply {
                text = icon; textSize = 18f; setTextColor(color); gravity = Gravity.CENTER
            })
            addView(TextView(this@LinuxHomeActivity).apply {
                text = label; textSize = 10.5f; setTextColor(C_TXT); gravity = Gravity.CENTER
                typeface = Typeface.DEFAULT_BOLD
                setPadding(0, (5 * d).toInt(), 0, 0)
            })
            setOnClickListener { click() }
        }
    }

    private fun buildFoot() {
        val d = resources.displayMetrics.density
        toolStatus = TextView(this).apply {
            text = "工具链：检测中…"
            textSize = 10f
            setTextColor(C_CY)
            gravity = Gravity.CENTER
            setPadding((16 * d).toInt(), (16 * d).toInt(), (16 * d).toInt(), (6 * d).toInt())
            setOnClickListener { refreshToolchainStatus() }
        }
        root.addView(toolStatus, MATCH to WRAP)
        root.addView(TextView(this).apply {
            text = "需 ROOT + Gunyah（高通机型） · 首次启动自动补齐工具链"
            textSize = 9.5f
            setTextColor(C_FAINT)
            gravity = Gravity.CENTER
            setPadding((16 * d).toInt(), (2 * d).toInt(), (16 * d).toInt(), (20 * d).toInt())
        }, MATCH to WRAP)
        refreshToolchainStatus()
    }

    /**
     * 打开 QQ 讨论组：用应用内 WebView 直接加载官方邀请页，
     * 不走系统 ACTION_VIEW，避免弹出「选择浏览器」消歧框。
     * 网页里的「加入群聊」会触发 mqqapi:// 协议，由 WebView 拦截后拉起 QQ 客户端申请加群。
     */
    private fun openQqGroup() {
        startActivity(Intent(this, QqGroupActivity::class.java).apply {
            putExtra(QqGroupActivity.EXTRA_URL, "https://qm.qq.com/q/2IZxV7hNWU")
        })
    }

    /** 异步检测工具链状态并更新底部状态行。 */
    private fun refreshToolchainStatus() {
        toolStatus.text = "工具链：检测中…"
        Thread {
            val ok = runCatching { GunyahManager.checkToolchain(this).ok }.getOrDefault(false)
            ui.post {
                if (phase == Phase.TOOLCHAIN_DL) return@post // 下载中隐藏底部，进度看环形圈
                toolStatus.text = if (ok) "✓ 工具链与内核模块已就绪" else "⟳ 工具链未就绪（点此重新下载）"
            }
        }.start()
    }

    // ---------------- 全功能使用说明弹框 ----------------
    private fun showHelpDialog() {
        val d = resources.displayMetrics.density
        val lines = listOf(
            "① 选镜像" to "点「当前镜像」卡 → 先选发行版，再选版本（最新/历史都有）。也可点右侧「本地镜像」用内置文件管理选自己下载的 ISO。",
            "② 下载" to "选版本后后台 16 线程断点续传，灵动岛/圆环显示进度。失败时圆环内点「点击重试」。",
            "③ 新建安装盘" to "点「▶ 启动光盘安装」，若还没有安装盘会自动引导新建（默认 linux-disk）。已存在的盘会直接复用，不会报错。",
            "④ 启动安装" to "装好镜像和安装盘后点「▶ 启动光盘安装」，等待进入 UEFI/GRUB 即自动进原生显示。首次会自动补齐工具链和内核模块。",
            "⑤ 引导菜单手势" to "GRUB 界面：手指上下快速滑动 = ↑/↓ 选项；任意处长按 1.1 秒 = 回车确认。进入系统后手势自动关闭，全程无提示、无需手动切换。",
            "⑥ 原生显示-键盘" to "从屏幕左边缘按住停留 1.5 秒 → 弹出内置键盘（不会触发系统返回）。键盘工具条可切输入模式/旋转/光标/上锁。",
            "⑦ 原生显示-鼠标" to "默认触摸板模式：单指滑动=移光标、轻点=左键、长按=右键、双指滑动=滚轮、双指轻点=唤起输入法、三指轻点=右键。",
            "⑧ 从盘启动" to "系统装完后点「从盘启动」直接进入已装好的系统；「停止」关闭虚拟机。",
            "⑨ 首次重启" to "第一次下载内核模块后需重启手机模块才生效，圆环会提示——点圆环即可 root 重启，重启后回来点「我已重启，继续」。",
            "⑩ 运行环境" to "仅高通骁龙 + Gunyah 设备支持；右上角 ⚙ 查看设备/工具链状态。",
        )
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(C_PANEL, 20f, C_LINE)
            setPadding((18 * d).toInt(), (16 * d).toInt(), (18 * d).toInt(), (8 * d).toInt())
            addView(TextView(this@LinuxHomeActivity).apply {
                text = "AndnuxVM 使用说明"; textSize = 17f; setTextColor(C_TXT)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(0, 0, 0, (10 * d).toInt())
            })
            for ((i, pair) in lines.withIndex()) {
                addView(TextView(this@LinuxHomeActivity).apply {
                    text = pair.first; textSize = 12.5f; setTextColor(C_CY)
                    typeface = Typeface.DEFAULT_BOLD
                    setPadding(0, (9 * d).toInt(), 0, 0)
                })
                addView(TextView(this@LinuxHomeActivity).apply {
                    text = pair.second; textSize = 11.5f; setTextColor(C_TXT)
                    setPadding(0, (3 * d).toInt(), 0, 0)
                })
            }
        }
        val scroll = android.widget.ScrollView(this).apply { addView(box) }
        AlertDialog.Builder(this).setView(scroll)
            .setPositiveButton("知道了") { dialog, _ -> dialog.dismiss() }
            .setCancelable(true)
            .show()
    }

    // ---------------- 发行版两级弹框：发行版族 → 版本 ----------------
    private fun showDistroDialog() {
        if (!deviceSupported) {
            Toast.makeText(this, "此设备不支持 Gunyah 虚拟化，无法使用", Toast.LENGTH_LONG).show()
            return
        }
        val d = resources.displayMetrics.density
        val fams = LinuxDistros.families
        val list = android.widget.ListView(this).apply {
            divider = GradientDrawable().apply { setColor(C_DIVIDER) }
            dividerHeight = (1 * d).toInt()
            setPadding((12 * d).toInt(), (8 * d).toInt(), (12 * d).toInt(), (8 * d).toInt())
            adapter = object : android.widget.BaseAdapter() {
                override fun getCount() = fams.size
                override fun getItem(p: Int) = fams[p]
                override fun getItemId(p: Int) = p.toLong()
                override fun getView(p: Int, cv: View?, parent: ViewGroup?): View = familyListItem(fams[p])
            }
            setOnItemClickListener { _, _, pos, _ -> showVersionDialog(fams[pos]) }
        }
        val title = buildDialogTitle(
            titleText = "选择 ARM64 镜像",
            subText = "官方源直连 · 16 线程断点续传 · 支持最新版与历史版本",
            showLocal = true,
        )
        val maxListH = (minOf(fams.size * 66, 420) * d).toInt()
        showDistroBox(list, title, maxListH, "发行版均为官方源 · deepin/Ubuntu/Debian 提供多版本")
    }

    /** 第二级：某发行版的版本列表（最新版在前，历史版在后）。 */
    private fun showVersionDialog(family: LinuxDistros.Family) {
        val d = resources.displayMetrics.density
        val versions = LinuxDistros.byFamily(family.id)
        val list = android.widget.ListView(this).apply {
            divider = GradientDrawable().apply { setColor(C_DIVIDER) }
            dividerHeight = (1 * d).toInt()
            setPadding((12 * d).toInt(), (8 * d).toInt(), (12 * d).toInt(), (8 * d).toInt())
            adapter = object : android.widget.BaseAdapter() {
                override fun getCount() = versions.size
                override fun getItem(p: Int) = versions[p]
                override fun getItemId(p: Int) = p.toLong()
                override fun getView(p: Int, cv: View?, parent: ViewGroup?): View = distroListItem(versions[p])
            }
            setOnItemClickListener { _, _, pos, _ -> onDistroPicked(versions[pos]) }
        }
        val title = buildDialogTitle(
            titleText = "${family.name} · 选择版本",
            subText = family.note,
            showLocal = false,
            back = { showDistroDialog() },
        )
        val maxListH = (minOf(versions.size * 72, 440) * d).toInt()
        showDistroBox(list, title, maxListH, "「最新」为官方当前版本 · 其余为历史版本")
    }

    /** 弹窗通用标题行（可选左侧返回箭头、右侧本地镜像按钮）。 */
    private fun buildDialogTitle(
        titleText: String, subText: String, showLocal: Boolean, back: (() -> Unit)? = null,
    ): LinearLayout {
        val d = resources.displayMetrics.density
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * d).toInt(), (18 * d).toInt(), (20 * d).toInt(), (14 * d).toInt())
            addView(LinearLayout(this@LinuxHomeActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                if (back != null) {
                    addView(TextView(this@LinuxHomeActivity).apply {
                        text = "‹"; textSize = 26f; setTextColor(C_CY)
                        setPadding(0, 0, (10 * d).toInt(), 0)
                        setOnClickListener { back() }
                    })
                }
                addView(TextView(this@LinuxHomeActivity).apply {
                    text = titleText; textSize = 17f; setTextColor(C_TXT); typeface = Typeface.DEFAULT_BOLD
                }, LinearLayout.LayoutParams(0, WRAP, 1f))
                if (showLocal) {
                    addView(TextView(this@LinuxHomeActivity).apply {
                        text = "本地镜像 ›"; textSize = 12f; setTextColor(C_CY); typeface = Typeface.DEFAULT_BOLD
                        setPadding((10 * d).toInt(), (5 * d).toInt(), (10 * d).toInt(), (5 * d).toInt())
                        background = rounded(C_TAG_BG, 8f, C_TAG_LINE)
                        setOnClickListener { pickLocalIso() }
                    })
                }
            }, LinearLayout.LayoutParams(MATCH, WRAP))
            addView(TextView(this@LinuxHomeActivity).apply {
                text = subText; textSize = 10.5f; setTextColor(C_SUB)
                setPadding(0, (4 * d).toInt(), 0, 0)
            })
        }
    }

    /** 把标题+列表+脚注装进统一白色圆角弹窗并显示。 */
    private fun showDistroBox(list: android.widget.ListView, title: View, maxListH: Int, foot: String) {
        runCatching { distroDialog?.dismiss() }
        val d = resources.displayMetrics.density
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(C_PANEL, 24f, C_LINE)
            addView(title)
            addView(list, LinearLayout.LayoutParams(MATCH, maxListH))
            addView(TextView(this@LinuxHomeActivity).apply {
                text = foot
                textSize = 9.5f; setTextColor(C_FAINT); gravity = Gravity.CENTER
                setPadding((12 * d).toInt(), (12 * d).toInt(), (12 * d).toInt(), (14 * d).toInt())
            })
        }
        val dialog = AlertDialog.Builder(this).setView(box).setCancelable(true).create()
        dialog.window?.setBackgroundDrawable(GradientDrawable().apply { setColor(Color.TRANSPARENT) })
        dialog.window?.setDimAmount(0.35f)
        distroDialog = dialog
        dialog.show()
    }

    /** 第一级列表项：发行版族长条。 */
    /** 发行版官方 logo 资源（drawable-nodpi 内的彩色图标）。 */
    private fun distroLogoRes(familyId: String): Int = when (familyId) {
        "ubuntu" -> R.drawable.distro_ubuntu
        "debian" -> R.drawable.distro_debian
        "deepin" -> R.drawable.distro_deepin
        "openeuler" -> R.drawable.distro_openeuler
        "fedora" -> R.drawable.distro_fedora
        "kali" -> R.drawable.distro_kali
        "arch" -> R.drawable.distro_arch
        else -> R.drawable.distro_ubuntu
    }

    /** 生成一个承载发行版 logo 的 ImageView（彩色官方图标，居中留白）。 */
    private fun logoView(familyId: String): ImageView {
        val d = resources.displayMetrics.density
        return ImageView(this).apply {
            setImageResource(distroLogoRes(familyId))
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = familyId
            layoutParams = LinearLayout.LayoutParams((38 * d).toInt(), (38 * d).toInt())
        }
    }

    private fun familyListItem(family: LinuxDistros.Family): View {
        val d = resources.displayMetrics.density
        val logo = logoView(family.id)
        val cnt = LinuxDistros.byFamily(family.id).size
        val mid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(this@LinuxHomeActivity).apply {
                text = family.name; textSize = 14f; setTextColor(C_TXT); typeface = Typeface.DEFAULT_BOLD
                maxLines = 1
            })
            addView(TextView(this@LinuxHomeActivity).apply {
                text = family.note; textSize = 9.5f; setTextColor(C_SUB)
                maxLines = 1; ellipsize = TextUtils.TruncateAt.END
                setPadding(0, (3 * d).toInt(), 0, 0)
            })
            layoutParams = LinearLayout.LayoutParams(0, WRAP, 1f).apply { leftMargin = (12 * d).toInt() }
        }
        val right = TextView(this).apply {
            text = "$cnt 版本 ›"; textSize = 10.5f; setTextColor(C_CY); gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.TRANSPARENT)
            setPadding((14 * d).toInt(), (12 * d).toInt(), (14 * d).toInt(), (12 * d).toInt())
            addView(logo); addView(mid)
            addView(right, LinearLayout.LayoutParams(WRAP, WRAP).apply { leftMargin = (8 * d).toInt() })
            layoutParams = android.widget.AbsListView.LayoutParams(MATCH, WRAP)
        }
    }

    /** 打开内嵌文件管理选择本地 ISO（不走系统 SAF）。 */
    private fun pickLocalIso() {
        runCatching { distroDialog?.dismiss() }
        distroDialog = null
        runCatching {
            startActivityForResult(Intent(this, FilePickerActivity::class.java), REQ_LOCAL_ISO)
        }.onFailure {
            Toast.makeText(this, "无法打开文件管理：${it.message}", Toast.LENGTH_LONG).show()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_LOCAL_ISO || resultCode != RESULT_OK) return
        val path = data?.getStringExtra(FilePickerActivity.EXTRA_PATH) ?: return
        val f = java.io.File(path)
        if (!f.exists()) {
            Toast.makeText(this, "镜像文件不存在：$path", Toast.LENGTH_LONG).show()
            return
        }
        sp.edit().putString(K_ISO, f.absolutePath).putString(K_DISTRO, "local").apply()
        current = null
        metaName.text = f.name
        setPhase(Phase.READY)
        Toast.makeText(this, "已选择本地镜像：${f.name}", Toast.LENGTH_LONG).show()
    }

    /** 本地是否已存在该发行版的 ISO（或多选记录指向它）。 */
    private fun isoDownloaded(distro: LinuxDistros.Distro): Boolean {
        val f = File(LinuxDistros.PUBLIC_ISO_DIR, distro.fileName)
        return f.exists() || sp.getString(K_ISO, "")?.endsWith(distro.fileName) == true
    }

    private fun distroListItem(distro: LinuxDistros.Distro): View {
        val d = resources.displayMetrics.density
        val downloaded = isoDownloaded(distro)
        val logo = logoView(distro.family)
        // 中间：名称 + 版本·简介
        val mid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(this@LinuxHomeActivity).apply {
                text = "${distro.name}  ${distro.edition}"; textSize = 13f
                setTextColor(C_TXT); typeface = Typeface.DEFAULT_BOLD
                maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            })
            addView(TextView(this@LinuxHomeActivity).apply {
                text = if (distro.latest) "● ${distro.badge} · ${distro.note}" else "${distro.badge} · ${distro.note}"
                textSize = 9.5f
                setTextColor(if (distro.latest) C_OK else C_SUB)
                maxLines = 1; ellipsize = TextUtils.TruncateAt.END
                setPadding(0, (3 * d).toInt(), 0, 0)
            })
            layoutParams = LinearLayout.LayoutParams(0, WRAP, 1f).apply { leftMargin = (12 * d).toInt() }
        }
        // 右侧：大小 + 下载箭头
        val right = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER or Gravity.END
            addView(TextView(this@LinuxHomeActivity).apply {
                text = distro.sizeLabel; textSize = 10.5f; setTextColor(C_CY); typeface = Typeface.DEFAULT_BOLD
            })
            addView(TextView(this@LinuxHomeActivity).apply {
                text = if (downloaded) "已下载 ✓" else "下载 ›"
                textSize = 9.5f
                setTextColor(if (downloaded) C_OK else C_SUB)
                gravity = Gravity.END
                setPadding(0, (3 * d).toInt(), 0, 0)
            })
        }
        // 横向长条：无独立卡片背景，靠 ListView 分隔线分隔
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.TRANSPARENT)
            setPadding((14 * d).toInt(), (12 * d).toInt(), (14 * d).toInt(), (12 * d).toInt())
            addView(logo)
            addView(mid)
            addView(right, LinearLayout.LayoutParams(WRAP, WRAP).apply { leftMargin = (8 * d).toInt() })
            layoutParams = android.widget.AbsListView.LayoutParams(MATCH, WRAP)
        }
    }

    private fun onDistroPicked(distro: LinuxDistros.Distro) {
        runCatching { distroDialog?.dismiss() }
        distroDialog = null
        // 无直链的说明项（如 Arch ARM）：仅提示，不进入下载
        if (distro.url.isBlank()) {
            AlertDialog.Builder(this).setTitle("${distro.name} ${distro.edition}")
                .setMessage(distro.note)
                .setPositiveButton("知道了", null).show()
            return
        }
        current = distro
        if (isoDownloaded(distro)) {
            useExistingIso(distro)
        } else {
            setPhase(Phase.DOWNLOADING)
            LinuxIsoDownloadService.start(this, distro.url, distro.fileName, distro.id, "${distro.name} ${distro.edition}")
        }
    }

    // ---------------- 状态机 ----------------
    private fun setPhase(p: Phase) {
        phase = p
        // 下载态统一隐藏底部状态行（进度只在环形圈显示，避免重复）；其余状态恢复
        if (::toolStatus.isInitialized) {
            toolStatus.visibility = if (p == Phase.TOOLCHAIN_DL) View.GONE else View.VISIBLE
        }
        // RUNNING 态主按钮已是「停止虚拟机」，隐藏从盘启动/停止快捷行，避免出现两个「停止」入口
        if (::quickRow.isInitialized) {
            quickRow.visibility = if (p == Phase.RUNNING) View.GONE else View.VISIBLE
        }
        // 修复「空白卡片」：淡出动画把 alpha 置 0 后，若状态切换走的是直接 setPhase
        // （而非 animateToPhase），控件会停在「VISIBLE 但完全透明」——占位却看不见。
        // 这里对所有本应可见的控件强制恢复 alpha，快捷行不再变成空白。
        if (::ringIcon.isInitialized) {
            listOf(ringIcon, ringPct, ringState, ringSub, primaryBtn, quickRow, metaHint).forEach { v ->
                if (v.visibility == View.VISIBLE && v.alpha != 1f) v.alpha = 1f
            }
        }
        when (p) {
            Phase.IDLE -> {
                ring.progress = 0f; ring.invalidate()
                ringIcon.visibility = View.VISIBLE; ringIcon.text = "◈"; ringIcon.setTextColor(C_CY)
                ringPct.visibility = View.GONE
                ringState.text = "准备就绪"
                ringSub.text = "点下方镜像卡片下载或导入系统"
                metaName.text = "在线镜像下载/导入本地镜像"
                metaPick.text = "选择 ›"
                metaHint.text = ""
                metaHint.visibility = View.GONE
                primaryBtn.visibility = View.GONE
                updateSteps(0)
            }
            Phase.TOOLCHAIN_DL -> {
                ringIcon.visibility = View.GONE
                metaHint.visibility = View.GONE
                ringPct.visibility = View.VISIBLE
                ringState.text = "正在下载工具链"
                ringSub.text = "内核模块 · crosvm · 固件（通知栏同步进度）"
                metaPick.text = "准备中 ›"
                primaryBtn.visibility = View.GONE
                updateSteps(0)
            }
            Phase.NEED_REBOOT -> {
                ring.progress = 100f; ring.invalidate()
                ringIcon.visibility = View.VISIBLE; ringIcon.text = "↻"; ringIcon.setTextColor(C_CY)
                ringPct.visibility = View.GONE
                ringState.text = "需重启手机"
                ringSub.text = "点圆环立即重启 · 或点下方按钮（重启后内核模块才生效）"
                metaPick.text = "待重启 ›"
                metaHint.visibility = View.GONE
                primaryBtn.visibility = View.VISIBLE
                primaryBtn.text = "↻ 我已重启，继续"
                primaryBtn.setTextColor(C_BTN_TXT)
                primaryBtn.background = roundedGradient(intArrayOf(C_CY, C_IN), 15f)
                updateSteps(0)
            }
            Phase.POOL_SETUP -> {
                val targetGB = GunyahManager.poolTargetPagesByRam() * 2 / 1024
                ring.progress = 100f; ring.invalidate()
                ringIcon.visibility = View.VISIBLE; ringIcon.text = "◈"; ringIcon.setTextColor(C_CY)
                ringPct.visibility = View.GONE
                ringState.text = "大页池待设置"
                ringSub.text = "点圆环设置 ${targetGB}G 池并重启 · 大内存系统必需"
                metaPick.text = "待设置 ›"
                metaHint.visibility = View.GONE
                primaryBtn.visibility = View.VISIBLE
                primaryBtn.text = "◈ 设置 ${targetGB}G 池并重启"
                primaryBtn.setTextColor(C_BTN_TXT)
                primaryBtn.background = roundedGradient(intArrayOf(C_CY, C_IN), 15f)
                updateSteps(0)
            }
            Phase.UNSUPPORTED -> {
                ring.progress = 0f; ring.invalidate()
                ringIcon.visibility = View.VISIBLE; ringIcon.text = "⚠"; ringIcon.setTextColor(C_DANGER)
                ringPct.visibility = View.GONE
                ringState.text = "此设备不支持"
                ringSub.text = "未检测到 Gunyah 虚拟化支持，无法使用（需高通骁龙机型）"
                metaName.text = "设备不兼容"
                metaPick.text = "×"
                metaHint.visibility = View.GONE
                primaryBtn.visibility = View.GONE
                updateSteps(0)
            }
            Phase.DOWNLOADING -> {
                ringIcon.visibility = View.GONE
                metaHint.visibility = View.GONE
                ringPct.visibility = View.VISIBLE
                ringState.text = "正在下载镜像"
                ringSub.text = "${current?.name ?: ""} · 官方源直连"
                metaPick.text = "更换 ›"
                primaryBtn.visibility = View.VISIBLE
                primaryBtn.text = "取消下载"
                primaryBtn.setTextColor(C_DANGER)
                primaryBtn.background = rounded(C_DANGER_BG, 15f, C_DANGER_LINE)
                updateSteps(1)
            }
            Phase.READY -> {
                ring.progress = 100f; ring.invalidate()
                ringIcon.visibility = View.VISIBLE; ringIcon.text = "✓"; ringIcon.setTextColor(C_CY)
                ringPct.visibility = View.GONE
                ringState.text = "镜像已就绪"
                ringSub.text = "校验通过，可开始安装"
                metaPick.text = "更换 ›"
                val targetPath = sp.getString(K_TARGET, "") ?: ""
                val targetName = targetPath.takeIf { it.isNotBlank() }?.let { File(it).name } ?: ""
                val isoPath = sp.getString(K_ISO, "") ?: ""
                val isoName = isoPath.takeIf { it.isNotBlank() }?.let { File(it).name } ?: ""
                metaHint.text = buildString {
                    if (targetName.isNotBlank()) append("安装盘：$targetName\n")
                    if (isoName.isNotBlank()) append("镜像：/sdcard/AndnuxVM/disks/ISO/$isoName")
                }
                metaHint.visibility = if (targetName.isNotBlank() || isoName.isNotBlank()) View.VISIBLE else View.GONE
                primaryBtn.visibility = View.VISIBLE
                primaryBtn.text = "▶ 启动光盘安装"
                primaryBtn.setTextColor(C_BTN_TXT)
                primaryBtn.background = roundedGradient(intArrayOf(C_CY, C_IN), 15f)
                updateSteps(2)
            }
            Phase.STARTING -> {
                // 圈内显示已等待秒数；提示固定「正在启动 请稍等...」
                ring.progress = 8f; ring.invalidate()
                ringIcon.visibility = View.GONE
                ringPct.visibility = View.VISIBLE
                ringPct.text = "0s"
                ringState.text = "正在启动 请稍等..."
                ringSub.text = "UEFI 初始化 → 加载系统 → 进入显示器"
                metaPick.text = "更换 ›"
                primaryBtn.visibility = View.VISIBLE
                primaryBtn.text = "■ 取消启动"
                primaryBtn.setTextColor(C_DANGER)
                primaryBtn.background = rounded(C_DANGER_BG, 15f, C_DANGER_LINE)
                updateSteps(3)
            }
            Phase.RUNNING -> {
                ring.progress = 100f; ring.invalidate()
                ringIcon.visibility = View.VISIBLE; ringIcon.text = "▶"; ringIcon.setTextColor(C_CY)
                ringPct.visibility = View.GONE
                ringState.text = "虚拟机运行中"
                ringSub.text = "${current?.name ?: "系统"} · ${vmMemoryLabel()}"
                metaPick.text = "更换 ›"
                primaryBtn.visibility = View.VISIBLE
                primaryBtn.text = "■ 停止虚拟机"
                primaryBtn.setTextColor(C_TXT)
                primaryBtn.background = rounded(C_PANEL, 15f, C_LINE)
                updateSteps(3)
            }
            Phase.DL_FAILED -> {
                ring.progress = 0f; ring.invalidate()
                ringIcon.visibility = View.VISIBLE; ringIcon.text = "⟳"; ringIcon.setTextColor(C_DANGER)
                ringPct.visibility = View.GONE
                ringState.text = "下载失败"
                ringSub.text = "点圆环或下方按钮重试"
                metaPick.text = "重试 ›"
                metaHint.visibility = View.GONE
                primaryBtn.visibility = View.VISIBLE
                primaryBtn.text = "⟳ 重试下载"
                primaryBtn.setTextColor(C_BTN_TXT)
                primaryBtn.background = roundedGradient(intArrayOf(C_CY, C_IN), 15f)
                updateSteps(if (failKind == "toolchain") 0 else 1)
            }
        }
        syncHintCard()
    }

    /** 安装盘/镜像信息卡跟随内容显隐，避免空卡片。 */
    private fun syncHintCard() {
        if (!::hintCard.isInitialized) return
        val hasText = metaHint.visibility == View.VISIBLE && metaHint.text.isNotBlank()
        hintCard.visibility = if (hasText) View.VISIBLE else View.GONE
    }

    private fun restorePhase() {
        val iso = sp.getString(K_ISO, "") ?: ""
        val booted = sp.getString(K_BOOTED, "") ?: ""
        val did = sp.getString(K_DISTRO, "") ?: ""
        if (did.isNotBlank()) current = LinuxDistros.byId(did)
        if (LinuxIsoDownloadService.running) {
            setPhase(Phase.DOWNLOADING)
        } else if (iso.isNotBlank()) {
            // 本地镜像（K_DISTRO=local 无发行版元数据）：直接显示文件名
            if (did == "local") metaName.text = java.io.File(iso).name
            else current?.let { metaName.text = "${it.name} ${it.edition}" }
            setPhase(if (booted.isNotBlank()) Phase.READY else Phase.READY)
        } else {
            setPhase(Phase.IDLE)
        }
    }

    // ---------------- 环境检测 ----------------
    private fun showEnvDialog() {
        Thread {
            val gunyah = runCatching { GunyahManager.gunyahDevReady() }.getOrDefault(false)
            val tool = runCatching { GunyahManager.checkToolchain(this).ok }.getOrDefault(false)
            ui.post {
                val d = resources.displayMetrics.density
                val pad = { dp: Int -> (dp * d).toInt() }

                // 状态徽章：就绪绿 / 未就绪灰
                fun badge(ok: Boolean): TextView = TextView(this).apply {
                    text = if (ok) "● 就绪" else "○ 未就绪"
                    textSize = 11f
                    setTextColor(if (ok) C_OK else C_FAINT)
                    typeface = Typeface.DEFAULT_BOLD
                    background = rounded(if (ok) C_TAG_BG else C_TRACK, 9f, if (ok) C_OK else C_LINE)
                    setPadding(pad(9), pad(3), pad(9), pad(3))
                }
                fun statusRow(label: String, ok: Boolean): LinearLayout = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, pad(7), 0, pad(7))
                    addView(TextView(this@LinuxHomeActivity).apply {
                        text = label; textSize = 13f; setTextColor(C_TXT)
                    }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    addView(badge(ok))
                }

                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = rounded(C_PANEL, 20f, C_LINE)
                    setPadding(pad(20), pad(18), pad(20), pad(10))
                }

                // 头部：渐变圆角 App 图标 + 名称 + 副标题
                val head = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                // 与桌面图标完全一致（ic_launcher），右侧留 12dp 间距
                head.addView(ImageView(this).apply {
                    setImageResource(R.mipmap.ic_launcher)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    adjustViewBounds = true
                }, LinearLayout.LayoutParams(pad(48), pad(48)).apply {
                    rightMargin = pad(13)
                })
                head.addView(LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(TextView(this@LinuxHomeActivity).apply {
                        text = "AndnuxVM"; textSize = 19f; setTextColor(C_TXT); typeface = Typeface.DEFAULT_BOLD
                    })
                    addView(TextView(this@LinuxHomeActivity).apply {
                        text = "ARM64 发行版 · 下载安装一体机"; textSize = 11.5f; setTextColor(C_SUB)
                        setPadding(0, pad(2), 0, 0)
                    })
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                card.addView(head)

                // 分隔线
                card.addView(View(this).apply {
                    setBackgroundColor(C_DIVIDER)
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply {
                        topMargin = pad(16); bottomMargin = pad(10)
                    }
                })

                // 运行状态
                card.addView(TextView(this).apply {
                    text = "运行环境"; textSize = 13f; setTextColor(C_CY); typeface = Typeface.DEFAULT_BOLD
                })
                card.addView(statusRow("Gunyah 设备", gunyah))
                card.addView(statusRow("工具链（crosvm / 固件）", tool))
                card.addView(TextView(this).apply {
                    text = "首次启动会自动联网补齐工具链与内核模块，需 ROOT + 高通机型。界面主题自动跟随系统深色/浅色。"
                    textSize = 11.5f; setTextColor(C_SUB)
                    setPadding(0, pad(8), 0, pad(4))
                })

                // 开发者信息卡
                val devCard = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = rounded(C_TAG_BG, 12f, C_TAG_LINE)
                    setPadding(pad(14), pad(12), pad(14), pad(12))
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        topMargin = pad(14)
                    }
                }
                devCard.addView(TextView(this).apply {
                    text = "开发者信息"; textSize = 12.5f; setTextColor(C_CY); typeface = Typeface.DEFAULT_BOLD
                })
                devCard.addView(TextView(this).apply {
                    text = "开发者：Hetianming（天明）"; textSize = 12f; setTextColor(C_TXT)
                    setPadding(0, pad(8), 0, 0)
                })
                // 酷安主页行：整行可点，跳转浏览器
                val coolapkRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, pad(9), 0, 0)
                    background = rounded(Color.TRANSPARENT, 8f)
                    isClickable = true
                    setOnClickListener {
                        runCatching {
                            startActivity(Intent(Intent.ACTION_VIEW,
                                android.net.Uri.parse("https://www.coolapk.com/u/2705572")))
                        }.onFailure { Toast.makeText(this@LinuxHomeActivity, "打开浏览器失败", Toast.LENGTH_SHORT).show() }
                    }
                }
                coolapkRow.addView(TextView(this).apply {
                    text = "酷安 ID：@菜鸟_曾经的天明"; textSize = 12f; setTextColor(C_CY)
                    typeface = Typeface.DEFAULT_BOLD
                    setPadding(0, 0, pad(6), 0)
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                coolapkRow.addView(TextView(this).apply {
                    text = "主页 ›"; textSize = 11.5f; setTextColor(C_CY)
                })
                devCard.addView(coolapkRow)
                // QQ 讨论组行：整行可点，直接拉起 QQ 客户端进群（透明底企鹅图标）
                val qqRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, pad(10), 0, 0)
                    isClickable = true
                    setOnClickListener { openQqGroup() }
                }
                qqRow.addView(ImageView(this).apply {
                    setImageResource(R.drawable.qq_icon)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    contentDescription = "QQ讨论组"
                }, LinearLayout.LayoutParams(pad(28), pad(28)).apply { rightMargin = pad(9) })
                qqRow.addView(TextView(this).apply {
                    text = "QQ 讨论组"; textSize = 12f; setTextColor(C_CY)
                    typeface = Typeface.DEFAULT_BOLD
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                qqRow.addView(TextView(this).apply {
                    text = "加入 ›"; textSize = 11.5f; setTextColor(C_CY)
                })
                devCard.addView(qqRow)
                card.addView(devCard)

                val scroll = ScrollView(this).apply { addView(card) }
                AlertDialog.Builder(this)
                    .setView(scroll)
                    .setPositiveButton("确定", null)
                    .setCancelable(true)
                    .show()
            }
        }.start()
    }

    private fun useExistingIso(distro: LinuxDistros.Distro) {
        val iso = File(LinuxDistros.PUBLIC_ISO_DIR, distro.fileName)
        val path = if (iso.exists()) iso.absolutePath else (sp.getString(K_ISO, "") ?: "")
        sp.edit().putString(K_ISO, path).putString(K_DISTRO, distro.id).apply()
        current = distro
        metaName.text = "${distro.name} ${distro.edition}"
        setPhase(Phase.READY)
        Toast.makeText(this, "已设为安装光盘：${File(path).name}", Toast.LENGTH_SHORT).show()
    }

    // ---------------- 建盘 ----------------
    private fun showCreateDiskDialog() {
        val d = resources.displayMetrics.density
        val et = android.widget.EditText(this).apply {
            hint = "磁盘名称，如 linux-disk"; setText("linux-disk"); textSize = 16f
            setTextColor(C_TXT)
            setPadding((16 * d).toInt(), (14 * d).toInt(), (16 * d).toInt(), (14 * d).toInt())
        }
        val sizes = arrayOf("32 GB", "64 GB", "96 GB", "128 GB")
        var chosenSize = 64
        val sizeSpinner = android.widget.Spinner(this).apply {
            adapter = android.widget.ArrayAdapter(this@LinuxHomeActivity, android.R.layout.simple_spinner_dropdown_item, sizes)
            setSelection(1)
            onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: android.widget.AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    chosenSize = intArrayOf(32, 64, 96, 128)[pos]
                }
                override fun onNothingSelected(p: android.widget.AdapterView<*>?) {}
            }
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * d).toInt(), (16 * d).toInt(), (20 * d).toInt(), (8 * d).toInt())
            addView(TextView(this@LinuxHomeActivity).apply { text = "名称"; textSize = 13f; setTextColor(C_SUB) })
            addView(et)
            addView(TextView(this@LinuxHomeActivity).apply {
                text = "容量（真实 qcow2 稀疏盘，实际占用更小）"; textSize = 13f; setTextColor(C_SUB)
                setPadding(0, (14 * d).toInt(), 0, (4 * d).toInt())
            })
            addView(sizeSpinner)
        }
        AlertDialog.Builder(this)
            .setTitle("新建安装盘").setView(box)
            .setPositiveButton("创建") { _, _ ->
                doCreateDisk(et.text.toString().ifBlank { "linux-disk" }, chosenSize, false)
            }
            // 首次装机：建盘后直接挂 ISO + 空盘启动安装
            .setNeutralButton("创建并启动安装") { _, _ ->
                doCreateDisk(et.text.toString().ifBlank { "linux-disk" }, chosenSize, true)
            }
            .setNegativeButton("取消", null).show()
    }

    /** 建盘；launchAfter=true 且已有 ISO 时，建好后直接启动安装。 */
    private fun doCreateDisk(name: String, sizeGB: Int, launchAfter: Boolean) {
        Toast.makeText(this, "正在创建 $sizeGB GB 安装盘…", Toast.LENGTH_SHORT).show()
        Thread {
            val r = GunyahManager.createQcow2Disk(this, name, sizeGB)
            ui.post {
                if (isFinishing || isDestroyed) return@post
                r.fold(
                    onSuccess = { path ->
                        sp.edit().putString(K_TARGET, path).apply()
                        metaHint.text = "安装盘：${File(path).name}"
                        metaHint.visibility = View.VISIBLE
                        syncHintCard()
                        Toast.makeText(this, "安装盘已创建：$path", Toast.LENGTH_LONG).show()
                        if (launchAfter) {
                            if (sp.getString(K_ISO, "").isNullOrBlank()) {
                                Toast.makeText(this, "请先在「当前镜像」卡片选择/下载 ISO", Toast.LENGTH_LONG).show()
                            } else {
                                startInstall()
                            }
                        }
                    },
                    onFailure = { e -> AlertDialog.Builder(this).setTitle("建盘失败").setMessage(e.message ?: "未知错误").setPositiveButton("确定", null).show() },
                )
            }
        }.start()
    }

    private fun stopVm() {
        Thread {
            val (ok, msg) = GunyahManager.stop(this@LinuxHomeActivity)
            ui.post {
                Toast.makeText(this@LinuxHomeActivity, if (ok) "已停止" else "停止: $msg", Toast.LENGTH_SHORT).show()
                if (ok) setPhase(if (sp.getString(K_ISO, "").isNullOrBlank()) Phase.IDLE else Phase.READY)
            }
        }.start()
    }

    // ---------------- 启动链（原样保留） ----------------
    /**
     * root 下判断文件是否真实存在：/sdcard 与 /storage/emulated/0 都映射到 /data/media/0。
     * v3.0.11：从 startBootOnHome 的局部函数提取为成员方法，供 startInstall 提前校验安装盘/ISO。
     */
    private fun pathExists(p: String): Boolean {
        if (p.isBlank()) return false
        val rp = when {
            p.startsWith("/sdcard/") -> "/data/media/0/" + p.removePrefix("/sdcard/")
            p.startsWith("/storage/emulated/0/") -> "/data/media/0/" + p.removePrefix("/storage/emulated/0/")
            else -> p
        }
        return try {
            com.gunyah.andnuxvm.core.RootShell
                .exec("test -f '${rp.replace("'", "'\\''")}' && echo OK", timeoutMs = 5000)
                .stdout.contains("OK")
        } catch (t: Throwable) { false }
    }

    private fun startInstall(skipDiskCheck: Boolean = false) {
        val iso = sp.getString(K_ISO, "") ?: ""
        if (iso.isBlank()) { Toast.makeText(this, "请先下载 ISO 或选择已有镜像", Toast.LENGTH_SHORT).show(); return }
        // v3.0.11：ISO 记录还在但文件已丢失 → 清掉并回到选镜像，别等到后台才硬拦截。
        if (!pathExists(iso)) {
            sp.edit().remove(K_ISO).apply()
            setPhase(Phase.IDLE)
            showDistroDialog()
            Toast.makeText(this, "镜像 ISO 已丢失，请重新下载或导入", Toast.LENGTH_LONG).show()
            return
        }

        val target = sp.getString(K_TARGET, "") ?: ""
        if (target.isBlank()) {
            Toast.makeText(this, "未检测到安装盘，请先新建安装盘", Toast.LENGTH_SHORT).show()
            showCreateDiskDialog()
            return
        }
        // v3.0.11：安装盘记录还在但文件已丢失 → 自动用原文件名重建（默认 64G）再继续启动，
        // 而不是等后台 startBootOnHome 检测后直接 fail 拦截。
        if (!skipDiskCheck && !pathExists(target)) {
            val diskName = File(target).name
            Toast.makeText(this, "安装盘 $diskName 已丢失，正在自动重建…", Toast.LENGTH_SHORT).show()
            Thread {
                val r = GunyahManager.createQcow2Disk(this@LinuxHomeActivity, diskName, 64)
                ui.post {
                    if (isFinishing || isDestroyed) return@post
                    r.fold(
                        onSuccess = { path ->
                            sp.edit().putString(K_TARGET, path).apply()
                            metaHint.text = "安装盘：${File(path).name}"
                            metaHint.visibility = View.VISIBLE
                            // skipDiskCheck=true：刚建好的盘直接信任，避免路径映射差异导致反复重建。
                            startInstall(skipDiskCheck = true)
                        },
                        onFailure = {
                            sp.edit().remove(K_TARGET).apply()
                            Toast.makeText(this@LinuxHomeActivity, "自动重建失败，请手动新建安装盘", Toast.LENGTH_LONG).show()
                            showCreateDiskDialog()
                        },
                    )
                }
            }.start()
            return
        }

        val diag = runCatching { GunyahManager.checkToolchain(this) }.getOrNull()
        if (diag != null && !diag.ok) {
            Toast.makeText(this, "工具链未就绪，正在补齐，请稍后重试", Toast.LENGTH_SHORT).show()
            Thread { runCatching { GunyahManager.ensureToolchain(this) } }.start()
            return
        }

        val cfg = GunyahManager.loadConfig(this).apply {
            name = "linux_install"; memMB = 5120; cpus = 4
            resolution = "720x1584"; displayMode = "simplefb"; displayBackend = "android"
            // v3.0.26：SM8650 上 pseudo 模式在 >2GB 的 guest RAM 共享时会被 SCM 拒绝
            // （dmesg: qcom_scm Assign memory protection call failed -22），实测 without
            // 模式 5120MB 可正常从盘引导，故 Linux 固定用 without。
            prot = "without"
            pciUseToolchainCrosvm = true; audio = true; gpu = false
            cdRom = iso; bootDisk = target; bootDiskRo = false
            systemDisk = ""; dataDisk = ""; bootOrder = "disk"
        }
        GunyahManager.saveConfig(this, cfg)
        startBootOnHome()
    }

    private fun startBootExisting() {
        val booted = sp.getString(K_BOOTED, "").takeUnless { it.isNullOrBlank() } ?: sp.getString(K_TARGET, "")
        if (booted.isNullOrBlank()) { Toast.makeText(this, "请先完成安装，或新建/选择系统盘", Toast.LENGTH_SHORT).show(); return }
        val cfg = GunyahManager.loadConfig(this).apply {
            name = "linux"; memMB = 5120; cpus = 4
            resolution = "720x1584"; displayMode = "simplefb"; displayBackend = "android"
            // v3.0.26：见 startInstall —— Linux 走 without（pseudo 在 5GB 上必挂 -22）
            prot = "without"
            pciUseToolchainCrosvm = true; audio = true; gpu = false
            cdRom = ""; bootDisk = ""; systemDisk = booted; systemDiskRo = false
            dataDisk = ""; bootOrder = "disk"
        }
        GunyahManager.saveConfig(this, cfg)
        startBootOnHome()
    }

    /**
     * 无控制台启动：主界面进 STARTING（圈内显示秒数），后台下发启动脚本，
     * 并轮询 boot.log——检测到 UEFI 帧缓冲就绪即直接跳原生显示器；失败/超时回 READY。
     */
    private fun startBootOnHome() {
        if (!deviceSupported) {
            Toast.makeText(this, "此设备不支持 Gunyah 虚拟化，无法使用", Toast.LENGTH_LONG).show()
            return
        }
        if (sp.getBoolean(K_NEED_REBOOT, false)) {
            Toast.makeText(this, "请先重启手机使内核模块生效，再点「我已重启」", Toast.LENGTH_LONG).show()
            setPhase(Phase.NEED_REBOOT)
            return
        }
        // v3.0.8：每次重新开机启动 VM 都会经过 GRUB/UEFI，引导手势重置为开，
        // 进系统后由桌面操作自动关闭——全程无需手动切。
        getSharedPreferences("native_disp", Context.MODE_PRIVATE).edit()
            .putBoolean("fullscreen_mode", true)
            .putBoolean("grub_gesture_on", true)
            .apply()
        BootLaunchState.begin()
        val cfg = GunyahManager.loadConfig(this)
        runCatching {
            val priv = GunyahManager.privateDir(this)
            File(priv, "boot.log").writeText("")
            File(priv, com.gunyah.andnuxvm.core.BootLog.ROTATED_TAIL).delete()
        }
        bootStartAt = System.currentTimeMillis()
        bootPolling = true
        setPhase(Phase.STARTING)

        // ---- 后台下发启动（镜像检查 → 工具链 → start）----
        Thread {
            // v3.0.11：复用成员方法 pathExists（/sdcard → /data/media/0 映射），消除重复实现。
            val mainDisk = if (cfg.bootDisk.isNotBlank()) cfg.bootDisk else cfg.systemDisk
            when {
                mainDisk.isBlank() -> BootLaunchState.fail("未选择安装盘/系统盘")
                !pathExists(mainDisk) -> BootLaunchState.fail("安装盘文件不存在或已移动")
                cfg.cdRom.isNotBlank() && !pathExists(cfg.cdRom) -> BootLaunchState.fail("安装光盘 ISO 不存在或已移动")
                else -> {
                    val (tok, tmsg) = GunyahManager.ensureToolchain(this)
                    if (!tok) BootLaunchState.fail("工具链不齐 → $tmsg")
                    else {
                        val (ok, msg) = GunyahManager.start(this, cfg)
                        if (ok) BootLaunchState.launched() else BootLaunchState.fail(msg)
                    }
                }
            }
        }.start()

        // ---- 主界面轮询：更新秒数，检测 UEFI / 失败 / 超时 ----
        Thread {
            val logFile = File(GunyahManager.privateDir(this), "boot.log")
            val timeoutMs = 8 * 60 * 1000L
            while (bootPolling) {
                val elapsed = System.currentTimeMillis() - bootStartAt
                val txt = runCatching { if (logFile.exists()) logFile.readText(Charsets.UTF_8) else "" }.getOrDefault("")
                val uefiReady = txt.contains("检测到 uefi: UEFI 帧缓冲已就绪") ||
                    txt.contains("UEFI 帧缓冲已就绪")
                val crashed = txt.contains("启动失败") || txt.contains("[!!]") &&
                    (txt.contains("MEM_ACCEPT") || txt.contains("SHIM DIED") || txt.contains("gave up"))
                val preflightFail = BootLaunchState.failReason

                when {
                    uefiReady -> {
                        bootPolling = false
                        ui.post {
                            if (isFinishing || isDestroyed) return@post
                            // 安装模式：启动成功后把目标盘记为已引导
                            if (cfg.cdRom.isNotBlank()) {
                                sp.getString(K_TARGET, "")?.takeIf { it.isNotBlank() }
                                    ?.let { sp.edit().putString(K_BOOTED, it).apply() }
                            }
                            setPhase(Phase.RUNNING)
                            jumpToDisplay()
                        }
                        break
                    }
                    preflightFail != null || crashed || elapsed > timeoutMs -> {
                        bootPolling = false
                        val reason = preflightFail ?: if (elapsed > timeoutMs) "启动超时（8 分钟未进固件）" else "启动失败，请查看 boot.log"
                        ui.post {
                            if (isFinishing || isDestroyed) return@post
                            setPhase(Phase.READY)
                            Toast.makeText(this@LinuxHomeActivity, "启动失败：${reason.take(80)}", Toast.LENGTH_LONG).show()
                        }
                        break
                    }
                    else -> {
                        val sec = (elapsed / 1000).toInt()
                        ui.post {
                            if (isFinishing || isDestroyed || phase != Phase.STARTING) return@post
                            ringPct.text = "${sec}s"
                            // 环形进度随时间缓慢爬升（上限 90%），到 UEFI 后跳 100% 进显示器
                            ring.progress = minOf(90f, (8 + sec * 1.2f).toFloat())
                            ring.invalidate()
                        }
                    }
                }
                Thread.sleep(400)
            }
        }.start()
    }

    /** 取消启动：停轮询 + 停止 VM + 回到 READY。 */
    private fun cancelBoot() {
        bootPolling = false
        setPhase(Phase.READY)
        Thread { runCatching { GunyahManager.stop(this@LinuxHomeActivity) } }.start()
        Toast.makeText(this, "已取消启动", Toast.LENGTH_SHORT).show()
    }

    /** 直接进原生显示器（复刻 BootActivity.jumpDisplay）。 */
    private fun jumpToDisplay() {
        if (isFinishing || isDestroyed) return
        val cfg = GunyahManager.loadConfig(this)
        ConfigHolder.last = cfg.resolution.lowercase().replace('×', 'x').replace('*', 'x').let { r ->
            val w = r.substringBefore('x').toIntOrNull() ?: 720
            val h = r.substringAfter('x', "1584").toIntOrNull() ?: 1584
            Pair(w, h)
        }
        startActivity(Intent(this, VmDisplayActivity::class.java))
    }

    // ---------------- 下载状态广播 ----------------
    private fun registerDownloadReceiver() {
        dlReceiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent?.action != LinuxIsoDownloadService.ACTION_STATE) return
                val phaseS = intent.getStringExtra("phase") ?: ""
                val pct = intent.getIntExtra("percent", 0)
                val msg = intent.getStringExtra("phaseMsg") ?: ""
                val err = intent.getStringExtra("error") ?: ""
                val path = intent.getStringExtra("path") ?: ""
                when (phaseS) {
                    "downloading", "publishing" -> {
                        if (phase != Phase.DOWNLOADING) setPhase(Phase.DOWNLOADING)
                        ring.progress = pct.toFloat(); ring.invalidate()
                        ringPct.text = "$pct%"
                        ringSub.text = msg.ifBlank { "8 线程下载中" }
                    }
                    "done" -> {
                        if (path.isNotBlank()) sp.edit().putString(K_ISO, path).apply()
                        current?.let { sp.edit().putString(K_DISTRO, it.id).apply(); metaName.text = "${it.name} ${it.edition}" }
                        setPhase(Phase.READY)
                        Toast.makeText(this@LinuxHomeActivity,
                            "下载完成，已存到 /sdcard/AndnuxVM 并设为安装光盘\n$path", Toast.LENGTH_LONG).show()
                    }
                    "cancelled" -> {
                        setPhase(Phase.IDLE)
                    }
                    "failed" -> {
                        failMsg = err.ifBlank { "镜像下载失败" }; failKind = "iso"
                        failDistro = current
                        setPhase(Phase.DL_FAILED)
                        Toast.makeText(this@LinuxHomeActivity, "下载失败：$failMsg（点圈圈重试）", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
        val f = IntentFilter(LinuxIsoDownloadService.ACTION_STATE)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(dlReceiver, f, Context.RECEIVER_NOT_EXPORTED)
        else registerReceiver(dlReceiver, f)

        // 工具链下载状态：联动主界面环形圈 + 底部状态行 + 首次下载后提示重启
        tcReceiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent?.action != ToolchainService.ACTION_STATE) return
                val pct = intent.getIntExtra("percent", 0)
                val m = intent.getStringExtra("msg") ?: ""
                val ok = intent.getBooleanExtra("ok", false)
                val running = intent.getBooleanExtra("running", false)
                if (!deviceSupported) return // 不支持的设备不响应工具链状态

                if (ok) {
                    // 下载完成（ok 优先，避免服务 running=true 时提前报完成导致圈卡100%）
                    toolStatus.visibility = View.VISIBLE
                    toolStatus.text = "✓ 工具链与内核模块已就绪"
                    // 仅首次装模块才提示重启；模块已存在则直接回到就绪态
                    val needReboot = intent.getBooleanExtra("need_reboot", ToolchainService.needReboot)
                    sp.edit().putBoolean(K_NEED_REBOOT, needReboot).apply()
                    if (needReboot) setPhase(Phase.NEED_REBOOT) else restorePhase()
                } else if (running) {
                    // 下载中：环形圈显示百分比；底部状态行隐藏，避免进度重复
                    if (phase != Phase.TOOLCHAIN_DL) {
                        lastToolPhase = phase
                        setPhase(Phase.TOOLCHAIN_DL)
                    }
                    ring.progress = pct.toFloat(); ring.invalidate()
                    ringPct.text = "$pct%"
                    ringSub.text = "内核模块 · crosvm · 固件"
                    toolStatus.visibility = View.GONE
                } else {
                    toolStatus.visibility = View.VISIBLE
                    toolStatus.text = "⚠ $m（点此重试）"
                    // 下载失败：进入失败态，圈圈显示「点击重试」（点圈圈或下方按钮均可重试）
                    failMsg = m; failKind = "toolchain"
                    if (phase == Phase.TOOLCHAIN_DL || phase == Phase.IDLE) setPhase(Phase.DL_FAILED)
                }
            }
        }
        val tf = IntentFilter(ToolchainService.ACTION_STATE)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(tcReceiver, tf, Context.RECEIVER_NOT_EXPORTED)
        else registerReceiver(tcReceiver, tf)
    }

    override fun onDestroy() {
        runCatching { dlReceiver?.let { unregisterReceiver(it) } }
        runCatching { tcReceiver?.let { unregisterReceiver(it) } }
        super.onDestroy()
    }

    // ---------------- 环形进度 View ----------------
    private class RingView(ctx: Context, private val night: Boolean) : View(ctx) {
        var progress = 0f
        private val sw = 7 * ctx.resources.displayMetrics.density
        private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = sw
            color = Color.parseColor(if (night) "#2A3442" else "#E7EDF4")
        }
        private val fg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = sw; strokeCap = Paint.Cap.ROUND
        }
        override fun onDraw(c: Canvas) {
            val cx = width / 2f; val cy = height / 2f
            if (width <= 0) return
            if (fg.shader == null) {
                fg.shader = LinearGradient(0f, 0f, width.toFloat(), height.toFloat(),
                    Color.parseColor(if (night) "#4FB0F5" else "#2E9FE0"),
                    Color.parseColor(if (night) "#6F8FF0" else "#6E8CE6"), Shader.TileMode.CLAMP)
            }
            val r = kotlin.math.min(cx, cy) - sw
            c.drawCircle(cx, cy, r, bg)
            if (progress > 0f) {
                c.drawArc(cx - r, cy - r, cx + r, cy + r, -90f, 360f * progress / 100f, false, fg)
            }
        }
    }

    // ---------------- UI 工具 ----------------
    private val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    private val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

    private fun cardParams(left: Float, top: Float, right: Float, bottom: Float = 0f): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(MATCH, WRAP).apply {
            val d = resources.displayMetrics.density
            leftMargin = (left * d).toInt(); topMargin = (top * d).toInt()
            rightMargin = (right * d).toInt(); bottomMargin = (bottom * d).toInt()
        }

    private infix fun Int.to(other: Int): LinearLayout.LayoutParams = LinearLayout.LayoutParams(this, other)

    private fun rounded(color: Int, radiusDp: Float, stroke: Int = Color.TRANSPARENT): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = resources.displayMetrics.density * radiusDp
            setStroke((resources.displayMetrics.density * 1.6f).toInt().coerceAtLeast(1), stroke)
        }

    private fun roundedGradient(colors: IntArray, radiusDp: Float): GradientDrawable =
        GradientDrawable().apply {
            this.colors = colors
            orientation = GradientDrawable.Orientation.TL_BR
            cornerRadius = resources.displayMetrics.density * radiusDp
        }
}
