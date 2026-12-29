# gomobile 生成的类（kitecore.Kitecore）通过 JNI 调 Go，不能被裁掉
-keep class kitecore.** { *; }
-keep class go.** { *; }
