# Preserve AIDL interfaces, stubs, proxies, and Parcelable models across Binder IPC
-keep class org.bindx.core.** { *; }
-keepclassmembers class * implements android.os.Parcelable {
    public static final android.os.Parcelable$Creator CREATOR;
}
