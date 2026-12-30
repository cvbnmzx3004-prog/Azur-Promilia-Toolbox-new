# Release R8 rules for Azur Promilia Toolbox.
# Keep Android components referenced only by AndroidManifest.xml.
# Component class names and constructors must remain stable; other methods can still be optimized.
-keep,allowoptimization class com.azp.defog.App { <init>(); }
-keep,allowoptimization class com.azp.defog.SafeShizukuProvider { <init>(); }
-keep,allowoptimization class com.azp.defog.HomeActivity { <init>(); }
-keep,allowoptimization class com.azp.defog.ServerListActivity { <init>(); }
-keep,allowoptimization class com.azp.defog.MapActivity { <init>(); }
-keep,allowoptimization class com.azp.defog.performance.PerformanceActivity { <init>(); }
-keep,allowoptimization class com.azp.defog.ServerActivity { <init>(); }
-keep,allowoptimization class com.azp.defog.stamina.StaminaActivity { <init>(); }
-keep,allowoptimization class com.azp.defog.overlay.HudActivity { <init>(); }
-keep,allowoptimization class com.azp.defog.localize.LocalizeActivity { <init>(); }
-keep,allowoptimization class com.azp.defog.NoticeActivity { <init>(); }
-keep,allowoptimization class com.azp.defog.LogActivity { <init>(); }
-keep,allowoptimization class com.azp.defog.AboutActivity { <init>(); }
-keep,allowoptimization class com.azp.defog.overlay.HudService { <init>(); }
-keep,allowoptimization class com.azp.defog.stamina.CaptureService { <init>(); }

# Shell.java accesses Shizuku by Class.forName() and reflection.
# Keep reflected class, methods and callback interface names unchanged.
-keep class rikka.shizuku.Shizuku { *; }
-keep interface rikka.shizuku.Shizuku$OnBinderReceivedListener { *; }

# Shizuku provider is referenced from the manifest; retain its runtime implementation.
-keep class rikka.shizuku.ShizukuProvider { *; }

# The app calls generated Shizuku AIDL interfaces and Binder stubs.
-keep class moe.shizuku.server.** { *; }

# Preserve annotation/signature metadata used by runtime libraries and diagnostics.
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod
-keepattributes SourceFile,LineNumberTable


# Shizuku sends the binder to this app as a Parcelable inside a Bundle.
# Android looks the class up by its original name and reads the CREATOR field.
-keep class moe.shizuku.api.BinderContainer { *; }
