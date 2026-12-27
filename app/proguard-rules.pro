# A ponte JNI chama metodos pelo nome exato; nao renomear.
-keep class br.dev.navegadorginga.Core { native <methods>; }
-keepclasseswithmembernames class * { native <methods>; }
