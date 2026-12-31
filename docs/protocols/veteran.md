# Veteran (LeaperKim) BLE protocol

Reference for parser and command builder implementation. Covers Sherman, Sherman S,
Sherman Max, Sherman L, Patton, Patton S, Lynx, Lynx S, Abrams and Oryx.

The Veteran wire format is also used by recently rebranded Nosfet wheels (Apex, Aero,
Aeon) which run the same firmware family. Where this doc says "Veteran" it means
"any wheel that emits the `0xDC 0x5A 0x5C` magic header."

This document is original prose. No third-party GPL code is reproduced
here; every field, formula and command is restated in our own idiom.

## 1. GATT profile

Veteran reuses the generic HM-10 / 0xFFE0 service that Begode and KingSong also use.
There is no Veteran-specific UUID. Telemetry is a notify stream on `0xFFE1`; commands
are written to the same characteristic.

| Role            | UUID (full 128-bit)                    | Short |
|-----------------|----------------------------------------|-------|
| Service         | `0000ffe0-0000-1000-8000-00805f9b34fb` | 0xFFE0 |
| Notify char     | `0000ffe1-0000-1000-8000-00805f9b34fb` | 0xFFE1 |
| Write char      | `0000ffe1-0000-1000-8000-00805f9b34fb` | 0xFFE1 |
| CCCD descriptor | `00002902-0000-1000-8000-00805f9b34fb` | standard |

Procedure on connect: enable notifications on `0xFFE1` (write `01 00` to its CCCD),
then start receiving frames.

Distinguishing Veteran from Begode on the same UUIDs is done by sniffing the first
bytes of the notification stream:

| First bytes seen      | Wheel family |
|-----------------------|--------------|
| `0xDC 0x5A 0x5C`      | Veteran      |
| `0x55 0xAA`           | Begode       |

## 2. BLE name pattern

There is no canonical advertising prefix. Field reports show names such as
`GotWay_*`, `Veteran_*`, the wheel's serial, or a user-set custom name. Do not filter
on name. Either let the user pick from a scan list, or filter on advertised service
UUID `0xFFE0` and then disambiguate by the magic bytes above once the first
notification arrives.

## 3. Frame structure

Veteran frames are sent in pieces over BLE notifications and must be reassembled. A
20-byte MTU is typical; a single logical frame spans 2 to 4 notifications.

A reassembled frame looks like:

```
short (LEN <= 38, no CRC):
| DC | 5A | 5C | LEN | payload                        |
  off 0  1   2   3     4 .. LEN+3
  total buffer = LEN + 4 bytes

long (LEN > 38, with CRC):
| DC | 5A | 5C | LEN | payload         | crc32 (u32 BE) |
  off 0  1   2   3     4 .. LEN-1        LEN .. LEN+3
  total buffer = LEN + 4 bytes (CRC included)
```

Field rules:

| Field     | Size | Notes |
|-----------|------|-------|
| Magic     | 3    | Constant `DC 5A 5C`. Frame start. |
| Len       | u8   | Stored at offset 3. Total buffer size is always `LEN + 4` bytes (including magic, the LEN byte itself, payload, and the CRC trailer when present). |
| Payload   | varies | Short frames: `LEN` payload bytes at offsets 4..LEN+3. Long frames: `LEN - 4` payload bytes at offsets 4..LEN-1, with the CRC at LEN..LEN+3. All multi-byte fields big-endian unless noted. |
| CRC32     | u32 BE | Present when `LEN > 38` (newer firmwares with smart-BMS). Computed with the standard zlib CRC32 polynomial over `buff[0..LEN-1]` (the bytes preceding the CRC trailer). |

Reassembly rules:

1. Keep bytes across notifications until the `DC 5A 5C` magic and `LEN` are present.
2. For `LEN > 38`, wait for `LEN + 4` bytes and verify CRC32 over bytes
   `0..LEN-1`. Reject a mismatch.
3. For CRC-free frames, accept only captured layouts `LEN = 32` and `LEN = 34`
   (36 and 38 total bytes). Reject other short lengths, including a 20-byte
   candidate, rather than decoding an unverified fragment as telemetry.
4. On short frames, require reserved byte 22 to be zero, charge byte 23 to
   contain only bit 0, and mode byte 30 to be 0 or 7. Before publishing
   measurements, also require voltage 50..250 V, absolute speed <=200 km/h,
   absolute phase current <=400 A, and temperature -40..150 °C. These broad
   sanity limits reject impossible peaks; they do not authenticate plausible
   values within a CRC-free frame.
5. On failed validation, discard only the leading magic byte and rescan,
   preserving any real frame embedded in the damaged data. Retain incomplete
   frames until further notifications or disconnect; do not impose a timeout.

Parser integrity policy: after this app accepts one CRC-valid long frame, it
latches CRC mode for the current Veteran connection. Every later candidate,
including `LEN = 32` or `34`, must then pass CRC32 at offset `LEN`; disconnect
clears the latch so a new wheel is framed from its own observed data.

## 4. Realtime telemetry

Legacy no-BMS live frames include `LEN = 32` (36 bytes total, captured from
an LK13709 wheel) and `LEN = 34` (Sherman S). All offsets below are absolute
into the reassembled buffer.

| Offset | Type   | Field             | Scale / units                          |
|-------:|--------|-------------------|----------------------------------------|
| 0..2   | bytes  | magic             | `DC 5A 5C` |
| 3      | u8     | len               | declares frame length |
| 4..5   | u16 BE | voltage           | centivolts (raw / 100 = volts) |
| 6..7   | i16 BE | speed (raw)       | raw value is 0.1 km/h units (e.g. 250 = 25.0 km/h). Negative when reversing. |
| 8..11  | u32 word-swapped | trip distance | meters. Word-swapped: `(b10<<24) | (b11<<16) | (b8<<8) | b9` |
| 12..15 | u32 word-swapped | total distance | meters. Same word-swap encoding as trip. |
| 16..17 | i16 BE | phase current     | raw value is 0.1 A units. Sign convention: positive accelerating, negative regen. Some firmwares always emit positive; see settings below. |
| 18..19 | i16 BE | mosfet temperature | hundredths of degree Celsius (raw / 100 = degrees C) |
| 20..21 | u16 BE | auto-off timer    | seconds until idle shutdown |
| 22..23 | u16 BE | charge mode flag  | non-zero = charging |
| 24..25 | u16 BE | speed alert       | raw value is 0.1 km/h units (alert threshold) |
| 26..27 | u16 BE | speed tiltback    | raw value is 0.1 km/h units (tiltback threshold) |
| 28..29 | u16 BE | firmware version  | encoded as `MMmrr`: model = `ver / 1000`, minor = `(ver % 1000) / 100`, revision = `ver % 100` |
| 30..31 | u16 BE | pedals mode       | 0 = hard, 1 = medium, 2 = soft (mirrors the SETh / SETm / SETs commands) |
| 32..33 | i16 BE | pitch angle       | hundredths of degree (raw / 100 = degrees, positive forward) |
| 34..35 | u16 BE | hardware PWM      | 0..10000 (raw / 100 = duty percent). Only valid on `model >= 2`. |

There is no battery-percent byte in the frame. Battery percent is computed locally
from voltage using a per-model curve (see section 7). The `mode` and `light state`
asked for by the protocol brief do not exist as readback fields on Veteran; the
firmware only accepts write commands for those (see section 6).

### Speed and current sign

The hardware reports the absolute value on some firmwares. Expose a
"GotwayNegative" preference with three options:

| Setting | Effect |
|---------|--------|
| 0 | force unsigned (`abs(speed)`, `abs(phaseCurrent)`) |
| 1 | use the i16 sign as-is |
| -1 | invert the sign (some hardware revisions report inverted) |

EUC Planet has no such toggle. It keeps the sign as sent, and the energy count
takes the larger direction of a ride as consumption (`SessionEnergy`).

Offset 16 is motor current. The battery supplies the duty-cycle share of it:
`I_batt = I_phase * PWM`, which is what the app shows as Current and uses for
power and Wh. While the charge flag is set the field is the charger's own current
and is used as it is.

### Word-swapped 32-bit fields

The trip and total distance encoding is unusual. Given bytes `b0 b1 b2 b3` at the
field offset, the value is:

```
value = (b2 << 24) | (b3 << 16) | (b0 << 8) | b1
```

Effectively two big-endian u16s where the high word is second and the low word is
first. This is a quirk of the wheel's serializer; treat it as a fixed encoding.

## 5. BMS frame (Lynx, Lynx S, Sherman L, Oryx, Patton family)

Wheels with smart-BMS firmware (`model >= 5`, plus some earlier Patton firmwares)
also emit longer frames (`LEN > 38`) interleaved with the standard telemetry frame.
These carry per-cell voltages and BMS temperatures. Each long frame has a tag byte
at offset 46 (`pnum`) that tells you which slice you got.

| `pnum` | Slice | Layload |
|-------:|-------|---------|
| 0, 4   | header | BMS pack currents at offsets 69 and 71 (each i16 BE / 100 = amps) |
| 1, 5   | cells 0..14  | 15 i16 BE values starting at offset 53, each / 1000 = volts per cell |
| 2, 6   | cells 15..29 | 15 u16 BE values starting at offset 53, each / 1000 = volts per cell |
| 3, 7   | cells 30..41 + temps | up to 12 cells starting at offset 59. Six temps at offsets 47, 49, 51, 53, 55, 57 (each i16 BE / 100 = degrees C) |
| 8      | settings | configuration readback (75 bytes, offsets 47..70 carry active settings; see 5.1) |

Even values of `pnum` belong to BMS pack 1, odd values to BMS pack 2 (`pnum < 4` is
pack 1, `pnum >= 4` is pack 2 on dual-BMS wheels).

### 5.1 Page 8 configuration settings frame

Modern firmwares (including Lynx, Sherman L, Patton, and NOSFET models) emit a
75-byte frame with `LEN = 71` (0x47) and `pageId = 8` (offset 46) carrying active
wheel settings.

Unsupported or unpopulated fields report sentinel `0x80` (128 unsigned / -128 signed)
and must not be zero-filled.

| Offset | Type | Field | Scale / units |
|-------:|------|-------|---------------|
| 46     | u8   | pageId | Constant `0x08` |
| 47     | u8   | headlight mode | 0 = off, 1 = low, 2 = medium, 3 = high |
| 50     | u8   | pedal hardness | 0..100% continuous |
| 52     | u8   | tiltback speed | 10..120 km/h (200 = disabled) |
| 53     | u8   | PWM tiltback | 30..100% duty (200 = disabled) |
| 54     | u8   | alarm speed | 10..120 km/h |
| 55     | u8   | display brightness | 0..100% backlight |
| 56     | u8   | gyro calibration | 0..2 |
| 57     | u8   | transport mode | 0 = disabled, 1 = enabled |
| 58     | u8   | display units | 0 = km/h (metric), 1 = mph (imperial) |
| 59     | i8   | voltage adjustment | signed -15..+15 (tenths of a percent) |
| 60     | u8   | low battery mode | 0 = disabled, 1 = enabled |
| 61     | u8   | high speed mode | 0 = disabled, 1 = enabled |
| 63     | u8   | key tone volume | 0..100% button buzzer sound (SND) |
| 64     | u8   | charge voltage limit | raw scalar (0..120), offset by base voltage |
| 65     | u8   | voltage base | pack base reference (e.g. 145 on 36S, 121 on 30S) |
| 66     | u8   | dynamic assist | 0..100% acceleration assistance (ANG%) |
| 68     | u8   | pedal dip compensation | 0..100% recenter rate (ANG TLT) |
| 71..74 | u32 BE | CRC32 | Checksum over bytes 0..70 |

Cell counts per model:

| Model              | Cells |
|--------------------|------:|
| Sherman, Abrams, Sherman S | 24 |
| Patton, Patton S, Nosfet Aero, Nosfet Xeno | 30 |
| Lynx, Lynx S, Sherman L, Nosfet Apex, Nosfet Aeon | 36 |
| Oryx               | 42 |

## 6. Control commands

Commands are ASCII strings written to the notify/write characteristic, except for
the horn and the LeaperKim binary settings (section 6.2), which are CRC32-framed
binary. The horn on Sherman S and newer is a PAIR of 14-byte frames (`LkAp` then
`LdAp`); a lone `LkAp` blob is silently ignored by Lynx-class firmware
(see section 6.2). Bytes go out as one BLE write each; a
logical frame larger than the ATT MTU is split across writes and the wheel
reassembles by magic.

### 6.1 ASCII commands

| Command          | Bytes (hex)                                                  | ASCII / Note |
|------------------|--------------------------------------------------------------|--------------|
| Beep (firmware model < 3) | `62`                                              | `b` |
| Light on         | `53 65 74 4C 69 67 68 74 4F 4E`                              | `SetLightON` (10 bytes) |
| Light off        | `53 65 74 4C 69 67 68 74 4F 46 46`                           | `SetLightOFF` (11 bytes) |
| Pedals hard      | `53 45 54 68`                                                | `SETh` |
| Pedals medium    | `53 45 54 6D`                                                | `SETm` |
| Pedals soft      | `53 45 54 73`                                                | `SETs` |
| Reset trip meter | `43 4C 45 41 52 4D 45 54 45 52`                              | `CLEARMETER` |

Notes:

- Pedals mode write echoes back at offset 30 of the next telemetry frame, so use
  that as a confirmation read.
- Light state has no readback. Track it locally after each write.
- `b` (single ASCII byte) is also used by Begode. It is safe to send to a Veteran
  with `model < 3` but ignored on Sherman S and newer; use the binary blob below.

For the captured `LK13709` Sherman Max (mVer 1), Service Mode's `b` horn
and ASCII `SetLightON`/`SetLightOFF` commands work. The dashboard uses
these same single writes for Sherman-family mVer 0/1, rather than the
newer Lynx-class binary horn pair and high-beam pair. Light state still
has no readback.

### 6.2 LeaperKim binary command frame

Sherman S and newer firmwares use a binary frame format for vendor settings
(everything the LeaperKim app exposes that isn't covered by the ASCII commands
above). The format was reverse-engineered from a captured Android BTSnoop session
against a Lynx S (`mVer 9`, May 2026) cross-referenced against a screen recording
of the LeaperKim app: every wire byte we send matched the slider value displayed
in the same frame of the video (e.g. tilt-back slider reading `21 km/h` ↔ wire
byte `0x15`; angle slider reading `-3.6°` ↔ wire byte `0xDC` as signed i8 ÷ 10).

```
| magic 4 | len 1 | payload (len - 9) | crc32 BE 4 |
  off 0..3   4      5 .. len-5          len-4..len-1
```

| Field    | Size | Notes |
|----------|------|-------|
| Magic    | 4    | Either `4C 64 41 70` (`LdAp`) or `4C 6B 41 70` (`LkAp`). Distinguishes setting class together with the payload sub-op byte. |
| Len      | u8   | Total frame bytes including magic, length byte itself, payload, and CRC trailer. Always 1 + 4 (magic) + payload + 4 (CRC). |
| Payload  | varies | Starts with command-class byte `01` (settings) or `00` (one-shot like horn), then a sub-op byte, then `0x80` padding, then the value byte(s). |
| CRC32    | u32 BE | Standard zlib CRC32 polynomial over `buff[0..len-5]` (magic + length + payload). |

Known sub-frames, all observed in a single captured session:

| Setting          | Magic | Total len | Payload                                  | Value encoding |
|------------------|-------|----------:|------------------------------------------|----------------|
| Tilt-back speed  | LdAp  | 17        | `01 02 80 80 80 80 80 <kmh>`             | u8 km/h (1..99) |
| Alarm speed      | LkAp  | 17        | `01 80 80 80 80 80 80 <kmh>`             | u8 km/h (1..99) |
| Angle adjustment | LkAp  | 16        | `01 80 80 80 80 80 <i8>`                 | i8 in tenths of a degree (e.g. `0xDC` = -36 → -3.6°) |
| Ride mode        | LdAp  | 15        | `01 02 80 80 80 <u8>`                    | u8 ride-mode scalar (observed range 30..100, slider labels match raw value) |
| PWM%             | LdAp  | 18        | `01 02 80 80 80 80 80 80 <u8>`           | u8 PWM percent (observed 53, 64) |
| Horn (frame 1)   | LkAp  | 14        | `00 80 80 80 01`                         | n/a, one-shot trigger; MUST be sent with frame 2 |
| Horn (frame 2)   | LdAp  | 14        | `00 00 80 80 01`                         | n/a, companion; without it Lynx-class firmware stays silent |
| High beam on/off | LkAp + LdAp | 13   | `01 80 80 <0\|1>` then `01 00 80 <0\|1>` | u8 boolean, last byte `01`=on / `00`=off. Separate from the ASCII `SetLightON/OFF` low beam. |
| Software lock    | LdAp  | 25        | `00 05 1a 06 11 0f 0a <ctr> 02 04 0c ab <state> 00 00 00` | `<state>` = `01` lock / `00` unlock. `<ctr>` is an opaque session byte; reference capture used `0x09` lock / `0x0E` unlock and any value works as long as the CRC matches. No PIN handshake. Captured from a Lynx S, June 2026. |

Notes:

- `LkAp` and `LdAp` aren't independent; they pair with the sub-op byte to disambiguate
  which setting is being addressed. The two 17-byte speed frames differ ONLY by magic
  prefix and payload byte 1 (`0x02` vs `0x80`).
- Every captured frame validated against `CRC32(magic + length + payload)` big-endian.
  The Java `zlib.CRC32` is byte-identical to what the LeaperKim app emits.
- Each command is two back-to-back frames in the byte stream: the `LkAp` frame
  immediately followed by an `LdAp` companion of the same length. They are NOT a
  fragmented single GATT operation, they are two distinct vendor frames the wheel
  reassembles by magic (the app streams the ~28-byte pair as 20 + 8 byte ATT writes
  purely because of the 20-byte MTU).
  - For the **value settings** (tilt-back, alarm, …) the `LkAp` frame alone is
    sufficient: the wheel reflects the new value on the next realtime frame
    (offsets 24/26), so the `LdAp` companion looks like a redundant echo.
  - The **horn is the exception**, a one-shot with no readback. The wheel only
    beeps when the `LkAp` frame (`00 80 80 80 01`) is followed by its `LdAp`
    companion (`00 00 80 80 01`). Sending the `LkAp` blob alone, as some
    apps and pre-fix EUC Planet builds did, reaches the wheel with a valid
    CRC but produces no sound (verified on a Lynx S btsnoop: four `LkAp`-only
    writes, zero beeps; the official app sends both frames on every press).
- We currently surface only tilt-back and alarm in `VeteranCommands`; the other
  decoded frames live there as private builders so the protocol knowledge is
  preserved when we add UI for them.
- The combined Vehicle Control screen in the LeaperKim app exposes more settings
  than the seven sub-frames listed here (lateral cut-off angle, button volume,
  max charging voltage, acceleration/deceleration assist, accelerometer reduction,
  transportation / low-battery / high-speed mode toggles, voltage correction,
  backlight, calibration). Their wire formats are not yet captured; the same
  `LkAp` / `LdAp` magic almost certainly carries them with different lengths or
  sub-op bytes.

## 7. Per-model differences

The firmware encodes the model in the `version` field at offsets 28..29:

```
ver = u16 BE
model = ver / 1000
minor = (ver % 1000) / 100
revision = ver % 100
```

| `model` | Wheel       | Cells | Pack voltage range (raw centivolts, 0..100%) |
|--------:|-------------|------:|----------------------------------------------|
| 0, 1    | Sherman / Sherman Max | 24 | 7935 .. 9870 |
| 2       | Abrams      | 24    | 7935 .. 9870 |
| 3       | Sherman S   | 24    | 7935 .. 9870 |
| 4       | Patton      | 30    | 9918 .. 12337 |
| 5       | Lynx        | 36    | 11902 .. 14805 |
| 6       | Sherman L   | 36    | 11902 .. 14805 |
| 7       | Patton S    | 30    | 9918 .. 12337 |
| 8       | Oryx        | 42    | 13886 .. 17272 |
| 9       | Lynx S      | 36    | 11902 .. 14805 |
| 42      | Nosfet Apex | 36    | 11902 .. 14805 |
| 43      | Nosfet Aero | 30    | 9918 .. 12337 |
| 44      | Nosfet Aeon | 36    | 11902 .. 14805 |
| 45      | Nosfet Xeno | 30    | 9918 .. 12337 |

Battery percent (linear curve, simple variant):

```
if voltage <= V_min: percent = 0
else if voltage >= V_max: percent = 100
else: percent = round((voltage - V_min) / ((V_max - V_min) / 100))
```

Concrete divisor per family (kept as the original constants for fidelity):

| Family   | Formula |
|----------|---------|
| Sherman / Abrams / Sherman S | `round((v - 7935) / 19.5)` |
| Patton family                | `round((v - 9918) / 24.2)` |
| Lynx family / Sherman L      | `round((v - 11902) / 29.03)` |
| Oryx                         | `round((v - 13886) / 34.125)` |

A "better percents" non-linear variant bends the curve at roughly 90% to
better approximate cell SoC; for a v0.x app, the linear version is fine
and matches the wheel's own LED display closer.

Other per-model behavior:

- `model >= 2` reports valid hardware PWM at offsets 34..35. For `model <= 1` ignore
  the field and compute PWM from speed + current locally.
- `model >= 5` (Lynx and friends) emit smart-BMS frames (section 5).
- `model < 3` accepts the legacy single-byte horn `b`. `model >= 3` requires the
  binary horn blob.
- Sherman Max is not a distinct model id. Field reports place it under `model = 0`
  or `model = 1` depending on firmware version. Display "Sherman" or "Sherman Max"
  using the wheel's reported name, not the model byte.
- Veteran does not expose ride-mode (rookie / intermediate / strict) over BLE; only
  pedals stiffness (h / m / s).

## 8. Capability summary

For our `WheelCapabilities` record:

| Capability       | Veteran value | Notes |
|------------------|---------------|-------|
| `hasHorn`        | true          | `b` or 14-byte blob (per model) |
| `hasLight`       | true          | `SetLightON` / `SetLightOFF` |
| `hasLock`        | true          | 25-byte LdAp frame, no PIN (Lynx S capture, mVer 9) |
| `hasMaxSpeed`    | read-only     | values at offsets 24, 26 are read-only over BLE |
| `hasAlarmSpeed`  | read-only     | same as above |
| `hasVolume`      | false         | no command known |
| `hasDRL`         | false         | no separate DRL command |
| `needsAuthForLock` | false       | no PIN handshake, wheel CRC-validates the frame and locks |

Additional booleans worth tracking:

| Capability       | Value         | Notes |
|------------------|---------------|-------|
| `hasPedalsMode`  | true          | `SETh` / `SETm` / `SETs` |
| `hasResetTrip`   | true          | `CLEARMETER` |
| `hasPwmReadback` | model >= 2    | offsets 34..35 |
| `hasSmartBms`    | model >= 5    | per-cell voltages and BMS temps |
| `signedSpeed`    | configurable  | hardware varies, expose user toggle |

## 9. Open questions

- Does any firmware accept a write command to change max-speed, tiltback, or alarm
  thresholds? Plausibly yes (the official iOS app sets them) but the wire format is
  not publicly documented. Capture from the official app needed.
- The 14-byte horn blob for `model >= 3`: meaning of bytes 4..13 not understood.
  Possibly a session-randomized auth tag or a feature negotiation. Replay works in
  practice; treat as opaque.
- `pnum == 8` settings frame: decoded as the 75-byte configuration settings frame
  (section 5.1).
- Older Sherman firmwares (pre-2020) reportedly used a shorter 24-byte payload
  without offsets 28..35 populated. If you see `LEN < 38`, fall back to: parse
  voltage / speed / distance / current / temp only and treat `model = 0`.
- Negative-current convention: some firmwares emit unsigned current and use a
  separate flag elsewhere; others emit i16 directly. Field-test required.
- "Mode" and "light state" are not in the readback frame; verify on real hardware
  whether any byte we currently treat as zero (e.g. offsets 36..37 in a 38-byte
  payload, or a reserved BMS slot) carries it on newer firmware.

## 10. Attribution

Protocol reference (upstream, GPLv3):
<https://github.com/Wheellog/wheellog.android/blob/master/app/src/main/java/com/cooper/wheellog/utils/VeteranAdapter.java>

Cross-checked against labelled captures collected on physical wheels
(Sherman / Lynx S / Patton / Oryx) and the Electric Unicycle Forum
LeaperKim threads for battery voltage ranges and model identifiers.

No third-party GPL code is copied. All offsets, formulas, and command bytes
here are restated in this project's idiom (`u8`, `u16 BE`, `i16 BE`,
`u32 word-swapped`).
