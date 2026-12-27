# 项目专用 ProGuard / R8 规则

# ZXing 扫码（含 JourneyApps 封装）
-keep class com.google.zxing.** { *; }
-keep class com.journeyapps.** { *; }
-dontwarn com.google.zxing.**
-dontwarn com.journeyapps.**

# Shizuku（API + Provider，Manifest 里声明了 rikka.shizuku.ShizukuProvider）
-keep class rikka.shizuku.** { *; }
-keep class dev.rikka.shizuku.** { *; }
-dontwarn dev.rikka.shizuku.**

# Google Play 服务 / MLKit 扫码
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.** { *; }
-dontwarn com.google.mlkit.**
-dontwarn com.google.android.gms.**

# App 自身全部保活（Manifest 组件、服务、Receiver、Provider 不会被删/改名）
-keep class com.example.roamkeep.** { *; }
