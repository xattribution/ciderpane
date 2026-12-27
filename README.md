<img src="desktop/src/main/resources/icon.png" width="96" alt="A mug of cider">

# Ciderpane

See and use a Mac from Windows or Android, and an Android phone from Windows.

## A Mac

Through the Screen Sharing that macOS already has. Nothing is installed on the Mac.

**The Mac needs** Apple silicon, macOS 14 or later, and Screen Sharing on in System Settings, General, Sharing.

**Reaching it** works on the same network, or from anywhere over Tailscale. Don't open the ports (TCP 5900, UDP 5900 to 5902) to the internet.

**Files** go both ways: drop or paste them onto the Mac's screen, or drag them from there to the strip that appears at the side. Text and pictures are copied and pasted as if it were one computer.

## An Android phone

Its screen in a window that changes shape when a foldable is opened or closed, with its sound. The mouse taps, swipes and scrolls, the keyboard types as if it were plugged in, and copied text and files go both ways.

**Once, on the phone:** install Ciderpane, tap "Share this phone" and follow the steps there. They turn on Android's developer options and Wireless debugging, which is what lets an app show and use the whole screen. On Samsung phones, Auto Blocker has to be off.

**Pair it** in one of these ways:

- Scan: add a phone in Ciderpane on Windows, tap "Add a computer" on the phone, and point it at the code.
- PIN: give each device its own PIN once. After that, type the phone's PIN on the PC or the PC's PIN on the phone, without going to the other one.

The two then know each other, and everything between them is encrypted. Protected video and some banking apps stay black. After the phone restarts, unlock it once by hand.

## Download

- [Windows installer](https://github.com/xattribution/ciderpane/releases/latest/download/Ciderpane-Setup.exe): Windows 10 or 11, 64-bit. It installs for you alone and needs no administrator.
- [Android app](https://github.com/xattribution/ciderpane/releases/latest/download/Ciderpane.apk): Android 12 or later. Android asks you to allow installs from your browser the first time.

Every version is under [Releases](https://github.com/xattribution/ciderpane/releases). To update, install the new version over the old one: your saved Macs stay.

## Build

Needs Windows, JDK 21, and the Android SDK (set `sdk.dir` in `local.properties`).

```
gradlew :desktop:createDistributable    the Windows app, with its own Java
SIGN=signer.sh gradlew :desktop:signedApp   the same, signed (from Git Bash)
gradlew :desktop:installer              an installer for it, signed too when SIGN is set (needs NSIS 3)
gradlew :android:assembleRelease        the Android app
gradlew test                            all tests that need no phone
gradlew :desktop:demo                   the Windows app against a pretend Mac
gradlew :desktop:phoneMac               a pretend Mac for an emulator, at 10.0.2.2:47659 (tester / s3cret)
gradlew :android:connectedAndroidTest   touch, typing and sound tests on an emulator
```

The Android app is signed with your PC's test key unless `signing` in `local.properties` names a `keystore.properties` file with `storeFile`, `storePassword`, `keyAlias` and `keyPassword`.

If Windows complains about long paths, set `CIDERPANE_BUILD_DIR` to a short folder.

## Parts

| Folder | What it does |
| --- | --- |
| `ard`, `ard-session` | Apple's screen sharing protocol, from [Geppetto](https://github.com/rock3r/geppetto-android) (Apache 2.0), with additions for dragging files out of the Mac |
| `link`, `protocol` | Ciderpane's own protocol for sharing a phone: [what it says](protocol/PROTOCOL.md), with test vectors, and the code for it |
| `core` | Connecting, reconnecting, saved devices, pairing and screen sizes, for both apps |
| `desktop` | The Windows app |
| `android` | The Android app |

## License

[Apache 2.0](LICENSE). The protocol work is from Geppetto, which builds on Marionette, remotex and rootshell-vnc: see its [NOTICE](licenses/common/licenses/geppetto/NOTICE). The phone's screen is captured by [scrcpy](licenses/common/licenses/scrcpy/NOTICE), and pairing codes are drawn and read by [ZXing](licenses/common/licenses/zxing/NOTICE), both Apache 2.0. The Windows app also carries FFmpeg under the [LGPL](licenses/windows/licenses/ffmpeg/NOTICE).

Ciderpane is not made or endorsed by Apple. Mac and macOS are trademarks of Apple Inc.
