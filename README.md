<p align="center"><img src="docs/icon.svg" alt="OPlusCanvas 图标" width="104" height="104"></p>
<h1 align="center">OPlusCanvas</h1>
<p align="center"><strong>ColorOS设备空间换图</strong></p>
<p align="center">
  <a href="#从源码构建"><img src="docs/badges/java.svg" alt="Java 17"></a>
  <a href="#兼容性"><img src="docs/badges/android.svg" alt="Android 17"></a>
  <a href="#兼容性"><img src="docs/badges/coloros.svg" alt="ColorOS 17"></a>
  <a href="#兼容性"><img src="docs/badges/xposed.svg" alt="Legacy Xposed API 82"></a>
  <a href="LICENSE"><img src="docs/badges/license.svg" alt="Apache 2.0"></a>
</p>

一个用于 ColorOS「设备空间」的 Xposed 模块。可以为每台蓝牙设备分别设置首页卡片图和详情大图，同型号设备也能使用不同图片。

## 功能

- 从设备空间首页同步设备卡片，显示设备名称、类型和可识别的连接状态。
- 独立设置卡片图和详情大图，两种图片都能恢复为系统默认。
- 从系统文件选择器多选图片，逐张存入本地图片池，可预览和复用。支持系统可解码的格式，包含常见 PNG、JPEG、WebP 和 8 位 AVIF。
- 首次同步后，设备空间可从本地副本读取已选图片和设置。详情图在完成加载后显示，避免打开面板时先露出原图。

## 兼容性

OPlusCanvas 0.1.5 支持以下「设备空间」版本。模块作用域只需勾选「设备空间」（`com.heytap.mydevices`）。

| 设备空间版本 | 版本代码 | 兼容的 OPlusCanvas 正式版 |
| --- | --- | --- |
| `17.25.30` | `1725030` | `0.1.5` |
| `17.25.20` | `1725020` | `0.1.4`、`0.1.5` |

- 适配基线为一加 13T（`PKX110`）和 ColorOS 17。需要支持 Legacy Xposed API 的 LSPosed 兼容框架，已在 Vector 上验证。
- 模块包名为 `io.github.thank_cs.devicecanvas`。通用蓝牙设备和部分合作品牌支持详情换图，厂商自定义面板可能使用独立布局。

系统升级后若换图失效，可在 LSPosed 或 Vector 日志中查找 `OPlusCanvas: unsupported host version`。后面的数字是设备空间的版本代码，可与上表核对。

## 使用

1. 从 [GitHub Releases](https://github.com/tHank-CS/OPlusCanvas/releases/latest) 下载并安装 APK，在 LSPosed 或 Vector 中启用 **OPlusCanvas**，勾选「设备空间」。
2. 启用模块或覆盖安装新版后，先打开一次 OPlusCanvas，再到系统应用管理中强行停止「设备空间」。从控制中心重新打开设备空间首页，返回模块查看同步列表。首次同步时也可点击 **跳转设备空间**。
3. 选择设备，点击 **换卡片图** 或 **换详情大图**，从图片池选用现有图片或导入新图片。
4. 返回设备空间查看效果。每个入口都可以选择 **使用系统默认图**。

推荐使用透明 PNG，卡片图 `512 × 512` 像素，详情大图 `800 × 800` 像素。导入后以 PNG 存在本机，超过 `1024` 像素的最长边会等比缩小。

从早期测试包切换时，请先停用旧模块，再为 OPlusCanvas 开启作用域并重新导入图片和配置。Android 将两个包名视为独立应用。

## 从源码构建

准备 Windows、PowerShell 7、JDK 17 或更高版本，以及 Android SDK Platform 36 和 Build Tools `37.0.0`。设置 `JAVA_HOME` 和 `ANDROID_HOME`，然后在仓库根目录运行下列命令。

```powershell
pwsh -File .\Build.ps1
```

脚本会从 Xposed API 的 Maven 地址获取 API 82，核对 SHA-256，并仅将其作为编译依赖。构建会运行两组 JVM 测试、对齐 APK 并校验签名。产物位于 `build/` 下的独立构建目录。

默认构建使用本地测试签名。正式发布时可通过 `-KeyStore` 和 `-KeyAlias` 指定发布密钥，通过 `OPLUSCANVAS_SIGNING_PASSWORD` 环境变量提供密码。为支持覆盖更新，请为同一包名保留同一份发布签名。

## 反馈

欢迎在 [Issues](https://github.com/tHank-CS/OPlusCanvas/issues) 反馈。请附上机型、ColorOS 版本、设备空间版本、蓝牙设备类型，以及问题发生在首页卡片或详情浮层。

## 许可证

源码、构建脚本、文档和模块图标均采用 [Apache License 2.0](LICENSE) 开源。
