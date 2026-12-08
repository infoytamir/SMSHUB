# ---------------------------------------------------------------------------
# Components reached only through the manifest / reflection
# ---------------------------------------------------------------------------
-keep class com.telepulse.portal.MainActivity { *; }
-keep class com.telepulse.portal.LoginActivity { *; }
-keep class com.telepulse.portal.PortalKeepAliveService { *; }
-keep class com.telepulse.portal.OtpCopyReceiver { *; }

# Keep line numbers so crash reports stay readable.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
