# gomobile 合并绑定生成的类（kitecore.Kitecore / libbox.* / go.*）通过 JNI 调 Go，不能被裁掉或改名
-keep class kitecore.** { *; }
-keep class libbox.** { *; }
-keep class go.** { *; }
-keep interface kitecore.** { *; }
-keep interface libbox.** { *; }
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
# SnakeYAML 的 JavaBean 内省路径引用 java.beans.*（Android 无此包）；
# 我们只用 SafeConstructor 加载 Map/List，不会走到该路径，忽略 R8 的 missing class 报错。
-dontwarn java.beans.**

-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}
