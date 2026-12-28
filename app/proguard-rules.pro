# Project keeps. The net layer talks JSON through org.json (platform class) and uses
# reflection-free code paths, so nothing needs aggressive keeping beyond Room + ARCore.
-keep class dev.omnex.ar.data.** { *; }
-keepclassmembers class * extends androidx.room.RoomDatabase { <init>(); }
-dontwarn com.google.ar.core.**
-keep class com.google.ar.core.** { *; }
