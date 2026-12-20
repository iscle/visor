# R8 only drops the messages nothing uses: all else stays as written.
-dontobfuscate
-dontoptimize
-keepattributes *
-keep class !com.macedonga.visor.data.proto.**,** { *; }
# Protobuf finds a message's fields by name.
-keepclassmembers class com.macedonga.visor.data.proto.** extends com.google.protobuf.GeneratedMessageLite { <fields>; }

# Asked for only where they are there: the phone's window extensions, and what servers would use of these libraries.
-dontwarn androidx.window.extensions.**
-dontwarn androidx.window.sidecar.**
-dontwarn java.beans.**
-dontwarn java.lang.management.**
