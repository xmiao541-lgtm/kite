# gomobile 生成的类（kitecore.Kitecore / go.*）通过 JNI 调 Go，不能被裁掉或改名
-keep class kitecore.** { *; }
-keep class go.** { *; }
-keep interface kitecore.** { *; }
-keepclasseswithmembernames class * {
    native <methods>;
}

# 保持注解与泛型签名（Compose / WorkManager / Kotlin 反射需要）
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod, Exceptions

# ZXing / CameraX 运行时按类名构造
-keep class com.google.zxing.** { *; }
-keep class androidx.camera.** { *; }

# WorkManager Worker 由系统反射实例化
-keep class com.kite.proxy.work.** { *; }

# 保留自定义异常与数据类的字段名（org.json 序列化不依赖字段名，但日志可读性更好）
-keep class com.kite.proxy.data.** { *; }
-keep class com.kite.proxy.parser.** { *; }

# 去掉 Kotlin 内联元数据以外的调试日志调用（保留 Exception 构造）
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}
