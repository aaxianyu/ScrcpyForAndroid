<!-- markdownlint-disable MD033 -->

# Scrcpy For Android-LLM



[miuzarte/ScrcpyForAndroid](https://github.com/miuzarte/ScrcpyForAndroid) 的增强分支

通过 ADB 连接 Android 设备，镜像其画面与声音，并支持通过触摸屏、键盘和鼠标进行控制

不需要 root 权限，也无需在被控设备上安装应用程序

> [!NOTE]
> 本项目基于 [miuzarte/ScrcpyForAndroid](https://github.com/miuzarte/ScrcpyForAndroid)，
>
> 本分支的包名与上游保持一致，但签名不一致，因此不可直接覆盖安装上游版本。

## 下载

> [releases](https://github.com/aaxianyu/ScrcpyForAndroid/releases)

| 架构 | 适用设备 |
| ---- | -------- |
| arm64-v8a | 绝大多数现代手机 |
| armeabi-v7a | 32 位 ARM 老设备 |
| universal | 不确定架构时选它，体积最大 |
| x86 / x86_64 | 模拟器 |

版本号带 `e` 后缀（如 `v0.7.2e`）的才是本分支的发布，不带后缀的是上游原版；预发布再带 `_preN`（如 `v0.7.3e_pre1`）。

> [!警告]
> **从旧版 0.5.x（0.5.4e）升级的用户请先卸载旧版，或清理应用数据后再安装。**
> 本分支基于上游 0.7.x 完全重写，旧的设置项、缓存结构与旧版不兼容，
> 旧版本直接覆盖安装后可能出现异常。清理数据会一并清掉设备列表与 ADB 授权，需要重新添加。
>
> 详见 [CHANGELOG.md](CHANGELOG.md) 的迁移说明。

## 功能

本分支基于上游 [miuzarte/ScrcpyForAndroid](https://github.com/miuzarte/ScrcpyForAndroid)，保留其全部能力，并加入以下增强功能。

### 上游已有功能

保留上游的调起本机输入法、剪贴板同步、低延迟音频、锁屏密码自动填充、多配置与设备绑定、自动连接与二维码配对、自动旋转、画中画、双向文件传输、ADB 终端、录制、悬浮球、所有应用、最近任务、截图和投屏参数设置等全部能力。

### 本分支新增与增强

- **应用管理**：应用安装、卸载、停用/启用、清除数据、APK 导出与批量操作，支持搜索、拼音排序、快速滚动和本地缓存。
- **应用对比**：双设备应用并排对比、版本更新检查、跨设备安装与导出，支持忽略版本更新。
- **文件管理增强**：重命名、移动、复制、删除、批量操作、文件预览、冲突处理和单文件导出后直接安装或打开。
- **实用工具**：独立工具页集中提供高级重启、屏幕 DPI/分辨率、无线调试、一键激活、设备信息、进程管理和熄屏待机。
- **连接与投屏增强**：局域网扫描、ADB 通知保活、预览卡点击进入全屏、投屏中快捷修改分辨率与 DPI。
- **交互增强**：MIUI 风格悬浮球、命令书签、密码自动填充后自动回车、可调 Snackbar 时长。
- **所有应用与最近任务增强**：置顶、搜索、图标显示、滚动条和最近任务图标。
- **其他**：关于页区分本分支与上游项目，更新检查跟踪本分支发布。

## 与上游同步

本分支不定期同步上游更新，当前基线为上游 `v0.7.3_pre1`。版本变化与详细记录见 [CHANGELOG.md](CHANGELOG.md)。

## 截图

**应用管理**

<img src="https://github.com/user-attachments/assets/951fb651-ee39-45d3-8346-5e1ed9b68ab6" height="300" alt="应用管理">
<img src="https://github.com/user-attachments/assets/1dce63e0-6207-4646-8b4a-eef7367db3d6" height="300" alt="应用详情">
<img src="https://github.com/user-attachments/assets/1d97ea77-f0d5-48ca-a017-ec2ace7ebf3c" height="300" alt="应用详情-更多菜单">
<img src="https://github.com/user-attachments/assets/faf09244-b146-451e-bfdb-ad418cc84cc7" height="300" alt="应用对比">
<img src="https://github.com/user-attachments/assets/c96349dc-16a3-4245-8dcd-e01f4ad660e7" height="300" alt="所有应用-置顶与搜索">

**实用工具**

<img src="https://github.com/user-attachments/assets/a9bfba66-341a-4f4f-b423-a2230354d5f3" height="300" alt="实用工具">
<img src="https://github.com/user-attachments/assets/7403e424-dab2-4f5a-b2de-c3d386843ddb" height="300" alt="一键激活">
<img src="https://github.com/user-attachments/assets/b9acef23-6aef-43b8-b089-0ea417da6b67" height="300" alt="设备信息">
<img src="https://github.com/user-attachments/assets/03b70758-f668-450d-ba63-49fc7c5e5970" height="300" alt="修改分辨率">

**连接与投屏**

<img src="https://github.com/user-attachments/assets/57ce0162-321b-4737-8086-a53ded6b204e" height="300" alt="局域网扫描">
<img src="https://github.com/user-attachments/assets/5f67f601-2a63-42df-8cdf-2cde5df70e40" height="300" alt="投屏时修改显示">

**交互**

<img src="https://github.com/user-attachments/assets/e474eaa0-d0d2-402e-964b-cfbab9a8dd8e" height="300" alt="投屏内悬浮球展开">
<img src="https://github.com/user-attachments/assets/c7da5d6c-365d-42b4-b60c-16d0ffecb337" height="300" alt="悬浮球排序">
<img src="https://github.com/user-attachments/assets/c20551b5-4965-45fc-a41f-d9179f4685d2" height="300" alt="命令书签">
<img src="https://github.com/user-attachments/assets/ac4c1a05-52bb-4396-bd87-2f316152356e" height="300" alt="密码自动回车">

> 截图来自 [issues/1](https://github.com/aaxianyu/ScrcpyForAndroid/issues/1)，点击图片可查看原图。

## 本分支已知问题

- 本分支由 AI 参与开发与维护，改动量大，遇到问题时请附上 logcat
- 应用管理、文件管理与工具页的部分操作依赖设备侧探针，个别 ROM 可能限制文件访问或 shell 命令的执行
- 文件预览最大支持 50 MB；替换同名目录会永久删除目标目录内的原有内容
- 本分支功能不保证在低版本 Android 设备（主控端或被控端为 Android 10 及以下）上可用


## Change Log

> [CHANGELOG.md](CHANGELOG.md)


## 常见问题
1. 为什么版本号后面有个 `e`
   - `e` 表示这是本分支（enhanced）的发布，与上游同号版本区分开
   - 应用内更新检查只看带 `e` 的 release，不会把上游版本当成新版

2. 能不能覆盖上游版本
   - 不可以，虽然包名一致，但签名与上游不一致。
   - 不能覆盖安装，也无法与上游共存

3. 连接容易断开
   - 在系统设置中调整本应用的电池策略
   - 后台保活需要通知权限；未授予通知权限时仍保留基础保活

## 构建

- JDK 21
- Android SDK (`compileSdk 37` / `buildTools 37.0.0`)
- Android NDK `30.0.16248370` (需要与 `libcxx` 一致)

```bash
git clone --recursive https://github.com/aaxianyu/ScrcpyForAndroid.git
cd ScrcpyForAndroid
./gradlew assembleDebug
```

已克隆但没有拉取子模块：

```bash
git submodule update --init --recursive
```

指定 ABI：

```bash
./gradlew assembleRelease -PabiList=arm64-v8a
```

发布签名走仓库根目录的 `.env`（`RELEASE_STORE_FILE` / `RELEASE_STORE_PASSWORD` /
`RELEASE_KEY_ALIAS` / `RELEASE_KEY_PASSWORD`），文件不入库；缺失时 release 变体不签名。

## 致谢

- 上游项目: [miuzarte/ScrcpyForAndroid](https://github.com/miuzarte/ScrcpyForAndroid)
- 界面组件: [YuKongA/miuix](https://github.com/compose-miuix-ui/miuix)

## License

[Apache License 2.0](LICENSE)
