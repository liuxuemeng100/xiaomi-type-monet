# 超级小爱输入法莫奈取色

LSPosed 模块：为小米超级小爱输入法（`com.xiaomi.type`）接入系统莫奈（Material You）动态取色，并把工具栏左上角四宫格图标换成 MI 字形。

当前版本：**v1.0.031**

## 功能

- **键盘莫奈取色**：键盘背景、按键、功能键、候选栏等跟随系统动态颜色（壁纸取色），换壁纸后下次打开键盘自动刷新。
- **剪贴板/常用语面板取色**：面板背景、卡片、胶囊标签同步莫奈配色。
- **回车键配色**：回车/发送键使用浅色容器色，与键盘整体协调。
- **工具栏 MI 图标**：左上角四宫格换成官方比例 MI 字形，颜色随工具栏图标色。

## 适配

- 超级小爱输入法 `com.xiaomi.type` 0.2.1789
- 剪切板与常用语 `com.miui.phrase` 5.7.4
- HyperOS，LSPosed（libxposed API 102）

输入法或剪贴板应用更新后，混淆类名可能变化，模块可能失效，需重新适配。深色模式未经充分测试。

## 安装

1. 安装 Release 中的 APK。
2. 在 LSPosed 中启用模块，作用域勾选 **超级小爱输入法** 和 **剪切板与常用语** 两项。
3. 强行停止超级小爱输入法，重新唤起键盘。

## 构建

手工构建（无 Gradle）：需要 JDK 17+、Android SDK build-tools（aapt2/d8/zipalign/apksigner）、libxposed API 102 的 api/service jar 放到 `libxposed/api-aar/classes.jar` 与 `libxposed/svc-aar/classes.jar`，并通过环境变量设置 `JAVA_HOME`、`ANDROID_HOME`、`KEYSTORE`、`KS_PASS` 后运行 `./build.sh`。

模块图标 PNG 未随源码仓库分发，自行构建时请在 `app/src/main/res/mipmap-*/ic_launcher.png` 放置图标，或移除 Manifest 中的图标引用。
