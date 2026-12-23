# Preserve kotlinx.serialization metadata, generated serializers, and constructors
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt

-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.apexai.simcore.**$$serializer { *; }
-keepclassmembers class com.apexai.simcore.** {
    *** Companion;
}
-keepclasseswithmembers class com.apexai.simcore.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.apexai.formulamanager.**$$serializer { *; }
-keepclassmembers class com.apexai.formulamanager.** {
    *** Companion;
}
-keepclasseswithmembers class com.apexai.formulamanager.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Preserve enum values() / valueOf() for serialization
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Keep line numbers for crash triage
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
