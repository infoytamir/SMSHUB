# ---------------------------------------------------------------------------
# WebView JavaScript bridge
#
# The web app calls these methods by name through window.TelePulseNative, so
# both the class and every member name must survive R8 in the release build.
# ---------------------------------------------------------------------------
-keep class com.telepulse.portal.PortalBridge { *; }

-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# Keep runtime annotations (needed for @JavascriptInterface to stay readable).
-keepattributes *Annotation*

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