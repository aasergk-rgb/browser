-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# apksig is used on-device to sign generated web app APKs
-keep class com.android.apksig.** { *; }
-dontwarn com.android.apksig.**

# readable class / method names in the playback debug log
-keepnames class com.kumo.browser.** { *; }
