# Building

Compiling the native parts is a process separate from Gradle and the app won't work if you skip this.

This process is supported on Linux and macOS. Windows (or WSL) will **not** work.

## Download dependencies

mpvNova applies `patches/mpv-dovi-fel-toggle.patch` to its pinned mpv source during dependency download. This makes enhancement-layer decoding default-off while retaining the base layer and in-band Dolby Vision RPU metadata. The patch covers decoder packet filtering and enhancement-stream creation/pairing; disabling only the output enhancement filter is not equivalent. The native CI workflow verifies the patch and that curl remains enabled.

After an mpv revision change, check the patch against that revision and rebuild every shipped ABI. It can be enabled from **Settings > Advanced > Device compatibility > Dolby Vision FEL decoding** or overridden with `vd-lavc-dovi-fel=yes` in `mpv.conf`, set before file loading. See the [settings guide](../docs/settings-guide.md#decoders-and-device-compatibility) for user-facing behavior and limitations.

`download.sh` will take care of installing the Android SDK, NDK and downloading the sources.

If you're running on Debian/Ubuntu or RHEL/Fedora it will also install the necessary dependencies for you.

```sh
./download.sh
```

If you already have the Android SDK installed you can symlink `android-sdk-linux` to your SDK root
before running the script and the necessary SDK packages will still be installed.

A matching NDK version (inside the SDK) will be picked up automatically or downloaded and installed otherwise.

## Build

```sh
./buildall.sh
```

Run `buildall.sh` with `--clean` to clean the build directories before building.
For a guaranteed clean build also run `rm -rf prefix` beforehand.

By default this will build only for 32-bit ARM (`armv7l`).
You probably want to build for AArch64 too, and perhaps Intel x86.

To do this run one (or more) of these commands **before** ./buildall.sh:
```sh
./buildall.sh --arch arm64 mpv
./buildall.sh --arch x86 mpv
./buildall.sh --arch x86_64 mpv
```

# Developing

## Getting logs

```sh
adb logcat # get all logs, useful when drivers/vendor libs output to logcat
adb logcat -s mpv # get only mpv logs
```

## Rebuilding a single component

If you've made changes to a single component (e.g. ffmpeg or mpv) and want a new build you can of course just run ./buildall.sh but it's also possible to just build a single component like this:

```sh
./buildall.sh -n ffmpeg
# optional: add --clean to build from a clean state
```

Note that you might need to rebuild for other architectures (`--arch`) too depending on your device.

Afterwards, build the app and install the APK:

```sh
./buildall.sh -n
adb install -r ../app/build/outputs/apk/default/debug/app-default-universal-debug.apk
```

## Using Android Studio

You can use Android Studio to develop the Java part of the codebase. Before using it, make sure to build the project at least once by following the steps in the **Build** section.

You should point Android Studio to the existing SDK installation at `buildscripts/sdk/android-sdk-linux`.
Then click "Open an existing Android Studio project" and select this repository root.

Note that Android Studio and the GitHub build workflow package the bundled native
libraries from `app/src/main/jniLibs` as-is. Do not rebuild or replace those
libraries as part of normal app work.

If you intentionally change libraries (ffmpeg, mpv, ...) or the app's native
code (`app/src/main/jni/*`), rebuild native code separately with:

```sh
./buildall.sh -n
```

then build the project from Android Studio.
