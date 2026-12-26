# Cầu nối JS <-> Java: tên lớp và các hàm @JavascriptInterface phải được giữ nguyên
# (nếu bị R8 đổi tên/xóa thì inject.js gọi YT480.* sẽ không còn tác dụng).
-keepattributes JavascriptInterface
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keep class com.lite.yt480.MainActivity$Bridge { *; }
