# 在 Windows 上构建 ZLibClone 1.3.0

这个包是 **Android App 的完整源码**（Java + Android 原生 View，不使用 Gradle）。
源码本身能在 Windows 上打开和阅读；**编译出 APK 需要一个 Linux 环境**，因为 `tools/build.sh`
依赖 bash、`aapt2`、`zipalign`、`apksigner`、`zip` 这批命令行工具。

- 项目：`com.zlib.clone`，versionName 1.3.0 / versionCode 10，minSdk 21，targetSdk 33
- 语言：Java 8（`-source/-target 8`），零第三方依赖
- 产物：`build/ZLibClone.apk`

---

## 解压

ZIP 内含中文文件名，建议用 PowerShell 或 7-Zip 解压（Windows 资源管理器偶尔会把中文名解成乱码）：

```powershell
Expand-Archive -Path .\ZLibClone-1.3.0-source.zip -DestinationPath .\src
```

建议解压到较短路径（例如 `D:\src\ZLibClone-1.3.0`），避免路径过长。

## 推荐方案：WSL2（Ubuntu）里构建

Windows 10/11 自带 WSL2，最省事，和原构建环境一致。

1. 安装 WSL2 + Ubuntu（管理员 PowerShell，装完重启）：

   ```powershell
   wsl --install -d Ubuntu
   ```

2. 在 Ubuntu 里装依赖（一次性）：

   ```bash
   sudo apt update
   sudo apt install -y openjdk-17-jdk-headless zip aapt zipalign apksigner unzip
   ```

3. 安装 Android SDK（命令行工具即可，不需要 Android Studio）：

   ```bash
   sudo apt install -y sdkmanager   # 若源里没有，见下面「手动安装 SDK」
   sdkmanager "platforms;android-33" "build-tools;33.0.2"
   ```

   手动安装 SDK 的办法：下载 Google 的 `commandlinetools-win/linux` 包，解压后把
   `<sdk>/cmdline-tools/latest/bin` 加到 `PATH`，再执行上面的 `sdkmanager` 命令。

4. 构建（源码在 Windows 盘也能直接构建，路径是 `/mnt/d/src/ZLibClone-1.3.0`）：

   ```bash
   cd /mnt/d/src/ZLibClone-1.3.0
   export ANDROID_HOME=$HOME/Android/Sdk      # 改成你的 SDK 路径
   export PATH=$PATH:$ANDROID_HOME/build-tools/33.0.2
   bash tools/build.sh
   ```

   默认从 `/usr/bin` 找 `aapt2`、`zipalign`、`apksigner`，可以在命令前覆盖：

   ```bash
   AAPT2_BIN=/usr/bin/aapt2 \
   ZIPALIGN_BIN=/usr/bin/zipalign \
   APKSIGNER_BIN=/usr/bin/apksigner \
   D8_BIN=$ANDROID_HOME/build-tools/33.0.2/d8 \
   bash tools/build.sh
   ```

5. 结果：`build/ZLibClone.apk`。连上手机（USB 调试）后安装：

   ```bash
   adb install -r build/ZLibClone.apk
   ```

   没有 adb 时，把 APK 复制到 Windows 盘再传到手机安装：

   ```bash
   cp build/ZLibClone.apk /mnt/d/
   ```

## 原生 Windows 构建（不装 WSL，手工步骤）

`tools/build.sh` 是 bash 脚本，原生 Windows 不能直接跑（Git Bash 也缺 `zip`/`stat -c`）。
如果一定要用原生 Windows，只能按脚本逻辑手工执行，或自己把它改写成 PowerShell。
需要准备：JDK 17、Android SDK Platform 33、Build Tools 33.0.2。

把 `build.sh` 的 6 步翻译成命令（在源码根目录执行；路径尽量不含空格）：

```bat
mkdir build\gen build\classes build\dex
set SDK=C:\Android\Sdk
set BT=%SDK%\build-tools\33.0.2
set PLAT=%SDK%\platforms\android-33\android.jar
set APP=app\src\main

%BT%\aapt2 compile --dir %APP%\res -o build\res.zip
%BT%\aapt2 link -o build\base.apk -I %PLAT% --manifest %APP%\AndroidManifest.xml ^
  -R build\res.zip --java build\gen --min-sdk-version 21 --target-sdk-version 33 ^
  --version-code 10 --version-name 1.3.0 --auto-add-overlay
dir /s /b %APP%\java\*.java build\gen\*.java > build\sources.txt
javac -source 8 -target 8 -encoding UTF-8 -bootclasspath %PLAT% -classpath %PLAT% ^
  -d build\classes @build\sources.txt
dir /s /b build\classes\*.class > build\classes.txt
%BT%\d8 --lib %PLAT% --min-api 21 --output build\dex @build\classes.txt
copy build\base.apk build\unsigned.apk
:: 用 7-Zip 或 PowerShell 把 build\dex\classes.dex 以「不压缩」方式加进 unsigned.apk
%BT%\zipalign -f 4 build\unsigned.apk build\aligned.apk
%BT%\apksigner sign --ks tools\zlibclone.jks --ks-pass pass:zlibclone ^
  --key-pass pass:zlibclone --out build\ZLibClone.apk build\aligned.apk
```

两个容易踩的坑：
- 加 `classes.dex` 的那一步必须在 `zipalign` **之前**完成，且之后不能再改 APK，否则对齐失效。
- `apksigner` 必须用 Build Tools 里的版本（`%BT%\apksigner.bat`），别用系统里其它版本。

## 签名说明

`tools/zlibclone.jks` 是项目自带的**本地开发签名**（storepass / keypass 都是 `zlibclone`，
别名 `zlibclone`），仅用于开发测试。删除它后 `build.sh` 会自动重新生成一个，但新证书和
官方发布的 APK 不一致，不能覆盖安装。正式分发请换成你自己的签名。

## 可选：跑回归测试

需要 Python 3 + JDK（在 WSL 里就行，不需要联网或真实账号）：

```bash
python3 tools/test_batch1.py
python3 tools/test_probe.py
```

## 包内目录

```
ZLibClone-1.3.0/
├── app/src/main/            源码：java/（30 个类）、res/（布局、图标、样式）、AndroidManifest.xml
├── tools/build.sh           构建脚本（无 Gradle）
├── tools/test_batch1.py     离线单元回归测试
├── tools/test_probe.py      服务器探活回归测试（1.3.0 新增）
├── tools/webtest/           网页分类解析的调试工具
├── tools/zlibclone.jks      本地开发签名
├── mock/mock_server.py      本地 Mock 服务（不要用真实账号）
├── README.md / SPEC.md / TECHNICAL_NOTES.md / CHANGELOG.md / DESIGN_UI.md
├── 分类UI设计逻辑说明.md / 分类UI改造-变更说明.md / 分类UI改造-v1.2.0.diff
└── BUILD-ON-WINDOWS.md      本文件
```

`build/`（编译产物）和 `.git/`（Git 历史）没有打包进来；需要的话我可以另外导出。
