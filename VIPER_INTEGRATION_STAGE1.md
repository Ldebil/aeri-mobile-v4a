# Aeri + ViPERDSP integration — Stage 1

- ViPERDSP source is vendored at `player/src/main/cpp/ViPERDSP`.
- `libviper_jni.so` is built by Android Gradle Plugin / CMake for arm64-v8a.
- `ViPERAudioProcessor` is registered after the existing `SoundAudioProcessor`.
- ViPER is disabled by default (`ViPERRuntime.enabled = false`).
- Existing Aeri EQ / SoundChain code is not removed or modified.
- UI, preference persistence, parameter mapping, DDC and Convolver kernel loading
  are intentionally deferred to later stages.

The native core expects stereo interleaved float frames. The JNI adapter accepts
Media3 stereo PCM float or PCM16 and converts PCM16 to float for processing.
Non-stereo streams are passed through unchanged.

> Stage 2 now adds the in-app ViPER UI, persisted settings, scalar/indexed parameter
> mapping, and IRS/VDC import. See `VIPER_UI_STAGE2.md` for the current integration
> scope and remaining test limitations.
