# kotlinx.serialization: keep generated serializers for models and navigation destinations.
-keepattributes *Annotation*, InnerClasses
-keep,includedescriptorclasses class net.calibredroid.**$$serializer { *; }
-keepclassmembers class net.calibredroid.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
# Retrofit interfaces
-keep,allowobfuscation interface net.calibredroid.network.CalibreApi
-keepattributes Signature, Exceptions
