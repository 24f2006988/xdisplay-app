# Keep JNI entry point class and its native methods intact even if minification is enabled.
-keep class com.xdisplay.NativeEngine {
    *;
}
-keepclasseswithmembernames class * {
    native <methods>;
}
