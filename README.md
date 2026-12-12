# P200 Thermal

Android app and Linux tooling for the **InfiRay / IRay P200** pocket thermal camera
(`12d1:4341`, "Iray MCamera"). The app package is still `live.foxnet.thermal`;
the launcher label is **P200 Thermal**.

> This is an independent, reverse-engineered project. It is not affiliated with
> InfiRay / IRay Technology. The Android UVC host path is derived from the
> `libuvc` Android example; the library in `src/`, `include/` and `test/` comes
> from [libuvc](https://github.com/libuvc/libuvc) (see `LICENSE.txt`).

## What works

- **USB UVC live preview** — MJPEG 1280×720 @ 30 fps by default; 640×360,
  1920×1080 and YUY2 640×480 are selectable. Resolution choice survives USB
  reconnects. Frames are decoded with Android's `AImageDecoder` (H.264 is
  advertised by the camera but intentionally not used).
- **Preview scaling** — `Source` (native aspect, letterboxed), `Center` (cover,
  center-cropped), `Stretch` (distort to fill), `Fill` (fit whole frame), plus
  fixed aspect ratios. Rotation and horizontal/vertical mirror are display-only.
- **Full-screen mode** — double-tap the preview or use the floating **Hide UI /
  Show UI** button. The control panel and system bars collapse; the button is
  inset-aware so it clears status bars and display cutouts.
- **Camera Wi-Fi** — joins the `ThermalCamera` hotspot with `WifiNetworkSpecifier`
  (local-only, no internet fallback), binds the app process to that `Network`,
  and exposes an HTTP media browser for the camera SD card (`DCIM/` thumbnails,
  full-image viewer, downloads for non-images).
- **XU probe** — read-only inspection of extension unit 10 on the camera.
- **Stream watchdog** — detects stalled frames, soft-restarts the stream, then
  escalates to a bus-level `USBDEVFS_RESET` if two soft restarts fail.
- **Audio-free, vendor-write-free** — the app never writes vendor extension
  controls or unknown firmware files to the camera.

## What does not work

- **Brightness**. The P200 advertises UVC Processing Unit brightness (unit 2,
  selector 2) with `MIN=0 MAX=100 DEF=50`, and accepts writes, but `GET_CUR`
  never changes. Every UVC control on this camera (including XU unit 10) is a
  firmware stub, so the old brightness slider was removed.
- **Wi-Fi video streaming**. The camera only serves static HTTP on port 80 and
  its vendor daemon on port 6000. There is no RTSP service, no HTTP `/api/*`,
  and the official InfiRay app cannot discover this firmware. Live video is USB
  UVC only.
- **Shell over the network**. All AA commands on port 6000 were mapped, but no
  write changes camera state, and FTP/ADB/gdbserver are not listening. A shell
  requires a firmware dump via SPI/UART hardware.

## Build

The Gradle project lives in `examples/android/`. Native code uses a bundled
libusb + libuvc via CMake `FetchContent`; set `ANDROID_HOME` and build with:

```sh
cd examples/android
ANDROID_HOME=/path/to/android-sdk ./gradlew --no-daemon assembleDebug
# output: app/build/outputs/apk/debug/app-debug.apk
```

A debug pre-release APK is published at
<https://github.com/Foxnet-Lab/P200-Thermal/releases/tag/v0.1.0-pre>.

## Linux probe tools

`tools/` contains small libuvc-based utilities used to map the camera:

| Tool | Purpose |
|---|---|
| `p200_probe.c` | device descriptor, control reads, brightness write/readback, optional stream test |
| `p200_controls.c` | exhaustive read-only unit/selector map |
| `p200_writetest.c` | write/readback tests for CT, PU and XU controls |
| `p200_view.c` | SDL2 MJPEG viewer at 1280×720 |

Build (from the repository root):

```sh
cmake -S . -B build-linux -DBUILD_EXAMPLE=OFF -DENABLE_UVC_DEBUGGING=ON
cmake --build build-linux -j4
gcc tools/p200_probe.c -Iinclude -Ibuild-linux/include -Lbuild-linux \
    -luvc -lusb-1.0 -lpthread -o p200_probe
# needs libusb-1.0-0-dev, libjpeg-dev and (for the viewer) libsdl2-dev
sudo env LD_LIBRARY_PATH=$PWD/build-linux ./p200_probe
```

## Protocol notes

Port 6000 speaks a framed AA protocol:

```
AA | payload_len+4 | flag=2 | cmd | sub | payload | sum8(header+payload) | EB | AA
55 | len | cmd | 33 | data | sum | EB | AA     (response)
```

The camera firmware's `video` binary contains a dispatch table mapping command
IDs `0x00`–`0x2D` to names such as `CMD_ARGSETTING`, `CMD_GET_ARGSETTING`,
`CMD_HEART`, `CMD_GET_SYS_PN` and `CMD_GET_DEVICE_INFO`. Command `0x70` returns
the product number `EF12010100`, `0x75` returns `20200107`. Commands `>= 0x86`
crash the vendor daemon. Full observed responses are in the project history.

## Hardware / firmware caveats

- Several other InfiRay models (PH35, PH35+ X6A, XL19/XL25, AFFO AH) use the
  same Rockchip RV1108 platform and the same 18 MB flash layout. Their public
  firmware images all ship `adbd` and `gdbserver` disabled in `rcS`.
- **Do not flash a PH35/XL19/AFFO image to the P200** — different calibration
  and hardware revision make bricking likely. No public P200 firmware image
  was found.
- The FCC photos show an unpopulated 8-pad debug header (likely UART) and a
  Winbond SPI flash. A shell requires a dump first: use a 3.3 V CH341A + SOIC-8
  clip, or a 3.3 V USB-TTL adapter on the header. **Never connect RS-232
  directly to the pads.**

## License

The libuvc library code retains its original license (`LICENSE.txt`). The
Android application code and tools in this repository are provided as-is for
 experimentation.
