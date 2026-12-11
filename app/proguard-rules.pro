# Readium 3.0.0 calls this only from FileResource.close with a generated
# PropertyReference0Impl. It is never a Lazy, so the first branch returns
# true before accessing kotlin-reflect.
-assumenosideeffects class org.readium.r2.shared.util.LazyKt {
    public static boolean isLazyInitialized(kotlin.reflect.KProperty0) return true;
}
-dontwarn kotlin.reflect.jvm.KCallablesJvm
