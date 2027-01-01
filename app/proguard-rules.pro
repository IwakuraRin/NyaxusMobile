# WebView calls annotated bridge methods by name from the document-start script.
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
