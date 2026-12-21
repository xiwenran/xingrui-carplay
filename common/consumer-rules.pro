# =====================================================================
# :common 模块 R8 Keep 规则唯一真源（通过 consumerProguardFiles 自动传递给 App）
# 全局混淆指令（-repackageclasses 等）统一位于根目录 proguard-release-common.pro
# =====================================================================

# 1) JNI 原生方法硬保护（仅保留含 native 方法的类名与原生方法签名，其非 native 成员仍参与混淆）
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}
# C 层 linux_i2c_jni.c 通过 (*env)->FindClass / GetMethodID 动态构造异常，必须显式保留
-keep class com.shilapi.xcertplay.transport.LinuxI2cNativeException {
    public <init>(int, java.lang.String);
}

# 2) Android Manifest 组件双保险保留（aapt2 自动保留之外的兜底）
-keep public class * extends android.app.Activity
-keep public class * extends android.app.Service
-keep public class * extends android.content.BroadcastReceiver
-keep public class * extends android.content.ContentProvider

# 3) Enum / Parcelable / Serializable 运行时基础契约
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keepclassmembers class * implements android.os.Parcelable {
    public static final ** CREATOR;
}
-keepclassmembers class * implements java.io.Serializable {
    static final long serialVersionUID;
    private static final java.io.ObjectStreamField[] serialPersistentFields;
    private void writeObject(java.io.ObjectOutputStream);
    private void readObject(java.io.ObjectInputStream);
    java.lang.Object writeReplace();
    java.lang.Object readResolve();
}

# 4) 局域网内置 HTTP 服务（NanoHTTPD）与车机动态反射 API 静默告警
-keep class fi.iki.elonen.** { *; }
-keep class org.nanohttpd.** { *; }
-dontwarn fi.iki.elonen.**
-dontwarn org.nanohttpd.**
-dontwarn com.ecarx.**
-dontwarn android.car.**
-dontwarn android.os.ServiceManager
-dontwarn sun.misc.**
-dontwarn org.slf4j.**
-dontwarn java.lang.invoke.**
-dontwarn javax.naming.**
-dontwarn javax.annotation.**
