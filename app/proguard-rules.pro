# Shrink only: no renaming, no rewriting.
-dontobfuscate
-dontoptimize
# the 3D car page calls these by name
-keepclassmembers class * { @android.webkit.JavascriptInterface <methods>; }
-keepclassmembers enum * { public static **[] values(); public static ** valueOf(java.lang.String); }
# classes the system creates from the manifest or by reflection
-keep class com.example.fiskertemp.LogShare { *; }
-keep class * extends android.content.BroadcastReceiver { *; }
-keep class * extends android.app.Service { *; }
-keep class * extends android.view.View { <init>(...); }
-dontwarn **
