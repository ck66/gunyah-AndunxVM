# AndnuxVM

> 在安卓手机上，用高通 Gunyah 虚拟化 + crosvm 运行 **Linux ARM64** 的启动器。
> 从 GunyahLauncher 中独立出来的 Linux 专用 APP，包名与仓库均与 Gunyah 分开。

选择发行版 → 下载/导入镜像 → 建 qcow2 安装盘 → 原生显示安装 → 从盘启动，全流程在手机内完成。

- **包名**：`com.gunyah.andnuxvm`
- **当前版本**：`3.0.10`（versionCode 38）
- **架构**：仅 `arm64-v8a`
- **最低安卓版本**：Android 9（API 28）
- **ROOT**：必需（用于 crosvm、内核模块、大页内存）

---

## 一、功能一览

### 1. 在线镜像下载
- 支持 Ubuntu / Debian / deepin / openEuler / Fedora / Kali / Arch 等 ARM64 发行版，含最新版与历史版本。
- GitHub 直连 + `ghfast.top` 国内加速，多分片并发、断点续传。
- 无进展看门狗自动重连，切换版本会取消旧任务并按「代次」隔离，不会卡在旧进度。
- 进度、网速、剩余时间实时显示；失败点圈圈可续传重试。

### 2. 导入本地镜像
- 用内置文件管理器选择本地 `.iso`，直接挂载为安装光盘，无需搬运。

### 3. qcow2 安装盘
- 用 `qemu-img` 创建空白 qcow2 稀疏盘（支持快照、实际占用更小）。
- 自定义磁盘名称与容量；同名磁盘复用，不重复创建。

### 4. 原生显示与输入
- crosvm 原生显示，三种输入模式：
  - **触摸板**（默认）：整块屏当触摸板，单指移动光标、轻点左键、长按 620ms 右键菜单、双指滚轮、双指轻点唤醒输入法、三指轻点右键。
  - **多点触控**：把触摸事件原样转发给 guest，适合触控系统。
  - **绝对点按**：手指落点即光标落点，单指长按右键。
- 引导阶段专用手势：上下滑选 GRUB 项目、长按 1.1 秒回车确认；进入系统后自动关闭，全程静默、无提示无开关入口。
- 左侧边缘停留唤醒键盘；短按仍补发给 guest，不影响 guest 输入法最左列按钮。
- 软件光标箭头，大小与灵敏度可调。

### 5. 其它
- 夜间模式跟随宿主机系统切换。
- 内核模块 / 大页内存检测与一键处理（与 GunyahLauncher 共用 `/data/adb/modules`）。
- 运行状态与内存占用实时检测，内存不足自动降档并如实显示。
- 首次进入弹出使用说明，工具条可随时再开。

---

## 二、文件保存位置

均为普通目录，文件管理器可直接访问：

| 类型 | 路径 |
|---|---|
| ISO 镜像 | `/sdcard/AndnuxVM/disks/ISO/` |
| qcow2 安装盘 | `/sdcard/AndnuxVM/disks/` |

---

## 三、构建

```bash
# 1. 准备签名（签名私钥不随源码发布）
cp gradle.properties.example gradle.properties
# 编辑 gradle.properties 填入自己的签名密码
# 把签名私钥放到 keystore/release.jks

# 2. 编译
./gradlew assembleRelease
# 产物：app/build/outputs/apk/release/app-release.apk
```

签名配置缺失时仍可编译 debug；`assembleRelease` 需要 `keystore/release.jks` 与 `RELEASE_*` 属性。

---

## 四、与 GunyahLauncher 的关系

| | GunyahLauncher | AndnuxVM |
|---|---|---|
| 包名 | `com.gunyah.launcher` | `com.gunyah.andnuxvm` |
| 定位 | Windows 11 ARM64 / PE / vmpkg 一体化 | Linux ARM64 专用 |
| 仓库 | `crosvm-gunyah-tm` | 本仓库（独立） |
| 签名 | 相同 | 相同（可共存） |

两者共用底层 crosvm / Gunyah 工具链与内核模块，但 APP、包名、仓库、数据目录各自独立。

---

## 五、下载

- 安装包：本仓库 `releases/` 目录，或 GitHub Releases 页面。
- 版本更新会同步发布在 Releases。
