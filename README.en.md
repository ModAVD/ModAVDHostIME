# ModAVDHostIME: the ModAVD host IME (org.modavd.ime)

[简体中文](README.md) | **English**

<!-- README.md and README.en.md match section by section: if you change one, change the other in the same PR. -->

A headless input method for the Android guest of [ModAVD](https://github.com/ModAVD/ModAVD) instances. It tells ModAVD where the input focus and the cursor are in Android.
When the ModAVD window is in "text mode", the window sends back the text typed with a Windows IME (Chinese, AltGr combinations and dead keys all work) and the editing keys,
and the IME hands them to the current edit field through `InputConnection`. The manager's Phone access and [ModAVDExtras](https://github.com/ModAVD/ModAVDExtras), the capture library of automation tools, type text through it as well, also while the window is connected.

- It shows no input UI. It does **not override** `onKeyDown` / `onKeyUp` / `onKeyMultiple` / `onKeyLongPress`, so physical keys and
  `adb shell input` injection still go straight to the app as before (games and automation depend on this).
- Without a connection to the host it neither crashes nor busy-waits.
- It requests no permissions and stores no data. minSdk 30, targetSdk 34. License: AGPL-3.0-or-later.

ModAVD instances (Android 17) use the abstract local socket `modavd_ime` in the guest. The window program fishtank, the manager and the capture library connect to it through the instance's dedicated adb server.
Old Android 14 instances use the goldfish pipe `modavd_ime`. Both channels share the [v1 protocol](docs/protocol-v1.en.md#connection).

To read the state of text mode, set up a forward on the instance's dedicated adb server and run `python scripts/ime_socket_probe.py <port>`. See the script header for examples.

Usage and development notes are on the ModAVD documentation site: [The host IME](https://modavd.github.io/en/guide/changes#ime), [Develop: the host IME](https://modavd.github.io/en/develop/ime).

## Requirements

- A ModAVD instance. The channel is part of the ModAVD package.
- Guest Android 11 (API 30) or newer. Current ModAVD instances run Android 17.

## Versions

The host IME is versioned and released in this repository. ModAVD takes the asset from a pinned component release; users still get it with the package.

- Tags are `vX.Y.Z`. The committed manifest only holds a development version. CI sets `versionName` from the tag and
  `versionCode = major × 10000 + minor × 100 + patch` (minor and patch are both below 100; 1.1.0 is 10100).
  The manager uses `versionCode` to decide whether to upgrade.
- A `feat` or `remove` bumps minor and resets patch; a release with only `fix` or `change` bumps patch.
  Change major only when the maintainer decides to.

## Distribution with ModAVD

The ModAVD release package carries `components\modavd-ime.apk`, and the package manifest records the APK's SHA-256. The ModAVD manager handles it automatically on every boot:

- It installs the IME when it is not installed, when the installed version number (`versionCode`) is older than the one in the package, or when the version numbers are equal but the content differs from the package (the SHA-256 of `base.apk` differs). It never downgrades.
  When it cannot read the hash of the APK in the guest, equal version numbers count as already up to date.
- After a fresh install it enables the IME, and it decides only once per guest data whether to make it the default IME: it makes it the default only if the current default is still the keyboard that comes with the image (or none is set).
  After that, if you switch to another IME, it does not change it back.

If you use the ModAVD release package, you do not need to install it by hand. The APK in the package is signed with the maintainer's key; the certificate is [below](#signing-certificate-of-the-official-apk).
To keep using a build of your own, set `versionCode` in `ime/AndroidManifest.xml` higher than the one in the release package. If it is not higher (including equal), the manager swaps the official version back in at boot.

## Releasing and verifying

Contributors with Write access can release by pushing a new `vX.Y.Z` tag on a merged commit of the organization repository's `main`. No version-bump PR is needed. Make sure all user-visible changes have bilingual `changelog.d/` fragments. Bump minor for an addition (`feat`) or removal (`remove`), patch for fixes (`fix`) or changes (`change`) only, and major only at the maintainer's direction.

Replace `vX.Y.Z` with the new version and run from the intended `main` commit, with `origin` pointing to the organization repository:

```sh
git tag vX.Y.Z && git push origin vX.Y.Z
```

Do not create a draft Release in the web UI to make the tag. CI accepts only tags on `main` history, uses the existing tag, and generates the notes added since the previous tag and `SHA256SUMS.txt`.

`gh release create` first creates a draft while uploading assets. If an upload fails and leaves that draft behind, delete only the draft Release (keep the existing tag), then retry the workflow.

Release CI sets `versionName` and `versionCode` from the tag before building with the fixed toolchain. The files in `release/` are historical. The `release-signing` environment exposes its official signing secrets only to the signing step after tag validation; CI cleans up temporary signing files, checks the certificate and uploads only the signed `modavd-ime.apk`.

The release workflow calls the read-only `verify-release.yml` after publication. A Release created with the built-in Actions token does not
trigger a separate `release: published` run. Verification still handles independent published events and may be rerun manually for a published tag:

```sh
gh workflow run verify-release.yml --repo ModAVD/ModAVDHostIME --ref main -f tag=vX.Y.Z
```

Verification compares the bytes outside the APK signing block. Sign the tag build's `aligned.apk` with a one-time RSA-4096 key
(v1 and v4 off, v2 and v3 on; an 8192-byte signing block). Then `scripts/verify_release_apk.py` compares the APK entries and central
directory and verifies v3, the single signer, and the official certificate on the published APK. Do not compare the unsigned `aligned.apk`
directly: signing changes entry alignment.

`scripts/release-local.ps1` is the emergency tool for local signing when CI is unavailable. The maintainer can
use `-SignOnly -Commit <commit> -Version X.Y.Z -Out <output APK>` with `-FormalKeyStore`, `-FormalKeyAlias`, and `-FormalKeyPassFile`.
It fails if the official key is missing rather than generating a replacement; this mode creates no tag or Release.

Regular `ci.yml` runs the protocol tests, Windows APK build, and privacy scan. Builds and reproducibility checks use Temurin 25.0.4.1+1,
build-tools 36.1.0, hash-pinned android-36 r2, and `TZ=CET-1`.

## Signing certificate of the official APK

- Certificate SHA-256: `d18cca3c1982149349f164d28e02490b2eb694e44d56834fa02a1062eb42e823`
- Certificate subject `CN=ModAVD`, RSA 4096.
- To verify, run `apksigner verify --print-certs <apk>`. The `certificate SHA-256 digest` in the output must match the value above.
- An APK you build yourself is signed with your own key, so its fingerprint differs from the one above. Android does not allow installing over a package signed with a different key, so uninstall before you switch
  (`adb -s emulator-<port> uninstall org.modavd.ime`) and then install. The ModAVD manager uninstalls and reinstalls automatically when the signature differs (this IME stores no data).

## Layout

| Path | Contents |
| --- | --- |
| `ime/` | The product APK: `HostImeService` (the input method service), `HostLink` (channel selection and I/O), `PipeTransport` and `LocalSocketTransport` (transports), `HostProtocol` (frame encoding and decoding) |
| `ime/test/ProtocolTest.java` | The protocol self-test on the host JVM, with the expected values hand-written in hex from the spec; `build.ps1` runs it before packaging, and CI runs it too |
| `ime/test/TransportTest.java` | Tests both transports on the host JVM with temporary files and in-memory streams, including split frames, coalesced frames and disconnects |
| `testapp/` | The test APK `org.modavd.ime.testapp`, not distributed with the product |
| `docs/protocol-v1.en.md` (English), `docs/protocol-v1.md` (Chinese) | Channel protocol v1 |
| `build.ps1` | The build script (Windows, pwsh 7.2 or newer) |
| `scripts/` | The CI privacy scan, and the release and verification scripts |
| `release/` | Release notes and `SHA256SUMS.txt` of historical versions; those of new versions are on the [Releases](https://github.com/ModAVD/ModAVDHostIME/releases) page |

## Building

You need:

- Windows and PowerShell 7.2 or newer (`pwsh`);
- JDK 17 or newer (the maintainer uses Temurin 25, with `javac --release 17`): set `JAVA_HOME`, put `javac` on `PATH`, or specify it with `-JavaHome`;
- `build-tools;36.1.0` (aapt2, aapt, d8, zipalign, apksigner) and `platforms;android-36` (`android.jar`) from the Android SDK.
  You can install them with the SDK's own `sdkmanager "build-tools;36.1.0" "platforms;android-36"`. Reproducing the content of a released APK byte for byte requires platform r2; SDK Manager may install a newer revision.
  Set the environment variable `ANDROID_HOME` (or `ANDROID_SDK_ROOT`)
  to the SDK root, or specify them directly with `-BuildTools` and `-AndroidJar`.

No Gradle. In the repository root:

```powershell
pwsh -NoProfile -File .\build.ps1
```

If Android 36 r2 is missing locally, or the SHA-256 of `platforms\android-36\android.jar` differs, download the pinned version from Google
and pass the extracted file with `-AndroidJar`. CI and release verification use the same fallback; a valid preinstalled file skips the download.

- Official metadata: [repository2-3.xml](https://dl.google.com/android/repository/repository2-3.xml), package `platforms;android-36`, revision `2`.
- Official archive: [platform-36_r02.zip](https://dl.google.com/android/repository/platform-36_r02.zip) (65,878,410 bytes).
- The metadata provides only SHA-1: `2c1a80dd4d9f7d0e6dd336ec603d9b5c55a6f576`. After checking that value, we computed and pinned the archive SHA-256:
  `37607369a28c5b640b3a7998868d45898ebcb777565a0e85f9acf36f29631d2e`.
- Extracted `android-36\android.jar` SHA-256: `d9eb9da824d9e247a352f570f01e1169e725b2954bca9e283a71786c59b59f9a`.

Check the archive SHA-256 before extraction, then check the `android.jar` SHA-256. Either mismatch must stop the build. For example (using your local build-tools 36.1.0):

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

- It first runs `ProtocolTest` and `TransportTest` on the host JVM (`-SkipTest` skips it), then builds both APKs.
- The output goes to `out\`: `modavd-ime.apk`, `modavd-ime-testapp.apk`, `SHA256SUMS.txt`. Intermediate files are in `out\obj\` and are rebuilt every time. `-OutDir` changes the location.
- Signing uses the development key `out\keys\dev.p12` by default (its password is in `dev.p12.pass` in the same folder). If it does not exist, it is generated with the JDK's keytool.
  `-KeyStore` (PKCS12), `-KeyAlias` and `-KeyPassFile` let you use another key.
- If you plan to distribute your own APK: **once an APK is out, the signing key cannot change** (Android refuses to install over a package signed with a different key). Decide which key to use before you release, and back it up.
- **Never put keys into git**: `out/`, `*.p12` and `*.pass` are all in `.gitignore`.
- The code uses only APIs of API 34 and below. It compiles against the android-36 `android.jar`, which is used only at compile time and does not go into the APK.

To reproduce a released APK, fix the time zone to `TZ=CET-1` as CI does, and first write the version of its tag with `scripts/tag_release.py android-version <tag> ime/AndroidManifest.xml`.
The official signing build uses `-ImeOnly` to build the product APK without signing the test APK.

To run only the protocol self-test (works on any system with JDK 17 or newer):

```sh
javac --release 17 -encoding UTF-8 -Xlint:all -d out/prototest ime/src/org/modavd/ime/HostProtocol.java ime/test/ProtocolTest.java
java -cp out/prototest org.modavd.ime.ProtocolTest
```

## Manual install and switching

`<port>` is the emulator's console port (the name in `adb devices`, like `emulator-5554`).

```powershell
adb -s emulator-<port> install -r out\modavd-ime.apk
adb -s emulator-<port> shell ime enable org.modavd.ime/.HostImeService
adb -s emulator-<port> shell ime set org.modavd.ime/.HostImeService
# switch back to Gboard
adb -s emulator-<port> shell ime set com.google.android.inputmethod.latin/com.android.inputmethod.latin.LatinIME
```

When you use it together with AUTO-MAS, see the section "Testing on your own" of ModAVD's [CONTRIBUTING.md](https://github.com/ModAVD/ModAVD/blob/main/CONTRIBUTING.en.md#testing-on-your-own) for how to choose the adb server port.

## Logs

Tag `ModAVDIme`. Normal operation logs only create / destroy, bind, `onStartInput`, and connect / disconnect. It does not log each key press or the text typed.

```powershell
adb -s emulator-<port> logcat -s ModAVDIme
# to see every frame sent and received and every reconnect (not persistent; gone after a restart)
adb -s emulator-<port> shell setprop log.tag.ModAVDIme DEBUG
```

## Protocol

The spec is in [docs/protocol-v1.en.md](docs/protocol-v1.en.md). The host side has three implementations:

- The window program fishtank: in the ModAVD repository, the folder of the newest version under [`patches/window/qemu/`](https://github.com/ModAVD/ModAVD/tree/main/patches/window/qemu), in the patches whose file names contain `host-input-method`, `fishtank-adb`, `modavd_ime` and `ime-owners`.
- The manager: [`internal/emu/guestime/`](https://github.com/ModAVD/ModAVDManager/tree/main/internal/emu/guestime) in ModAVDManager.
- The capture library: [`src/ime.c`](https://github.com/ModAVD/ModAVDExtras/blob/main/src/ime.c) in ModAVDExtras.

The key points:

- Current instances: the IME listens on the abstract socket `modavd_ime` and accepts only connections with UID shell (2000) or root (0), up to 8 at a time. After that, frames flow both ways.
- Old instances: the guest opens `/dev/goldfish_pipe_dprctd` and writes the ASCII string `pipe:modavd_ime` followed by one `\0`. After that, the same frames flow on the same fd.
- A frame is a 4-byte little-endian unsigned payload length N (1 ≤ N ≤ 65536) followed by N bytes of payload. The first byte of the payload is the type letter; integers are little-endian;
  text is UTF-8, has no `\0`, and fills the rest of the payload. Length out of range, unknown type, or missing fields: disconnect and reconnect.
- Guest → host: `V` handshake (u32 version 1, the first frame after connecting), `F` focus (u8 active, u32 inputType, u32 imeOptions),
  `R` cursor (four i32, in physical pixels of the guest's display 0).
- Host → guest: `V` handshake reply, `C` commit, `P` composing (i32 cursor + text; the guest always puts the cursor at the end), `E` end composing,
  `K` key (u32 keycode, u32 metaState, u8 action 0/1/2), `D` delete (i32 before, i32 after).
- Later versions only add new types and never change the format of existing ones.

## Test APK

```text
am start -n org.modavd.ime.testapp/.MainActivity [--es focus text|password|raw] [--ez clear true]
```

It has three controls stacked vertically: an ordinary text field `text`, a password field `password`, and `raw`, which can take focus but is not a text editor. The log tag is `ImeTest`, with one JSON object per line:

- When the content, selection or composing region of the text field or the password field changes: `{"id":"text","text":"...","selStart":n,"selEnd":n,"composing":[s,e]}`
  (`null` when there is no composing text). Non-ASCII and control characters are always written as `\uXXXX` (lowercase, the same as the default of Python `json.dumps`).
  One operation of the IME logs one line, only when the batch edit ends, and a line identical to the previous one is not logged.
- A logd entry holds at most about 4 KB. When a whole line is longer than 4000 characters, `text` keeps only the beginning, and `composing` is followed by
  `"truncated":true,"textLength":n` (still valid JSON). When you test long text, run `--ez clear true` between test cases.
- `raw` logs each `onKeyDown`: `{"id":"raw","key":keycode,"meta":metaState}`. It swallows ordinary keys the way a game screen does (arrow keys and Tab
  do not move the focus to the text fields), while system keys such as back and volume are still handed to the framework as usual.
- The activity is `singleTask`. When it is already in the foreground, another `am start` goes through `onNewIntent`, and `focus` / `clear` still take effect.

The test APK is signed with the same key as the product APK. It is for testing only and is not distributed with ModAVD.

## Known limitations (v1)

- When an app calls `clearFocus()` on an edit field in touch mode (for example, a chat box collapses after you tap "Send"), Android gives the IME no callback:
  there is no `onFinishInput` and no new `onStartInput`. The last `F` the guest sent is still active=1, so the host stays in text mode
  until the next window / edit-field focus change, screen-off, or disconnect. The guest cannot fix this on its own. The two sides have to agree on a way to exit (for example Esc, or the host leaving text mode by itself
  when a mouse click lands outside the most recent `R` rectangle).
- v1 does not use the composing cursor position in `P` frames. The composing cursor is always placed at the end.

## Contributing

- Report problems and suggest features in the [Issues](https://github.com/ModAVD/ModAVD/issues) of the ModAVD repository, and pick "Host IME"; this repository only takes PRs.
- There is only one maintainer, and replies may take a few days. Open an issue in the ModAVD repository to discuss before you change anything, and say what you want to change and why. A big PR that was not discussed first may not be merged.
- A protocol change needs the host and the guest to change together, and it can only add new types, never change the format of existing ones. Please discuss it in an issue first.
- Put your own name or a pseudonym on your commits, and preferably use your GitHub noreply address as the email (`<id>+<username>@users.noreply.github.com`).
- When you add or change a workflow: pin third-party actions to a 40-character commit SHA, do not use `pull_request_target`, and do not use self-hosted runners.
- The README comes in two versions, Chinese (`README.md`) and English (`README.en.md`), which match section by section. If you change one, change the other in the same PR. If you can write only one language, say so in the PR and the maintainer will fill in the other.
- The other conventions (attribution, license, AI tools, how to report security issues) are the same as ModAVD's; see ModAVD's
  [CONTRIBUTING.md](https://github.com/ModAVD/ModAVD/blob/main/CONTRIBUTING.en.md).
- The rules for AI coding tools are in [AGENTS.en.md](AGENTS.en.md) (Chinese: [AGENTS.md](AGENTS.md)).
- For the environment, hardware, how to verify, and suggested models when you use AI tools, see [Develop: the host IME](https://modavd.github.io/en/develop/ime) on the documentation site.

## License

GNU Affero General Public License version 3 or later (AGPL-3.0-or-later), the same as AUTO-MAS; see [LICENSE](LICENSE) and [NOTICE](NOTICE). If you distribute it (modified or not), or put a modified version online for others to use, you must provide the corresponding source under the same license.
