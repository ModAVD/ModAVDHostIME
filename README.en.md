# ModAVDHostIME: the ModAVD host IME (org.modavd.ime)

[简体中文](README.md) | **English**

<!-- README.md and README.en.md match section by section: if you change one, change the other in the same PR. -->

A headless input method that you install in the guest of the [ModAVD](https://github.com/ModAVD/ModAVD) emulator. It works with the emulator's goldfish pipe service `modavd_ime`:
it tells the emulator where the guest's input focus and cursor are. When the emulator window is in "text mode", the emulator sends back the text typed with a Windows IME (Chinese, AltGr combinations and dead keys all work)
and the editing keys, and the IME hands them to the current edit field through `InputConnection`. `adb emu ime commit <text>` takes the same path, so automation can type any language.

- It shows no input UI. It does **not override** `onKeyDown` / `onKeyUp` / `onKeyMultiple` / `onKeyLongPress`, so physical keys and
  `adb shell input` injection still go straight to the app as before (games and automation depend on this).
- On an old emulator without this service it neither crashes nor busy-waits: when it cannot connect, it reconnects with backoff at 1 s, 2 s, 4 s... capped at 30 s.
- It requests no permissions and stores no data. minSdk 30, targetSdk 34. License: AGPL-3.0-or-later.

The guest IME also supports the abstract local socket `modavd_ime` for the new engine. It shares the [v1 protocol](docs/protocol-v1.en.md#connection) with the classic pipe.
Host integration and device testing are pending. After forwarding through the instance’s dedicated adb server, run `python scripts/ime_socket_probe.py <port>` to read text mode. See the script header for examples.

Usage and development notes are on the ModAVD documentation site: [The host IME](https://modavd.github.io/en/guide/changes#ime), [Develop: the host IME](https://modavd.github.io/en/develop/ime).

## Requirements

- **ModAVD 0.35.0 or newer**: the emulator has the `modavd_ime` channel only from this version. On an older emulator, installing it has no effect (it only keeps reconnecting with backoff in the background).
- Guest Android 11 (API 30) or newer. ModAVD currently uses an Android 14 image.

## Versions

The host IME is developed in this repository and released together with the ModAVD package; its version follows the package:

- When `main` has new commits since the IME's last release, the next package release releases the IME again with that package's version `0.N.P` (`tools/pubrel/chain-components.ps1` in ModAVD decides this at freeze and sets the version): the tag is `v0.N.P`, the APK's
  `versionName` is `0.N.P`, and its `versionCode` is `N*100+P` (for example 4500 for 0.45.0, 4502 for 0.45.2). The manager decides on upgrades by `versionCode`.
- A package release with no new commits on `main` since the IME's last release keeps the previous IME and makes no new tag. IME version numbers therefore skip, but each one matches a package release.
- The existing [v1.0.0](https://github.com/ModAVD/ModAVDHostIME/releases/tag/v1.0.0) is the first standalone version, released under the old rule (numbered on its own), and stays as it is:
  `versionName 1.0` and `versionCode 1`, byte-for-byte identical to `components\modavd-ime.apk` in the ModAVD 0.36.0 package.
  The next rebuild follows the rule above directly; `versionCode` goes from 1 to `N*100+P`, which is still higher, so the manager upgrades as usual.

## Distribution with ModAVD

The ModAVD release package still carries `components\modavd-ime.apk`, and ModAVD pins its SHA-256 when it releases. From ModAVD 0.36.0, the ModAVD manager handles it automatically on every boot:

- It installs the IME when it is not installed, when the installed version number (`versionCode`) is older than the one in the package, or when the version numbers are equal but the content differs from the package (the SHA-256 of `base.apk` differs). It never downgrades.
  When it cannot read the hash of the APK in the guest, equal version numbers count as already up to date.
- After a fresh install it enables the IME, and it decides only once per guest data whether to make it the default IME: it makes it the default only if the current default is still the keyboard that comes with the image (or none is set).
  After that, if you switch to another IME, it does not change it back.

If you use the ModAVD release package, you do not need to install it by hand. The APK in the package is signed with the maintainer's key; the certificate is in the next section.
To keep using a build of your own, set `versionCode` in `ime/AndroidManifest.xml` higher than the one in the release package. If it is not higher (including equal), the manager swaps the official version back in at boot.

## Releasing and verifying

The official signing is done only on the maintainer's own machine, and the official key never goes into CI. So a release here is not "push a tag and get a package automatically". The IME is released with the package,
driven by the ModAVD release script, and no longer has to be published on its own before the package:

1. At freeze and packaging time, the maintainer signs this version of the IME on their own machine, for the commit settled on `release/0.<N>` (build the unsigned `aligned.apk`, then sign that one file with the official key, using
   `release-local.ps1 -SignOnly -Commit <commit>`; see below). The tag does not have to exist yet, and no draft is created.
   The signed APK goes into the package, and ModAVD pins its SHA-256. That one file is used throughout.
2. Before the package release, the release script tags `v0.N.P`, creates a draft Release from the APK signed on the local machine (attachments `modavd-ime.apk` and `SHA256SUMS.txt`),
   and triggers the `verify-release` workflow (input the tag) to check the draft. It proves that the APK in the draft was built from the source at the tag.
3. After the maintainer approves the package release, the script publishes the draft, then the package. After publishing, the attachments cannot be replaced, so verification must be finished before that;
   when the draft is published, `verify-release` runs once more as a double check.

`release-local.ps1`:

- For a regular version: it runs `git archive` on the tag to get the source, runs `build.ps1` with a throwaway development key, takes only the unsigned `out\obj\ime\aligned.apk`,
  and then signs that one file alone with the official key (`-FormalKeyStore`, `-FormalKeyAlias`, `-FormalKeyPassFile`). If the key store or the password file does not exist, it fails with an error
  and never generates a new key. The test APK is not signed with the official key.
- Sign only, by commit (used at freeze; every version released with the package takes this path): `-SignOnly -Commit <commit> -Out <APK path>`. It runs `git archive` on that commit,
  builds, signs with the official key, checks the certificate, and writes the APK to `-Out` (it fails if the file already exists, and never overwrites), then prints the full commit id and the APK's SHA-256.
  It creates no tag and no Release, does not read `release/<version>.md`, and does not call gh. The commit must exist in this repository (run `git fetch` first).
  This APK is later used unchanged to create the draft, so do not rebuild it:

  ```powershell
  pwsh -NoProfile -File .\scripts\release-local.ps1 -SignOnly -Commit <commit on release/0.N> -Out <dir>\modavd-ime.apk `
    -FormalKeyStore <key store> -FormalKeyAlias <alias> -FormalKeyPassFile <password file> -BuildTools <SDK root>\build-tools\36.1.0
  ```

- Build from a tag and create the draft (`-Tag v0.N.P`, without `-SignOnly`): the old one-step mode, kept as it was.
- v1.0.0 is not re-signed. It uses the one from the 0.36.0 package as it is, and the script first checks that it matches [release/1.0.0.SHA256SUMS.txt](release/1.0.0.SHA256SUMS.txt):

  ```powershell
  pwsh -NoProfile -File .\scripts\release-local.ps1 -Tag v1.0.0 `
    -UseExistingApk <modavd-ime.apk from the 0.36.0 package> -BuildTools <SDK root>\build-tools\36.1.0
  ```

- If `ANDROID_HOME` is not set, specify build-tools with `-BuildTools` (both signing and checking the certificate need apksigner). `-WorkDir` must be a new or empty directory.
  `-DryRun` only prints the `gh release create` it would run, and does not call gh.
- `SHA256SUMS.txt` exists before the tag: the APK of v1.0.0 existed long before, and a version released with the package is already signed at packaging time. It goes into the component's `release/0.<N>`
  together with `release/<version>.md` as the release preparation commit (for v1.0.0, [release/1.0.0.SHA256SUMS.txt](release/1.0.0.SHA256SUMS.txt)),
  and the Release attachments must match it.

How to verify (`verify-release` does exactly this, and you can follow the same steps yourself): an officially signed APK cannot be byte-for-byte identical to the one CI builds, so what gets compared is the part outside the signature.

- Sign the `aligned.apk` built from the tag's source with a one-time RSA-4096 key (v1 off, v2 and v3 on, v4 off, the same as the official signing).
  The signing block of an RSA-4096 signature is 8192 bytes, the same as the official one. With any other key length the offsets would not match.
- `scripts/verify_release_apk.py` compares all bytes before the signing block on both sides, plus the central directory. It then checks the published APK with `apksigner`:
  exactly one signer, v3 verification passes, and the certificate digest is the value in the next section.
- You cannot compare against the unsigned `aligned.apk` directly: apksigner rewrites the entry alignment when it signs, so the offsets of all later entries change.

CI (`ci.yml`) runs only on pull requests and manual triggers: the protocol self-test, building both APKs on Windows, the privacy scan, and the commit author check.
The build pins Temurin 25.0.4.1+1, build-tools 36.1.0 and android-36 (it checks the SHA-256 of `android.jar`).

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
| `scripts/` | The CI privacy scan and author check, and the release and verification scripts |
| `release/` | The release notes and `SHA256SUMS.txt` of each version |

## Building

You need:

- Windows and PowerShell 7.2 or newer (`pwsh`);
- JDK 17 or newer (the maintainer uses Temurin 25, with `javac --release 17`): set `JAVA_HOME`, put `javac` on `PATH`, or specify it with `-JavaHome`;
- `build-tools;36.1.0` (aapt2, aapt, d8, zipalign, apksigner) and `platforms;android-36` (`android.jar`) from the Android SDK.
  You can install them with the SDK's own `sdkmanager "build-tools;36.1.0" "platforms;android-36"`. Reproducing v1.0.0 requires platform r2; SDK Manager may install a newer revision.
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

To reproduce the historical APK byte for byte, v1.0.0 still depends on the local time zone at build time; the CI APK job uses `TZ=CET-1`. When the APK changes later,
pin the ZIP entry times in the build to remove this dependency, and also set `versionName` to this package's `0.N.P` and
`versionCode` to `N*100+P` as described under Versions (for example `versionName 0.45.0` and `versionCode 4500` for 0.45.0).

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

The spec is in [docs/protocol-v1.en.md](docs/protocol-v1.en.md). The host side is implemented in the emulator patches of [ModAVD/ModAVD](https://github.com/ModAVD/ModAVD):
three patches under `patches/qemu/mas<N>/` (N ≥ 35) whose file names contain `modavd_ime`, `console-command-ime` and `host-input-method`
(in 0.35.0 these are 0058–0060 in `patches/qemu/mas35/`). The key points:

- The guest opens `/dev/goldfish_pipe_dprctd` and writes the ASCII string `pipe:modavd_ime` followed by one `\0`. After that, frames flow both ways on the same fd.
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
- Put your own name or a pseudonym on your commits, and use your GitHub noreply address as the email (`<id>+<username>@users.noreply.github.com`).
- When you add or change a workflow: pin third-party actions to a 40-character commit SHA, do not use `pull_request_target`, and do not use self-hosted runners.
- The README comes in two versions, Chinese (`README.md`) and English (`README.en.md`), which match section by section. If you change one, change the other in the same PR. If you can write only one language, say so in the PR and the maintainer will fill in the other.
- The other conventions (attribution, license, AI tools, how to report security issues) are the same as ModAVD's; see ModAVD's
  [CONTRIBUTING.md](https://github.com/ModAVD/ModAVD/blob/main/CONTRIBUTING.en.md).
- The rules for AI coding tools are in [AGENTS.en.md](AGENTS.en.md) (Chinese: [AGENTS.md](AGENTS.md)).
- For the environment, hardware, how to verify, and suggested models when you use AI tools, see [Develop: the host IME](https://modavd.github.io/en/develop/ime) on the documentation site.

## License

GNU Affero General Public License version 3 or later (AGPL-3.0-or-later), the same as AUTO-MAS; see [LICENSE](LICENSE) and [NOTICE](NOTICE). If you distribute it (modified or not), or put a modified version online for others to use, you must provide the corresponding source under the same license.
