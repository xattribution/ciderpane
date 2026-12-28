<img src="desktop/src/main/resources/icon.png" width="96" alt="A mug of cider">

# Ciderpane

See and use your PC, phone, TV and Mac from each other.

| To see and use | From |
| --- | --- |
| A Windows PC | another PC, an Android phone, a TV |
| An Android phone | a PC, another phone, a TV |
| An Android or Google TV | a PC, a phone, another TV |
| A Mac | a PC, an Android phone, a TV |

## A Mac

Through the Screen Sharing that macOS already has. Nothing is installed on the Mac.

**The Mac needs** Apple silicon, macOS 14 or later, and Screen Sharing on in System Settings, General, Sharing.

**Reaching it** works on the same network, or from anywhere over Tailscale. Don't open the ports (TCP 5900, UDP 5900 to 5902) to the internet. A Mac's session is encrypted by Apple's own Screen Sharing, with new keys each time. Ciderpane refuses a Mac that would leave it unencrypted.

**Files** go both ways: drop or paste them onto the Mac's screen, or drag them from there to the strip that appears at the side. Text and pictures are copied and pasted as if it were one computer.

## A PC, a phone or a TV

With its sound. Copied text and files go both ways.

**Pair two devices once,** in one of these ways:

- Scan: one device shows a code, a phone scans it. Both apps have it under "Add a device".
- PIN: give each device its own PIN once. After that, type the PIN of the one you want to see on the one you are at. Nobody has to go to the other room.

The two then know each other, and everything between them is encrypted with keys that the two make themselves, new for every connection. No key comes with the app or passes through a server. The key exchange (X25519 with ML-KEM-768) is made to hold against later quantum computers too, once both devices have Ciderpane 1.4. At home they find each other. From elsewhere, add the device's Tailscale address: Ciderpane tries the local one first.

### A Windows PC

Turn on "Share this PC". It works with every screen the PC has and starts with Windows if you like. A phone's finger works as a trackpad or touches directly.

Windows shows its lock screen and its questions about administrator rights to nobody else. Ciderpane says so when one is open, and it can't use programs that run as administrator.

### An Android phone

**Once, on the phone:** tap "Share this phone" and follow the steps there. They turn on Android's developer options and Wireless debugging, which is what lets an app show and use the whole screen. On Samsung phones, Auto Blocker has to be off.

The window changes shape when a foldable is opened or closed. Protected video and some banking apps stay black. After the phone restarts, unlock it once by hand.

### How fast it is

The picture runs as fast as both screens and the network allow, up to 240 pictures a second between PCs. When the network gets slow, Ciderpane lowers the quality of the picture first. To use less of the network or battery, open Edit on a saved device and pick 60 or 30 under Framerate.

### An Android or Google TV

The same app, made for the remote. A press of an arrow moves the pointer a few pixels, and holding it goes faster. OK clicks, holding OK right-clicks, and OK with an arrow drags. Back opens a bar with the rest: right-click, hold, scroll, arrow keys, the pointer's speed and zoom. Back again hides it completely.

**To share the TV's own screen, once:** choose "Share this TV" and follow the steps there. They turn on Network debugging, and the TV asks whether Ciderpane may use it. A phone then shows a remote below the TV's picture. Leave Network debugging on only in a network you trust: other devices there can ask for it too, and the TV asks you each time a new one does.

**For the TV's sound,** turn on "Send this TV’s sound" there and say yes to both of Android's questions. Ciderpane then keeps that permission, so that it isn't asked for after every restart. Turning the switch off gives it back. Apps that don't allow recording stay silent, and the TV keeps playing its sound.

## Download

- [Windows installer](https://github.com/xattribution/ciderpane/releases/latest/download/Ciderpane-Setup.exe): Windows 10 or 11, 64-bit. It installs for you alone and needs no administrator.
- [Android app](https://github.com/xattribution/ciderpane/releases/latest/download/Ciderpane.apk): for phones and TVs with Android 11 or later. Sharing a phone's own screen needs Android 12. Android asks you to allow installs from your browser the first time.

Every version is under [Releases](https://github.com/xattribution/ciderpane/releases). To update, install the new version over the old one: your saved devices stay.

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
| `link`, `protocol` | Ciderpane's own protocol for sharing a PC, phone or TV: [what it says](protocol/PROTOCOL.md), with test vectors, and the code for it |
| `core` | Connecting, reconnecting, saved devices, pairing and screen sizes, for both apps |
| `desktop` | The Windows app |
| `android` | The Android app |

## License

[Apache 2.0](LICENSE). The protocol work is from Geppetto, which builds on Marionette, remotex and rootshell-vnc: see its [NOTICE](licenses/common/licenses/geppetto/NOTICE). The screen of a phone or TV is captured by [scrcpy](licenses/common/licenses/scrcpy/NOTICE), and pairing codes are drawn and read by [ZXing](licenses/common/licenses/zxing/NOTICE), both Apache 2.0. On devices without an Opus encoder, sound is encoded by [Concentus](licenses/common/licenses/concentus/NOTICE), BSD. Connections between devices are encrypted by [Conscrypt](licenses/common/licenses/conscrypt/NOTICE), Apache 2.0. The Windows app also carries FFmpeg under the [LGPL](licenses/windows/licenses/ffmpeg/NOTICE).

Ciderpane is not made or endorsed by Apple. Mac and macOS are trademarks of Apple Inc.
