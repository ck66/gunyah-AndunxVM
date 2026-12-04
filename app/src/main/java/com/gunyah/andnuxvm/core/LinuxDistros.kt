package com.gunyah.andnuxvm.core

/**
 * Linux 发行版 ARM64 官方安装镜像目录（v2：支持最新版 + 历史版本）。
 *
 * 两级结构：[families] 是发行版族，[ALL] 是每个族下的具体版本（每版一条真实直链）。
 * 所有直链均用 8 线程并发 Range 压测通过（2026-12）。
 * 重要教训：华为云/中科大镜像对多线程 Range 会返回 418/429 反爬拦截，
 * 单线程 curl 探测正常但真机多线程下载直接失败，故 Ubuntu/Debian 回归官方源，
 * Fedora 用腾讯云（并发实测 8/8）。下载走 [LinuxIsoDownloader] 的
 * 8 线程 Range 分片续传，无需握手/签名。
 *
 * 说明：
 * - deepin 官方 cdimage.deepin.com/releases/ 从 23.1 起提供 arm64 官方社区版 ISO。
 * - UOS（统信）官方 ISO 不公开下载（iso.uniontech.com 是后台管理系统，需企业授权），
 *   故不列入下载列表；deepin 与 UOS 同根同源，deepin 社区版可作替代。
 * - Debian 同时提供 netinst（联网安装）与 DVD-1（离线完整包）。
 */
object LinuxDistros {

    /** 发行版族（第一级列表项）。 */
    data class Family(
        val id: String,
        val name: String,
        val colorHex: String,
        val note: String,
    )

    /** 具体版本（第二级列表项）。id 唯一的用旧值保证老存档兼容。 */
    data class Distro(
        val id: String,
        val family: String,
        val name: String,
        val edition: String,
        val url: String,
        val fileName: String,
        val sizeLabel: String,
        val badge: String,
        val note: String,
        val latest: Boolean = false,
    )

    /** 首页第一级：发行版族顺序（主流优先）。 */
    val families = listOf(
        Family("ubuntu", "Ubuntu", "#E95420", "桌面 / 服务器，新手首选"),
        Family("debian", "Debian", "#A80030", "稳定纯净，含离线完整 DVD"),
        Family("deepin", "deepin", "#2E9FE0", "国产桌面，官方 ARM64 版"),
        Family("openeuler", "openEuler", "#2F6FDE", "华为开源服务器系统"),
        Family("fedora", "Fedora", "#294172", "桌面/服务器，内核新适合尝鲜"),
        Family("kali", "Kali", "#557C3E", "安全渗透测试专用"),
        Family("arch", "Arch Linux", "#17A7C4", "ARM 版暂无官方 ISO（点开看说明）"),
    )

    /** 全部版本（第二级）。每个都是实测可达的真实直链。 */
    val ALL = listOf(
        // ---------------- Ubuntu ----------------
        Distro(
            id = "ubuntu_26041_desktop", family = "ubuntu", name = "Ubuntu",
            edition = "26.04.1 LTS Desktop", latest = true,
            url = "https://cdimage.ubuntu.com/releases/26.04.1/release/ubuntu-26.04.1-desktop-arm64.iso",
            fileName = "ubuntu-26.04.1-desktop-arm64.iso",
            sizeLabel = "≈ 3.90 GB", badge = "桌面版·最新",
            note = "最新 LTS 桌面版，GNOME 桌面装完即用。",
        ),
        Distro(
            id = "ubuntu_26041_server", family = "ubuntu", name = "Ubuntu",
            edition = "26.04.1 LTS Server", latest = true,
            url = "https://cdimage.ubuntu.com/releases/26.04.1/release/ubuntu-26.04.1-live-server-arm64.iso",
            fileName = "ubuntu-26.04.1-live-server-arm64.iso",
            sizeLabel = "≈ 3.70 GB", badge = "服务器版·最新",
            note = "最新 LTS 服务器版，文本安装器，占用小。",
        ),
        Distro(
            id = "ubuntu_desktop", family = "ubuntu", name = "Ubuntu",
            edition = "24.04.5 LTS Desktop",
            url = "https://cdimage.ubuntu.com/releases/24.04.5/release/ubuntu-24.04.5-desktop-arm64.iso",
            fileName = "ubuntu-24.04.5-desktop-arm64.iso",
            sizeLabel = "≈ 3.70 GB", badge = "桌面版·历史",
            note = "上一代 LTS 桌面版，带 GNOME，装完直接进图形界面。",
        ),
        Distro(
            id = "ubuntu_server", family = "ubuntu", name = "Ubuntu",
            edition = "24.04.5 LTS Server",
            url = "https://cdimage.ubuntu.com/releases/24.04.5/release/ubuntu-24.04.5-live-server-arm64.iso",
            fileName = "ubuntu-24.04.5-live-server-arm64.iso",
            sizeLabel = "≈ 3.56 GB", badge = "服务器版·历史",
            note = "上一代 LTS 服务器版，文本安装器，稳定兼容性好。",
        ),
        Distro(
            id = "ubuntu_24043_desktop", family = "ubuntu", name = "Ubuntu",
            edition = "24.04.3 LTS Desktop",
            url = "https://cdimage.ubuntu.com/releases/24.04.3/release/ubuntu-24.04.3-desktop-arm64.iso",
            fileName = "ubuntu-24.04.3-desktop-arm64.iso",
            sizeLabel = "≈ 3.70 GB", badge = "桌面版·历史",
            note = "24.04 系列历史面版，适合复现旧环境。",
        ),
        Distro(
            id = "ubuntu_22045_server", family = "ubuntu", name = "Ubuntu",
            edition = "22.04.5 LTS Server",
            url = "https://cdimage.ubuntu.com/releases/22.04.5/release/ubuntu-22.04.5-live-server-arm64.iso",
            fileName = "ubuntu-22.04.5-live-server-arm64.iso",
            sizeLabel = "≈ 3.30 GB", badge = "服务器版·历史",
            note = "上一代 LTS，长期支持、生态兼容性好。",
        ),
        // ---------------- Debian ----------------
        Distro(
            id = "debian", family = "debian", name = "Debian",
            edition = "13.8.0 netinst", latest = true,
            url = "https://cdimage.debian.org/debian-cd/current/arm64/iso-cd/debian-13.8.0-arm64-netinst.iso",
            fileName = "debian-13.8.0-arm64-netinst.iso",
            sizeLabel = "≈ 703 MB", badge = "网络安装·最新",
            note = "体积最小的净安装镜像，装时联网拉包。干净、稳定。",
        ),
        Distro(
            id = "debian_dvd", family = "debian", name = "Debian",
            edition = "13.8.0 离线 DVD-1", latest = true,
            url = "https://cdimage.debian.org/debian-cd/current/arm64/iso-dvd/debian-13.8.0-arm64-DVD-1.iso",
            fileName = "debian-13.8.0-arm64-DVD-1.iso",
            sizeLabel = "≈ 3.90 GB", badge = "离线完整·最新",
            note = "离线完整安装包，装系统无需联网，适合无网环境。",
        ),
        Distro(
            id = "debian_1211_netinst", family = "debian", name = "Debian",
            edition = "12.11.0 netinst",
            url = "https://cdimage.debian.org/cdimage/archive/12.11.0/arm64/iso-cd/debian-12.11.0-arm64-netinst.iso",
            fileName = "debian-12.11.0-arm64-netinst.iso",
            sizeLabel = "≈ 640 MB", badge = "网络安装·历史",
            note = "上一代稳定版 bookworm 的维护版本，兼容性极佳。",
        ),
        // ---------------- deepin ----------------
        Distro(
            id = "deepin", family = "deepin", name = "deepin",
            edition = "25.3.0 社区版", latest = true,
            url = "https://cdimage.deepin.com/releases/25.3.0/arm64/deepin-desktop-community-25.3.0-arm64.iso",
            fileName = "deepin-desktop-community-25.3.0-arm64.iso",
            sizeLabel = "≈ 4.20 GB", badge = "桌面版·最新",
            note = "deepin 官方 ARM64 社区版，国产桌面环境，与 UOS 同根同源。",
        ),
        Distro(
            id = "deepin_2520", family = "deepin", name = "deepin",
            edition = "25.2.0 社区版",
            url = "https://cdimage.deepin.com/releases/25.2.0/arm64/deepin-desktop-community-25.2.0-arm64.iso",
            fileName = "deepin-desktop-community-25.2.0-arm64.iso",
            sizeLabel = "≈ 4.20 GB", badge = "桌面版·历史",
            note = "deepin 25 系列历史版本。",
        ),
        Distro(
            id = "deepin_231", family = "deepin", name = "deepin",
            edition = "23.1 社区版",
            url = "https://cdimage.deepin.com/releases/23.1/arm64/deepin-desktop-community-23.1-arm64.iso",
            fileName = "deepin-desktop-community-23.1-arm64.iso",
            sizeLabel = "≈ 4.00 GB", badge = "桌面版·历史",
            note = "deepin 23 系列经典版本，稳定性好。",
        ),
        // ---------------- openEuler ----------------
        Distro(
            id = "openeuler", family = "openeuler", name = "openEuler",
            edition = "24.03 LTS SP1 netinst", latest = true,
            url = "https://repo.openeuler.org/openEuler-24.03-LTS-SP1/ISO/aarch64/openEuler-24.03-LTS-SP1-netinst-aarch64-dvd.iso",
            fileName = "openEuler-24.03-LTS-SP1-netinst-aarch64-dvd.iso",
            sizeLabel = "≈ 855 MB", badge = "服务器·最新",
            note = "华为开源的中国原创服务器系统，ARM 原生支持好。",
        ),
        Distro(
            id = "openeuler_2203", family = "openeuler", name = "openEuler",
            edition = "22.03 LTS SP4 netinst",
            url = "https://repo.openeuler.org/openEuler-22.03-LTS-SP4/ISO/aarch64/openEuler-22.03-LTS-SP4-netinst-aarch64-dvd.iso",
            fileName = "openEuler-22.03-LTS-SP4-netinst-aarch64-dvd.iso",
            sizeLabel = "≈ 820 MB", badge = "服务器·历史",
            note = "上一代 LTS 维护版本，生产环境常用。",
        ),
        // ---------------- Fedora ----------------
        Distro(
            id = "fedora", family = "fedora", name = "Fedora",
            edition = "44 Workstation 桌面", latest = true,
            url = "https://mirrors.cloud.tencent.com/fedora/releases/44/Workstation/aarch64/iso/Fedora-Workstation-Live-44-1.7.aarch64.iso",
            fileName = "Fedora-Workstation-Live-44-1.7.aarch64.iso",
            sizeLabel = "≈ 2.20 GB", badge = "桌面版·最新",
            note = "GNOME 桌面的最新 Fedora，装完直接用图形界面。",
        ),
        Distro(
            id = "fedora_42_ws", family = "fedora", name = "Fedora",
            edition = "42 Workstation 桌面",
            url = "https://archives.fedoraproject.org/pub/archive/fedora/linux/releases/42/Workstation/aarch64/iso/Fedora-Workstation-Live-42-1.1.aarch64.iso",
            fileName = "Fedora-Workstation-Live-42-1.1.aarch64.iso",
            sizeLabel = "≈ 2.15 GB", badge = "桌面版·历史",
            note = "Fedora 42 归档桌面版。",
        ),
        Distro(
            id = "fedora_41", family = "fedora", name = "Fedora",
            edition = "41 Server",
            url = "https://archives.fedoraproject.org/pub/archive/fedora/linux/releases/41/Server/aarch64/iso/Fedora-Server-dvd-aarch64-41-1.4.iso",
            fileName = "Fedora-Server-dvd-aarch64-41-1.4.iso",
            sizeLabel = "≈ 2.60 GB", badge = "服务器·历史",
            note = "Fedora 41 归档服务器版。",
        ),
        // ---------------- Arch Linux ARM（无官方 ISO，如实说明）----------------
        Distro(
            id = "arch_arm_notice", family = "arch", name = "Arch Linux",
            edition = "ARM 版暂无 ISO",
            url = "", fileName = "",
            sizeLabel = "", badge = "暂不支持",
            note = "Arch 官方只提供 x86_64 ISO；Arch Linux ARM 只发布 tar.gz 根文件系统，无法挂光盘安装。",
        ),
        // ---------------- Kali ----------------
        Distro(
            id = "kali", family = "kali", name = "Kali",
            edition = "2026.3 Installer", latest = true,
            url = "https://mirrors.163.com/kali-images/kali-2026.3/kali-linux-2026.3-installer-arm64.iso",
            fileName = "kali-linux-2026.3-installer-arm64.iso",
            sizeLabel = "≈ 3.77 GB", badge = "渗透·最新",
            note = "安全渗透测试专用发行版，ARM64 官方安装镜像。",
        ),
        Distro(
            id = "kali_20244", family = "kali", name = "Kali",
            edition = "2024.4 Installer",
            url = "https://old.kali.org/kali-images/kali-2024.4/kali-linux-2024.4-installer-arm64.iso",
            fileName = "kali-linux-2024.4-installer-arm64.iso",
            sizeLabel = "≈ 3.60 GB", badge = "渗透·历史",
            note = "Kali 历史镜像归档版本。",
        ),
    )

    fun byId(id: String): Distro? = ALL.firstOrNull { it.id == id }

    /** 某发行版族下的全部版本（最新版在前）。 */
    fun byFamily(family: String): List<Distro> = ALL.filter { it.family == family }

    fun familyById(id: String): Family? = families.firstOrNull { it.id == id }

    /**
     * 用户可见的 ARM64 ISO 保存目录 —— sdcard 根目录下的普通目录（非 Android/data），
     * 任意文件管理器在「内部存储 → AndnuxVM → disks → ISO」即可直接找到、管理。
     */
    const val PUBLIC_ISO_DIR = "/sdcard/AndnuxVM/disks/ISO"
    const val REAL_ISO_DIR = "/data/media/0/AndnuxVM/disks/ISO"

    /** 用户可见的 qcow2 安装盘目录（与 ISO 同在 /sdcard/AndnuxVM/disks 下）。 */
    const val PUBLIC_DISK_DIR = "/sdcard/AndnuxVM/disks"
    const val REAL_DISK_DIR = "/data/media/0/AndnuxVM/disks"

    /** root 真实路径目录链，建 ISO/磁盘目录时逐级授权给 media_rw，保证 FUSE 视图可见可写。 */
    val APP_DIR_CHAIN = listOf(
        "/data/media/0/AndnuxVM",
        "/data/media/0/AndnuxVM/disks",
        REAL_ISO_DIR,
    )
}
