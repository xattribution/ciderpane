# Ciderpane link, version 1

How one Ciderpane shows and controls a phone (later also a PC) that runs another. Macs aren't part of this: they are reached through their own Screen Sharing.

The device that shares its screen is the **host**. The one that looks at it is the **viewer**. Test data for every part is in [`vectors/`](vectors).

## Connection

- One TCP connection, port **47665** unless another is given. The host listens.
- TLS 1.3 only, with a certificate from **both** sides.
- Turn Nagle's algorithm off, and keep send buffers small (Ciderpane uses 128 KiB), so that old pictures can be left out instead of waiting inside the system.

After TLS, each side sends messages:

```
[u32 length of the body][u8 kind][body]
```

All numbers are little endian. `f32` is an IEEE 754 float and must be finite. A length above the kind's limit ends the connection, before anything is allocated. Kinds and JSON fields that a side doesn't know are skipped.

## Who is who

Every device makes one P-256 key and a self-signed certificate for it, once. **A device is its key.** Its id is the SHA-256 of the certificate's SubjectPublicKeyInfo (DER), as 64 lowercase hex digits. Names, dates and addresses prove nothing.

- A viewer connects only to the id it saved at pairing, whatever address it uses. Another id ends the attempt before anything is sent.
- A host lets an unknown id do nothing but ask to pair.

## Start

1. Both sides send `hello` first. The viewer doesn't wait for the host's.
2. The host's `hello` says `"paired": true` or `false`.
3. If paired, the host sends `displays`, and the viewer can send `open`.
4. The host answers `open` with `stream`, then pictures. A new `open` starts over.

The lower of the two versions counts.

## Pairing

`a` is the viewer's id and `b` the host's, as 32 bytes each. `x` and `y` are 32 random bytes, new each time.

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

A paired viewer may ask again, as one that has forgotten the host would. The host answers `closed` to `ask` unless its pairing page is open, and `busy` when someone else is asking or asked less than a second ago.

## Messages

`H` is the host, `V` the viewer. JSON is UTF-8. The limit is the longest body, in bytes.

| Kind | Name | From | Limit | Body |
|---|---|---|---|---|
| 1 | hello | both | 64 Ki | JSON: `version`, `name`, `kind` (`phone`, `pc`, `mac`, `tablet`), `abilities`, `transports`, `addresses` (`host`, `port`), `paired` |
| 2 | pair | both | 64 Ki | JSON: `step`, `number` |
| 3 | displays | H | 64 Ki | JSON: `displays`, each with `id`, `name`, `width`, `height`, `density`, `virtual` |
| 4 | open | V | 64 Ki | JSON: `display`, `size` (longest side in pixels, 0 for all), `codecs` (best first), `fps`, `mbps`, `sound`, `keyboard` (the viewer has real keys, so the host needn't show its own) |
| 5 | close | V | 0 | Stop showing |
| 6 | stream | H | 64 Ki | JSON: `number`, `codec` (`h265`), `width`, `height` |
| 7 | picture | H | 16 Mi | u32 stream, u32 sequence, u64 capture time in µs, u8 flags (1 = keyframe), then Annex B |
| 8 | keyframe | V | 0 | Send a keyframe |
| 9 | sound | H | 64 Ki | u64 time in µs, then one Opus packet, 48 kHz stereo |
| 10 | touch | V | 64 Ki | u32 stream, u8 finger (0 to 9), u8 phase (0 down, 1 move, 2 up, 3 cancel), f32 x, f32 y, f32 pressure |
| 11 | pointer | | | Reserved, for PCs |
| 12 | scroll | V | 64 Ki | u32 stream, f32 x, f32 y, f32 dx, f32 dy |
| 13 | key | V | 64 Ki | u16 usage, u8 1 = down, 0 = up, u8 modifiers |
| 14 | text | V | 64 Ki | UTF-8, to be typed as it is |
| 15 | action | V | 64 Ki | JSON: `action` |
| 16 | cursor | | | Reserved, for PCs |
| 17 | clipboard | both | 4 Mi | UTF-8 text |
| 18 | notice | H | 64 Ki | JSON: `notice`, `detail` |
| 19 | ping | both | 64 Ki | u8 0 = question, 1 = answer, u64 time in µs |
| 20 | elements | | | Reserved: rectangles of buttons and fields |
| 21 | files | both | 2 Mi | JSON: `id`, `use` (`save`, `paste`, `clipboard`), `files`, each with `name`, `size`, `type` (MIME), `modified` (ms since 1970) |
| 22 | file-part | both | 64 Ki | u32 id, then bytes |
| 23 | files-end | both | 64 Ki | JSON: `id`, `isSender` (whose `id` it is), `result` (`done`, `stopped`, `failed`), `detail` |

**Pictures.** No B-frames. Every keyframe has its parameter sets in front. A fold, a turn or another size starts a stream with a higher number. The first picture of a stream is a keyframe. When the network falls behind, the host drops what waits and goes on from a new keyframe.

**Places.** `x` and `y` go from 0 to 1, left to right and top to bottom of the picture. Input that names an older stream is dropped: after a fold it would land in the wrong place.

**Scroll.** In wheel steps, with fractions. Positive `dx` moves the content right, positive `dy` moves it down.

**Keys.** `usage` is from the Keyboard page (0x07) of the USB HID usage tables: where the key is, not what is printed on it. `modifiers` are the bits of a HID keyboard report: 1 left Ctrl, 2 left Shift, 4 left Alt, 8 left Win, and 16 to 128 the same on the right. Modifier keys are also sent as keys, 0xE0 to 0xE7.

**Actions.** `back`, `home`, `recents`, `notifications`, `power`, `screen-off`, `screen-on`, `rotate`, `volume-up`, `volume-down`. `screen-off` darkens the host's own screen and goes on showing it.

**Abilities.** In the host's `hello`: `touch`, `scroll`, `key`, `text`, `clipboard`, `sound`, `files`, and each action it takes. In the viewer's: `files`.

**Clipboard.** Sent when it changes. Never send back what just came from the other side.

**Files.** Either side sends `files`, then the bytes of all of them one after the other in `file-part`, cut anywhere, and waits. The receiver answers `files-end` once everything is saved, or as soon as it can't be. `id` counts up on each side. One set at a time each way.

- `save` is for the folder for downloads. `paste` too, and the files are also put on the clipboard. `clipboard` is only for the clipboard, such as a copied picture.
- `name` may have folders in front, with `/`. A name with an empty part, `.`, `..`, `\\` or a control character ends the connection.
- To stop, the sender sends `files-end`, and the receiver leaves nothing half done behind. When the receiver wants to stop, it sends one, and the sender answers with its own.
- Parts go out between pictures, never in front of them.

**Notices.** `taken-over` (`detail`: by whom), `stopped`, `removed`, `cannot-share` (`detail`: why) end the connection. A viewer shows others as they are, and goes on.

**Ping.** The host sends one every 2 seconds and the viewer answers. After 10 seconds without a word, either side gives up.

**Turns.** One viewer at a time. A new one that sends `open` takes over. When a viewer goes, the host lets go of every finger and key.

## Finding a host

DNS-SD service `_ciderpane._tcp`, with TXT `v` (version), `id` (as above), `kind` and `name`. It only says where to look.

With several addresses, start with the nearest (local, then Tailscale, then others), start the next one 250 ms later or as soon as one fails, and take the first that proves the right id.
