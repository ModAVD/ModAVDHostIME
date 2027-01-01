# ModAVDHostIME：ModAVD 宿主输入法（org.modavd.ime）

**简体中文** | [English](README.en.md)

<!-- README.md 和 README.en.md 逐节对应：改了其中一份，请在同一个 PR 里把另一份也改了。 -->

装在 [ModAVD](https://github.com/ModAVD/ModAVD) 安卓实例里的无界面输入法。它把安卓里的输入焦点和光标位置告诉 ModAVD，
ModAVD 窗口在「文字模式」下把 Windows 输入法打出的文字（中文、AltGr 组合键、死键都行）和编辑键发回来，
由它经 `InputConnection` 交给当前编辑框。管理器的「手机访问」和自动化工具用的截图库 [ModAVDExtras](https://github.com/ModAVD/ModAVDExtras) 也用它输入文字，可以和窗口同时连着。

- 不显示任何输入界面；**不覆写** `onKeyDown` / `onKeyUp` / `onKeyMultiple` / `onKeyLongPress`，物理按键和
  `adb shell input` 注入照旧直达应用（游戏和自动化都靠这个）。
- 宿主没有连上时不崩、不忙等。
- 不申请任何权限，不存任何数据。minSdk 30、targetSdk 34。许可 AGPL-3.0-or-later。

ModAVD 实例（Android 17）用客体里的抽象本地套接字 `modavd_ime`，窗口程序 fishtank、管理器和截图库经实例专用的 adb 连接它。
安卓 14 老实例用 goldfish 管道 `modavd_ime`。两种通道共用 [v1 协议](docs/protocol-v1.md#连接)。

要看文字模式的状态，用实例专用的 adb 做好转发，再运行 `python scripts/ime_socket_probe.py <端口>`，参数示例见脚本开头。

使用说明和参与开发的说明在 ModAVD 文档站：[宿主输入法](https://modavd.github.io/guide/changes#ime)、[开发：宿主输入法](https://modavd.github.io/develop/ime)。

## 要求

- 一台 ModAVD 实例。通道随 ModAVD 的整包提供。
- 客体 Android 11（API 30）以上；ModAVD 现在的实例是 Android 17。

## 版本

宿主输入法在本仓库独立编号和发布，ModAVD 整包按钉住的组件版本取发布附件，用户仍随整包安装。

- 标签是 `vX.Y.Z`。清单只保留开发版本；CI 按标签写 `versionName`，
  `versionCode = 主 × 10000 + 次 × 100 + 修订`（次、修订都小于 100；1.1.0 是 10100）。管理器按 `versionCode` 判断要不要升级。
- 有 `feat` 或 `remove` 时升第二位并把修订清零；只有 `fix` 或 `change` 时升第三位；第一位只在维护者决定时改。

## 随 ModAVD 分发

ModAVD 发布包带着 `components\modavd-ime.apk`，发版时在整包清单里记录 APK 的 SHA-256。ModAVD 管理器每次开机自动处理：

- 没装、已装的版本号（`versionCode`）比包里的旧，或版本号相同但内容和包里的不同（`base.apk` 的 SHA-256 不同）时装，不降级；
  读不出客体里 APK 的哈希时，版本号相同就当作已是最新；
- 新装后启用，并在同一份客体数据上只决定一次是否设成默认输入法：当时默认的还是镜像自带的键盘（或没设）才设成它，
  之后你切到别的输入法就不再改回来。

用 ModAVD 的发布包就不需要手动装。包里的 APK 用维护者的密钥签名，证书见[下文](#官方-apk-的签名证书)。
要一直用自己编的版本，把 `ime/AndroidManifest.xml` 的 `versionCode` 设得比发布包里的高；不高于它（包括相同）的话，管理器开机时会换回官方版本。

## 发版和核对

有写权限的人在组织仓库 `main` 的已合入提交上推新的 `vX.Y.Z` 标签就发版，不需要单独的改号 PR。发版前确认用户可见改动都带有 `changelog.d/` 中英说明。有新增（`feat`）或移除（`remove`）升第二位；只有修复（`fix`）或变更（`change`）升第三位；第一位只在维护者决定时升。

下面用 `vX.Y.Z` 表示新版本；替换后，从要发布的 `main` 提交运行（`origin` 指向组织仓库）：

```sh
git tag vX.Y.Z && git push origin vX.Y.Z
```

不要在网页上建草稿 Release 来造标签。CI 只接受指向 `main` 历史的标签，发布时沿用该标签，自动生成上一个标签以来新增的公告和 `SHA256SUMS.txt`。

`gh release create` 带附件时先建草稿再上传；若上传失败留下草稿，重跑前先删除草稿 Release，保留原 tag。

CI 从 tag 写入 `versionName` 和 `versionCode` 后，用固定工具链构建。`release/` 下的文件只作历史保留。先通过 tag 检查，再使用 `release-signing` 环境的密钥；只有签名步骤拿到相应 secret，用后清理临时文件，检查证书，并只上传签过的 `modavd-ime.apk`。

发版 workflow 发布后直接调用只读 `verify-release.yml`；由 GitHub Actions 的内置 token 发出 Release 不会另触发
`release: published`。独立发布事件仍可触发核对，也可以手动选已发布的 tag 重跑：

```sh
gh workflow run verify-release.yml --repo ModAVD/ModAVDHostIME --ref main -f tag=vX.Y.Z
```

核对时比较两份 APK 签名块之外的字节。把 tag 源码编出的 `aligned.apk` 用一次性 RSA-4096 密钥签名
（v1、v4 关，v2、v3 开；签名块 8192 字节），再用 `scripts/verify_release_apk.py` 比较 APK 条目与中央目录，
并核发布 APK 的 v3 验证、唯一签名者和正式证书。不能直接拿未签名的 `aligned.apk` 比：签名会改写条目对齐。

`scripts/release-local.ps1` 是 CI 不可用时的应急本机签名工具。维护者可以用
`-SignOnly -Commit <提交> -Version X.Y.Z -Out <输出 APK>`，并指定 `-FormalKeyStore`、`-FormalKeyAlias` 和
`-FormalKeyPassFile`。缺正式密钥时会报错，不生成替代密钥；此模式不创建 tag 或 Release。

常规 `ci.yml` 运行协议自测、Windows APK 构建和隐私扫描；构建和复现核对使用 Temurin 25.0.4.1+1、
build-tools 36.1.0、哈希钉住的 android-36 r2 和 `TZ=CET-1`。

## 官方 APK 的签名证书

- 证书 SHA-256：`d18cca3c1982149349f164d28e02490b2eb694e44d56834fa02a1062eb42e823`
- 证书主体 `CN=ModAVD`，RSA 4096。
- 核对：`apksigner verify --print-certs <apk>`，输出里的 `certificate SHA-256 digest` 要和上面的值一致。
- 自己编的 APK 用你自己的密钥签名，指纹和上面不同；安卓不允许用不同密钥签的包覆盖安装，换用前要先卸载
  （`adb -s emulator-<端口> uninstall org.modavd.ime`）再装。ModAVD 管理器遇到签名不同会自动先卸再装（这个输入法不存任何数据）。

## 目录

| 路径 | 内容 |
| --- | --- |
| `ime/` | 产品 APK：`HostImeService`（输入法服务）、`HostLink`（通道选择和收发）、`PipeTransport` 和 `LocalSocketTransport`（传输）、`HostProtocol`（帧编解码） |
| `ime/test/ProtocolTest.java` | 宿主 JVM 上的协议自测，期望值照规格手写成十六进制；`build.ps1` 打包前跑，CI 也跑 |
| `ime/test/TransportTest.java` | 在宿主 JVM 上用临时文件和内存流核对两种传输，覆盖拆包、粘包和断线 |
| `testapp/` | 测试 APK `org.modavd.ime.testapp`，不随产品分发 |
| `docs/protocol-v1.md`（中文）、`docs/protocol-v1.en.md`（英文） | 通道协议 v1 |
| `build.ps1` | 构建脚本（Windows，pwsh 7.2 以上） |
| `scripts/` | CI 的隐私扫描，发版和核对脚本 |
| `release/` | 历史版本的发布说明和 `SHA256SUMS.txt`；新版本的在 [Releases](https://github.com/ModAVD/ModAVDHostIME/releases) 里 |

## 构建

需要：

- Windows 和 PowerShell 7.2 以上（`pwsh`）；
- JDK 17 以上（维护者用 Temurin 25，`javac --release 17`）：设 `JAVA_HOME`、把 `javac` 放进 `PATH`，或用 `-JavaHome` 指定；
- Android SDK 的 `build-tools;36.1.0`（aapt2、aapt、d8、zipalign、apksigner）和 `platforms;android-36`（`android.jar`），
  可以用 SDK 自带的 `sdkmanager "build-tools;36.1.0" "platforms;android-36"` 装；要编出和发布版逐字节相同的内容，需要 platform r2，SDK Manager 可能安装更新的 revision。
  设环境变量 `ANDROID_HOME`（或 `ANDROID_SDK_ROOT`）
  指向 SDK 根目录，或用 `-BuildTools`、`-AndroidJar` 直接指定。

不用 Gradle。在仓库根目录：

```powershell
pwsh -NoProfile -File .\build.ps1
```

本地没有 Android 36 r2，或 `platforms\android-36\android.jar` 的 SHA-256 不符时，可以从 Google 下载固定版本，
用 `-AndroidJar` 指定解压后的文件。CI 和发版核对也用这个备用路径，预装文件校验正确时不下载。

- 官方元数据：[repository2-3.xml](https://dl.google.com/android/repository/repository2-3.xml)，条目 `platforms;android-36`、revision `2`。
- 官方压缩包：[platform-36_r02.zip](https://dl.google.com/android/repository/platform-36_r02.zip)（65,878,410 字节）。
- 元数据只提供 SHA-1：`2c1a80dd4d9f7d0e6dd336ec603d9b5c55a6f576`；核对该值后计算并固定的压缩包 SHA-256：
  `37607369a28c5b640b3a7998868d45898ebcb777565a0e85f9acf36f29631d2e`。
- 解压后的 `android-36\android.jar` SHA-256：`d9eb9da824d9e247a352f570f01e1169e725b2954bca9e283a71786c59b59f9a`。

先校验压缩包 SHA-256，再解压并校验 `android.jar` SHA-256；任一步失败都不能继续编译。例如（build-tools 仍用本地的 36.1.0）：

```powershell
$ErrorActionPreference = 'Stop'
$work = Join-Path ([IO.Path]::GetTempPath()) ("modavd-sdk-" + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $work | Out-Null
try {
    $zip = Join-Path $work 'platform-36_r02.zip'
    Invoke-WebRequest 'https://dl.google.com/android/repository/platform-36_r02.zip' -OutFile $zip
    if ((Get-FileHash -LiteralPath $zip -Algorithm SHA256).Hash -ne '37607369a28c5b640b3a7998868d45898ebcb777565a0e85f9acf36f29631d2e') {
        throw 'SDK archive SHA-256 mismatch'
    }
    Expand-Archive -LiteralPath $zip -DestinationPath $work
    $jar = Join-Path $work 'android-36\android.jar'
    if ((Get-FileHash -LiteralPath $jar -Algorithm SHA256).Hash -ne 'd9eb9da824d9e247a352f570f01e1169e725b2954bca9e283a71786c59b59f9a') {
        throw 'android.jar SHA-256 mismatch'
    }
    pwsh -NoProfile -File .\build.ps1 -BuildTools (Join-Path $env:ANDROID_HOME 'build-tools\36.1.0') -AndroidJar $jar
    if ($LASTEXITCODE -ne 0) { throw 'APK build failed' }
} finally {
    Remove-Item -LiteralPath $work -Recurse -Force
}
```

- 先在宿主 JVM 上跑 `ProtocolTest` 和 `TransportTest`（`-SkipTest` 跳过），再编两个 APK。
- 产物在 `out\`：`modavd-ime.apk`、`modavd-ime-testapp.apk`、`SHA256SUMS.txt`；中间文件在 `out\obj\`，每次重建。`-OutDir` 可改。
- 签名默认用开发密钥 `out\keys\dev.p12`（口令在同目录 `dev.p12.pass`），不存在就用 JDK 的 keytool 生成。
  `-KeyStore`（PKCS12）、`-KeyAlias`、`-KeyPassFile` 可换成别的密钥。
- 自己打算分发 APK 的话：**APK 一旦发出去，签名密钥就不能换**（安卓拒绝用不同密钥签的包覆盖安装），发之前定好用哪把密钥并备份。
- **密钥绝不进 git**：`out/`、`*.p12`、`*.pass` 都在 `.gitignore` 里。
- 代码只用 API 34 及以下的接口；编译用 android-36 的 `android.jar`，它只在编译时用，不进 APK。

复现发布的 APK 时，和 CI 一样把时区固定为 `TZ=CET-1`，并先用 `scripts/tag_release.py android-version <标签> ime/AndroidManifest.xml` 写入对应标签的版本。
正式签名构建用 `-ImeOnly` 只编输入法 APK，不签测试 APK。

只跑协议自测（任何系统都行，只要 JDK 17 以上）：

```sh
javac --release 17 -encoding UTF-8 -Xlint:all -d out/prototest ime/src/org/modavd/ime/HostProtocol.java ime/test/ProtocolTest.java
java -cp out/prototest org.modavd.ime.ProtocolTest
```

## 手动安装和切换

`<端口>` 是模拟器的控制台端口（`adb devices` 里 `emulator-5554` 这样的名字）。

```powershell
adb -s emulator-<端口> install -r out\modavd-ime.apk
adb -s emulator-<端口> shell ime enable org.modavd.ime/.HostImeService
adb -s emulator-<端口> shell ime set org.modavd.ime/.HostImeService
# 切回 Gboard
adb -s emulator-<端口> shell ime set com.google.android.inputmethod.latin/com.android.inputmethod.latin.LatinIME
```

和 AUTO-MAS 一起用时，adb server 端口的选法见 ModAVD 的 [CONTRIBUTING.md](https://github.com/ModAVD/ModAVD/blob/main/CONTRIBUTING.md)「自己测试时」一节。

## 日志

tag `ModAVDIme`：正常运行只记创建 / 销毁、绑定、`onStartInput`、连上 / 断开，每次按键不记，也不记打出的文字。

```powershell
adb -s emulator-<端口> logcat -s ModAVDIme
# 要看每一帧收发和每次重连（不持久，重启就没）
adb -s emulator-<端口> shell setprop log.tag.ModAVDIme DEBUG
```

## 协议

规格见 [docs/protocol-v1.md](docs/protocol-v1.md)。宿主侧有三份实现：

- 窗口程序 fishtank：ModAVD 仓库 [`patches/window/qemu/`](https://github.com/ModAVD/ModAVD/tree/main/patches/window/qemu) 里最新版本的文件夹，文件名带 `host-input-method`、`fishtank-adb`、`modavd_ime` 和 `ime-owners` 的补丁。
- 管理器：ModAVDManager 的 [`internal/emu/guestime/`](https://github.com/ModAVD/ModAVDManager/tree/main/internal/emu/guestime)。
- 截图库：ModAVDExtras 的 [`src/ime.c`](https://github.com/ModAVD/ModAVDExtras/blob/main/src/ime.c)。

要点：

- 现在的实例：输入法监听抽象套接字 `modavd_ime`，只接受 UID 是 shell（2000）或 root（0）的连接，最多同时 8 条，连上后双向收发帧。
- 老实例：客体打开 `/dev/goldfish_pipe_dprctd`，写 ASCII `pipe:modavd_ime` 加 1 个 `\0`，之后在同一个 fd 上收发同样的帧。
- 帧 = 4 字节小端无符号负载长度 N（1 ≤ N ≤ 65536）+ N 字节负载；负载第 1 字节是类型字母；整数小端；
  文本 UTF-8、不带 `\0`、占满负载剩余部分。长度越界、类型未知、字段不足：断开重连。
- 客体 → 宿主：`V` 握手（u32 版本 1，连上后第一帧）、`F` 焦点（u8 active、u32 inputType、u32 imeOptions）、
  `R` 光标（4 个 i32，客体 0 号屏物理像素）。
- 宿主 → 客体：`V` 握手回应、`C` 上屏、`P` 组字（i32 光标 + 文本，客体一律放末尾）、`E` 结束组字、
  `K` 按键（u32 keycode、u32 metaState、u8 action 0/1/2）、`D` 删除（i32 before、i32 after）。
- 以后只加新类型，不改已有类型的格式。

## 测试 APK

```text
am start -n org.modavd.ime.testapp/.MainActivity [--es focus text|password|raw] [--ez clear true]
```

竖排三个控件：普通文本框 `text`、密码框 `password`、能拿焦点但不是文本编辑器的 `raw`。日志 tag `ImeTest`，每行一个 JSON：

- 文本框、密码框内容 / 选区 / 组字区变化：`{"id":"text","text":"...","selStart":n,"selEnd":n,"composing":[s,e]}`
  （没组字是 `null`）。非 ASCII 和控制字符一律 `\uXXXX`（小写，和 Python `json.dumps` 默认一致）。
  输入法的一次操作只在批量编辑结束时记一行，和上一行相同不记。
- logd 一条最多约 4 KB：整行超过 4000 字符时 `text` 只留开头一段，`composing` 后面多出
  `"truncated":true,"textLength":n`（仍是合法 JSON）。测长文本时每个用例之间 `--ez clear true`。
- `raw` 每次 `onKeyDown`：`{"id":"raw","key":keycode,"meta":metaState}`。它像游戏画面一样吃掉普通按键（方向键、Tab
  不会把焦点挪到文本框上），返回、音量等系统键照旧交给框架。
- Activity 是 `singleTask`，已在前台时再 `am start` 走 `onNewIntent`，`focus` / `clear` 照样生效。

测试 APK 和产品 APK 用同一把密钥签名，只用于测试，不随 ModAVD 分发。

## 已知限制（v1）

- 应用在触摸模式下对编辑框调 `clearFocus()`（比如聊天框点「发送」后收起），安卓不给输入法任何回调：
  没有 `onFinishInput`，也没有新的 `onStartInput`。客体最后发的 `F` 仍是 active=1，宿主会一直留在文字模式，
  直到下一次窗口 / 编辑框焦点变化、熄屏或断线。客体单方面补不了，要和宿主约定退出办法（例如 Esc、或在最近一个
  `R` 矩形外点鼠标时宿主自己退出文字模式）。
- `P` 帧里的组字光标位置 v1 不用，组字光标一律放在末尾。

## 参与

- 报问题、提建议都到 ModAVD 仓库的 [Issues](https://github.com/ModAVD/ModAVD/issues)，选上「宿主输入法」；本仓库只收 PR。
- 只有一个维护者，回复可能要几天。改动前先在 ModAVD 仓库开 issue 商量，写清要改什么、为什么；没商量过的大 PR 可能不合。
- 改协议要宿主、客体两边一起改，只能加新类型、不改已有类型的格式，请先在 issue 里讨论。
- 提交署你自己的名字或化名，邮箱建议用你的 GitHub noreply 地址（`<编号>+<登录名>@users.noreply.github.com`）。
- 新加或修改 workflow：第三方 action 钉到 40 位提交 SHA，不用 `pull_request_target`，不用自托管 runner。
- README 有中文（`README.md`）和英文（`README.en.md`）两份，逐节对应：改了一份，就在同一个 PR 里把另一份也改了；只会写一种语言的，在 PR 里说一声，由维护者补上。
- 其余约定（署名、许可、AI 工具、安全问题怎么报）和 ModAVD 一样，见 ModAVD 的
  [CONTRIBUTING.md](https://github.com/ModAVD/ModAVD/blob/main/CONTRIBUTING.md)。
- 给 AI 编码工具的规矩在 [AGENTS.md](AGENTS.md)（英文版 [AGENTS.en.md](AGENTS.en.md)）。
- 环境、硬件、怎么验证和用 AI 工具时的模型建议，见文档站的[开发：宿主输入法](https://modavd.github.io/develop/ime)。

## 许可证

GNU Affero General Public License 第 3 版或更新版本（AGPL-3.0-or-later），和 AUTO-MAS 相同，见 [LICENSE](LICENSE) 和 [NOTICE](NOTICE)。分发它（改没改都算），或者把改过的版本放到网上给别人用，都要按同样的许可证提供对应源码。
