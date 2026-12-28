# Ciderpane link, version 1

How one Ciderpane shows and controls a phone, tablet, TV or PC that runs another. Macs aren't part of this: they are reached through their own Screen Sharing.

The device that shares its screen is the **host**. The one that looks at it is the **viewer**. Test data for every part is in [`vectors/`](vectors).

## Connection

- One TCP connection, port **47665** unless another is given. The host listens.
- TLS 1.3 only, with a certificate from **both** sides.
- Both sides offer the key exchange **X25519MLKEM768** first, and X25519 for devices that don't have it yet. With it, what someone records today stays closed to a later quantum computer. Ciderpane has it since 1.4 (from Conscrypt), and Apple's Network framework since iOS, iPadOS, macOS and visionOS 26.
- Every connection makes new keys. Never resume a session, and never send early data.
- Turn Nagle's algorithm off, and keep send buffers small (Ciderpane uses 128 KiB), so that old pictures can be left out instead of waiting inside the system.

After TLS, each side sends messages:

```
[u32 length of the body][u8 kind][body]
```

All numbers are little endian. `f32` is an IEEE 754 float and must be finite. A length above the kind's limit ends the connection, before anything is allocated. Kinds and JSON fields that a side doesn't know are skipped.

## Who is who

Every device makes one P-256 key and a self-signed certificate for it, once, by itself. The key never leaves it. **A device is its key.** Its id is the SHA-256 of the certificate's SubjectPublicKeyInfo (DER), as 64 lowercase hex digits. Names, dates and addresses prove nothing.

- A viewer connects only to the id it saved at pairing, whatever address it uses. Another id ends the attempt before anything is sent.
- A host lets an unknown id do nothing but ask to pair.

## Start

1. Both sides send `hello` first. The viewer doesn't wait for the host's.
2. The host's `hello` says `"paired": true` or `false`.
3. If paired, the host sends `displays`, and the viewer can send `open`.
4. The host answers `open` with `stream`, then pictures. A new `open` starts over.

The lower of the two versions counts.

## Pairing

There are three ways, all with `pair` messages. A scanned code and a PIN prove a secret and need nobody at the other device. The digits need a person at both. A `pair` message with `ask` starts the digits, one with `wait` or `prove` the others.

### With a code or a PIN

One side is the prover: the device where someone types the other's PIN, or scans the other's code. The other is the holder, whose PIN or code it is. Either can be the viewer.

- **The viewer proves** (someone types the host's PIN at the viewer, or scans the code on the host's screen): it sends `prove` right after the `hello`s. A code doesn't say whose it is, so the viewer tries it on each unknown host it finds. A host has no code to prove unless one is on its screen.
- **The host proves** (someone scans the PC's code with the phone, or types the PC's PIN there): the viewer first sends `wait` and keeps the connection open for as long as it wants to be found. The host lists the viewers that wait and sends `prove` to the chosen one, or to each when it scanned a code, since a code doesn't say whose it is. A device that waits again replaces its older connection.

| | From | `step` | `number` | |
|---|---|---|---|---|
| 1 | prover | `prove` | hex of its SPAKE2 message | `method`: `pin` or `code` |
| 2 | holder | `answer` | hex of its SPAKE2 message | |
| 3 | prover | `confirm` | hex of HMAC-SHA256(key, `"ciderpane prover 1"`) | |
| 4 | holder | `allowed` | hex of HMAC-SHA256(key, `"ciderpane holder 1"`) | The holder has saved the prover |
| 5 | prover | `allowed` | none | The prover checked step 4 and has saved the holder |

The connection then ends, and the viewer connects again. Instead of step 2 the holder can answer `closed` (it has no such secret, or takes none from here) or `locked` (too many wrong PINs), and instead of step 4 `wrong`, with the number of tries `left` for a PIN.

SPAKE2 is BoringSSL's, over edwards25519, with a 64 byte key. The prover has the role of Alice. The names are the 32 byte ids of the prover and the holder, so a proof is worth nothing on any other connection. The password is `"ciderpane pin 1"` + the PIN, or `"ciderpane code 1"` + the code.

**PIN:** 4 to 12 digits, set by the person on each device and never sent. `"pin": true` in a `hello` says that there is one. A try counts from the moment the holder answers `prove`, so leaving in the middle doesn't make it free. After 5 wrong tries in a row, over all connections and restarts, the PIN is locked until it is set again on that device. A host takes a PIN only from near addresses (local or Tailscale). It tells its person who was added this way.

**Code:** 14 random letters of `A-Z2-7`, for one use, while it is on the screen. The QR code says `CIDER:` + the code. That fits the smallest QR code, version 1 at level M.

### With digits

For a host without a PIN, and only while its pairing page is open. `a` is the viewer's id and `b` the host's, as 32 bytes each. `x` and `y` are 32 random bytes, new each time.

| | From | `step` | `number` |
|---|---|---|---|
| 1 | viewer | `ask` | hex of SHA-256(`"ciderpane commit 1"` + `x`) |
| 2 | host | `number` | hex of `y` |
| 3 | viewer | `reveal` | hex of `x` |
| 4 | host | `allowed` or `declined` | |

The host checks `x` against step 1 and declines if it doesn't fit. Both then show the same six digits:

```
SHA-256("ciderpane digits 1" + a + b + x + y), first 8 bytes as a big-endian unsigned number, modulo 1000000, with leading zeros
```

A person compares them. The host saves the viewer once they accept on the host. The viewer saves the host once it got `allowed` **and** the person has accepted on the viewer too. Without the second, someone in between could pose as the host. The connection then ends, and the viewer connects again.

A paired viewer may pair again, as one that has forgotten the host would. The host answers `closed` to `ask` unless its pairing page is open, and `busy` when someone else is asking or asked less than a second ago.

## Messages

`H` is the host, `V` the viewer. JSON is UTF-8. The limit is the longest body, in bytes.

| Kind | Name | From | Limit | Body |
|---|---|---|---|---|
| 1 | hello | both | 64 Ki | JSON: `version`, `name`, `kind` (`phone`, `tablet`, `tv`, `pc`, `mac`; a headset says `tablet`), `abilities`, `transports`, `addresses` (`host`, `port`), `paired`, `pin` |
| 2 | pair | both | 64 Ki | JSON: `step`, `number`, `method`, `left` |
| 3 | displays | H | 64 Ki | JSON: `displays`, each with `id`, `name`, `width`, `height`, `density`, `virtual` |
| 4 | open | V | 64 Ki | JSON: `display`, `size` (longest side in pixels, 0 for all), `codecs` (what the viewer can show, best first: `h265`, `h265-444`), `fps`, `mbps`, `sound`, `keyboard` (the viewer has real keys, so the host needn't show its own) |
| 5 | close | V | 0 | Stop showing |
| 6 | stream | H | 64 Ki | JSON: `number`, `codec` (one of those asked for; `h265` always works), `width`, `height` |
| 7 | picture | H | 16 Mi | u32 stream, u32 sequence, u64 capture time in µs, u8 flags (1 = keyframe), then Annex B |
| 8 | keyframe | V | 0 | Send a keyframe |
| 9 | sound | H | 64 Ki | u64 time in µs, then one Opus packet, 48 kHz stereo |
| 10 | touch | V | 64 Ki | u32 stream, u8 finger (0 to 9), u8 phase (0 down, 1 move, 2 up, 3 cancel), f32 x, f32 y, f32 pressure |
| 11 | pointer | V | 64 Ki | u32 stream, u8 0 = place, 1 = move, u8 buttons held (1 left, 2 right, 4 middle, 8 back, 16 forward), f32 x, f32 y |
| 12 | scroll | V | 64 Ki | u32 stream, f32 x, f32 y, f32 dx, f32 dy |
| 13 | key | V | 64 Ki | u16 usage, u8 1 = down, 0 = up, u8 modifiers |
| 14 | text | V | 64 Ki | UTF-8, to be typed as it is |
| 15 | action | V | 64 Ki | JSON: `action` |
| 16 | cursor | H | 1 Mi | u32 stream, u8 flags (1 = visible, 2 = place follows, 4 = shape follows), then f32 x, f32 y, then u16 width, u16 height, u16 hot x, u16 hot y, f32 scale, RGBA |
| 17 | clipboard | both | 4 Mi | UTF-8 text |
| 18 | notice | H | 64 Ki | JSON: `notice`, `detail` |
| 19 | ping | both | 64 Ki | u8 0 = question, 1 = answer, u64 time in µs |
| 20 | elements | | | Reserved: rectangles of buttons and fields |
| 21 | files | both | 2 Mi | JSON: `id`, `use` (`save`, `paste`, `clipboard`), `files`, each with `name`, `size`, `type` (MIME), `modified` (ms since 1970) |
| 22 | file-part | both | 64 Ki | u32 id, then bytes |
| 23 | files-end | both | 64 Ki | JSON: `id`, `isSender` (whose `id` it is), `result` (`done`, `stopped`, `failed`), `detail` |

**Pictures.** No B-frames. Every keyframe has its parameter sets in front. A fold, a turn or another size starts a stream with a higher number. The first picture of a stream is a keyframe. When the network falls behind, the host drops what waits and goes on from a new keyframe.

**Places.** `x` and `y` go from 0 to 1, left to right and top to bottom of the picture. Input that names an older stream is dropped: after a fold it would land in the wrong place.

**Pointer.** For hosts with the ability `pointer`, which are PCs. Each message says everything: where the mouse is and which buttons are held, so a repeated or late one does no harm. A `move` says how far it went instead, in pixels of the picture, up to 16384 each way. That is for games, which hide the pointer and turn with the mouse.

**Color.** `h265` has one color for every four pixels, which video doesn't mind but small colored letters do. `h265-444` has one for each. A viewer asks for it only when it has tried that it can show it at that size.

**Cursor.** The host's pointer is never in the picture. The viewer draws it where its own mouse is, at once, and hides its own. The host sends a shape when it changes (up to 256 × 256, straight alpha, `scale` picture pixels for each of its pixels) and a place only when something other than the viewer moved the pointer. The viewer keeps the last shape across streams. A host sends all three with each new stream.

**Scroll.** In wheel steps, with fractions. Positive `dx` moves the content right, positive `dy` moves it down.

**Keys.** `usage` is from the Keyboard page (0x07) of the USB HID usage tables: where the key is, not what is printed on it. `modifiers` are the bits of a HID keyboard report: 1 left Ctrl, 2 left Shift, 4 left Alt, 8 left Win, and 16 to 128 the same on the right. Modifier keys are also sent as keys, 0xE0 to 0xE7.

**Actions.** `back`, `home`, `recents`, `notifications`, `power`, `screen-off`, `screen-on`, `rotate`, `volume-up`, `volume-down`, and for remotes `up`, `down`, `left`, `right`, `select`, `play-pause`. `screen-off` darkens the host's own screen and goes on showing it.

**Abilities.** In the host's `hello`: `touch`, `pointer`, `scroll`, `key`, `text`, `clipboard`, `sound`, `files`, and each action it takes. In the viewer's: `files`.

**Clipboard.** Sent when it changes. Never send back what just came from the other side.

**Files.** Either side sends `files`, then the bytes of all of them one after the other in `file-part`, cut anywhere, and waits. The receiver answers `files-end` once everything is saved, or as soon as it can't be. `id` counts up on each side. One set at a time each way.

- `save` is for the folder for downloads. `paste` too, and the files are also put on the clipboard. `clipboard` is only for the clipboard, such as a copied picture.
- `name` may have folders in front, with `/`. A name with an empty part, `.`, `..`, `\\` or a control character ends the connection.
- To stop, the sender sends `files-end`, and the receiver leaves nothing half done behind. When the receiver wants to stop, it sends one, and the sender answers with its own.
- Parts go out between pictures, never in front of them.

**Notices.** `taken-over` (`detail`: by whom), `stopped`, `removed`, `cannot-share` (`detail`: why) end the connection. `blocked` (`detail`: what) says that something there can't be seen or used from here for now, such as Windows asking for an administrator's permission, and `unblocked` that it is over. A viewer goes on after any it doesn't know.

**Ping.** The host sends one every 2 seconds and the viewer answers. After 10 seconds without a word, either side gives up.

**Turns.** One viewer at a time. A new one that sends `open` takes over. When a viewer goes, the host lets go of every finger and key.

## Finding a host

DNS-SD service `_ciderpane._tcp`, with TXT `v` (version), `id` (as above), `kind` and `name`. It only says where to look.

With several addresses, start with the nearest (local, then Tailscale, then others), start the next one 250 ms later or as soon as one fails, and take the first that proves the right id.
