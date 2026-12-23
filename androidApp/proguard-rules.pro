# Release builds carry no log statements.
#
# CLAUDE.md security rule 2 forbids key material in logs, exception messages and
# crash reports. Rather than rely on every future call site being careful, R8
# removes the Log calls from release builds outright.
#
# -assumenosideeffects only has an effect under the optimizing configuration,
# which this module uses (proguard-android-optimize.txt).
#
# Caveat worth knowing: this removes the CALL. An argument expression that itself
# has side effects can survive, and an expensive string concatenation may still be
# built and thrown away. So this is a backstop, not a licence to log secrets.
-assumenosideeffects class android.util.Log {
    public static boolean isLoggable(java.lang.String, int);
    public static int v(...);
    public static int d(...);
    public static int i(...);
    public static int w(...);
    public static int e(...);
    public static int wtf(...);
    public static int println(...);
    public static java.lang.String getStackTraceString(java.lang.Throwable);
}

# ---------------------------------------------------------------------------
# libsodium, JNA and the native loader.
#
# Proven on phones: the minified release build ran setup, unlock, the recovery
# phrase reset, the camera, the viewer and the player on the OnePlus (P7.4,
# API 36) and the S25 Ultra (P8.1, API 37). Every one of those calls libsodium
# through JNA. If a rule here is changed, walk that flow again on a phone with
# the release build (docs/TEST_PLAN.md, "Release build").
#
# JNA binds native functions by reflection over interface names and method names,
# so neither can be renamed or removed.
-keep class com.sun.jna.** { *; }
-keepclassmembers class * extends com.sun.jna.** { public *; }
-dontwarn java.awt.**

# The JNA interface the bindings declare, plus the libsodium bindings themselves.
-keep class com.ionspin.kotlin.crypto.JnaLibsodiumInterface { *; }
-keep class com.ionspin.kotlin.crypto.** { *; }

# goterl resource-loader extracts the bundled native library at runtime.
-keep class com.goterl.resourceloader.** { *; }
-dontwarn com.goterl.**

# No kotlinx.serialization rules here, on purpose: the library ships its own R8
# rules inside its jar, and the generated serializers they keep are what the
# manifest codec (spec §6.3) uses. Every unlock decodes the manifest, so the
# release-build runs above prove them too. Add a rule here only if a release
# build fails without it.

# ---------------------------------------------------------------------------
# ONNX Runtime (P34.3, the doc scanner's corner model).
#
# Its native library finds Java classes, fields and constructors by name over JNI (OnnxTensor, OrtSession$Result,
# OnnxMap, OnnxSequence, OrtException, OrtProviderOptions and more, across the whole ai.onnxruntime package), so
# R8 may neither rename nor remove any of them; keeping the whole package is what Sealed Scan ships
# (narrower rules would need every JNI lookup listed by hand). The AAR's consumer rules already keep its telemetry
# classes; those are dead code here, since the provider that starts them is removed from the manifest and telemetry is turned off in code (rule 3).
# Risk R3: walk the scanner on a phone with the minified build after any change here (plan §8 item 16).
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**
