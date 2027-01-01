# ViPER4Android UI integration (Stage 2)

This change embeds the ViPER4Android effect UI into Aeri's Settings and connects the controls to the in-process ViPERDSP JNI bridge.

## What is included

- A new `Settings -> ViPER4Android` page using the upstream Compose effect sections and widgets.
- A small Aeri-owned `ViperUiController` in place of the original service/Hilt/Room-backed `MainViewModel`.
- SharedPreferences persistence for the effect state and presets.
- Process-start initialization from `YtmApp`, so saved settings and selected IRS/DDC files are restored even when playback starts from the media notification before the Settings screen is opened.
- Scalar and indexed bool/int/float parameter dispatch through JNI.
- WAV/IRS impulse-response import and VDC DDC profile import into Aeri-private storage. The files are loaded into the in-process DSP when the audio callback drains the command queue.
- The original Aeri `SoundAudioProcessor` remains in the audio chain. ViPER stays disabled by default until the user turns on the Master switch.

## Build

Use the same Android SDK, NDK and CMake configuration as Stage 1. For the ARM64 build:

```sh
./gradlew :player:externalNativeBuildRelease :app:assembleRelease -PaeriAbi=arm64-v8a
```

Required native toolchain packages used by the project:

```sh
sdkmanager --install "ndk;27.3.13750724" "cmake;3.22.1"
```

## Current limitations / testing notes

- The ViPERDSP core currently processes stereo PCM16 and PCM_FLOAT. Other channel layouts pass through unchanged.
- The original service-backed global/per-app routing, AIDL driver, root integration, and system-wide audio effects are intentionally not included.
- Convolver and DDC payloads are passed to the native engine through its audio-thread command queue. Selecting a large impulse response can make the next audio callback do substantial loading work; test with short IRS files first and monitor for playback glitches.
- This workspace's full Android Gradle build was not executed: the environment does not have the Android SDK and could not reach services.gradle.org to download the wrapper distribution. The JNI translation unit passed a strict host syntax check, and the standalone ViPERDSP static library built on the host with compatibility headers forced in. A real ARM64 Android build and device playback test are still required.
- ViPERDSP's upstream README says that the reverse-engineered code has no license / is All Rights Reserved and is for personal use only, not commercial use. Keep this integration private and non-commercial unless permission is obtained from the relevant rights holders.
