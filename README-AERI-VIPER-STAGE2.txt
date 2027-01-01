Aeri + ViPERDSP — Stage 2 overlay
================================

This ZIP is a source overlay for the Stage 1 laboratory checkout that you supplied.
It is NOT a complete Aeri source archive and does not contain SDKs, build outputs,
APK files, local.properties, or Git metadata.

Apply it only to your laboratory clone:

  cd ~/aeri-viper-lab/aeri-mobile
  unzip -o ~/Pobrane/aeri-viper-stage2-overlay.zip
  git diff --check
  ./gradlew :player:externalNativeBuildRelease :app:assembleRelease -PaeriAbi=arm64-v8a

Do not extract it over ~/aeri-mobile (your untouched original project).

The ViPER Master switch defaults to OFF. The existing Aeri SoundAudioProcessor and
Equalizer page remain in place. The new page is Settings -> ViPER4Android.
The player module follows the same -PaeriAbi setting as the app (ARM64 or ARMv7).

The Android/NDK build must be run on your CachyOS machine; this environment could
not run the Android Gradle build because the Android SDK is not present and the
Gradle wrapper distribution could not be downloaded. Host-side native checks and
resource/whitespace checks passed, but that is not a substitute for your ARM64 build.

The upstream ViPERDSP repository describes itself as personal-use only and
non-commercial. This overlay makes no additional license grant.
