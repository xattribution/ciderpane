<img src="desktop/src/main/resources/icon.png" width="96" alt="A mug of cider">

# Ciderpane

See and use a Mac from Windows or Android, through the Screen Sharing that macOS already has. Nothing is installed on the Mac.

**The Mac needs** Apple silicon, macOS 14 or later, and Screen Sharing on in System Settings, General, Sharing.

**Reaching it** works on the same network, or from anywhere over Tailscale. Don't open the ports (TCP 5900, UDP 5900 to 5902) to the internet.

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
| `ard`, `ard-session` | Apple's screen sharing protocol, from [Geppetto](https://github.com/rock3r/geppetto-android) (Apache 2.0), with changes only to its tests and build files |
| `core` | Connecting, reconnecting, saved Macs and screen sizes, for both apps |
| `desktop` | The Windows app |
| `android` | The Android app |

## License

[Apache 2.0](LICENSE). The protocol work is from Geppetto, which builds on Marionette, remotex and rootshell-vnc: see its [NOTICE](licenses/common/licenses/geppetto/NOTICE). The Windows app also carries FFmpeg under the [LGPL](licenses/windows/licenses/ffmpeg/NOTICE).

Ciderpane is not made or endorsed by Apple. Mac and macOS are trademarks of Apple Inc.
