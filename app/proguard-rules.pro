# A ponte JNI chama metodos pelo nome exato; nao renomear.
-keep class br.dev.navegadorginga.Core { native <methods>; }
-keepclasseswithmembernames class * { native <methods>; }

# Ponte JS<->Kotlin das extensoes: o WebView chama pelo nome.
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
# Fronteira AndroidX WebKit <-> WebView do sistema (regras do
# proprio AAR tambem cobrem; explicito aqui por seguranca).
-keep public class org.chromium.support_lib_boundary.* { public *; }
