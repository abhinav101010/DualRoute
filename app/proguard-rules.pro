# Keep VPN/Room/Compose model classes used by reflection/serialization if added later.
-keep class com.freeutils.dualroute.data.** { *; }
-keep class com.freeutils.dualroute.core.** { *; }
-dontwarn java.lang.invoke.StringConcatFactory
