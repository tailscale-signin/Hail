# Privileged services and daemon names are referenced across process boundaries.
-keep class com.aistra.hail.firewall.shizuku.ShizuWallUserService { *; }
-keep interface com.aistra.hail.firewall.shizuku.IShizuWallUserService { *; }
-keep class com.aistra.hail.firewall.shizuku.IShizuWallUserService$* { *; }
-keep class com.aistra.hail.firewall.daemon.SystemDaemon { *; }
-keepclassmembers class * implements android.os.Parcelable { public static final android.os.Parcelable$Creator CREATOR; }
