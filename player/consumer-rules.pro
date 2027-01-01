# Media3, OkHttp and coroutines ship their own R8 rules; nothing extra needed yet.
# JNI methods are resolved explicitly from JNI_OnLoad. Keep the class and method names stable.
-keep class io.github.grapedjuice.ytmrs.player.ViPERAudioProcessor { *; }
