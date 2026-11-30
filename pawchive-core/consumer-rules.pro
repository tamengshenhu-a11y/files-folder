# Rules every app that embeds :pawchive-core needs in its release build.

# Retrofit/Gson rely on generic signatures and runtime annotations.
-keepattributes Signature,InnerClasses,EnclosingMethod
-keepattributes RuntimeVisibleAnnotations,RuntimeVisibleParameterAnnotations,AnnotationDefault

# DTO payload fields parsed reflectively by Gson.
-keepclassmembers class su.afk.kemonos.**.dto.** {
    <fields>;
}

# junrar logs through SLF4J. The nop binding supplies the binder; this keeps
# R8 from failing if a caller still names the optional class.
-dontwarn org.slf4j.impl.StaticLoggerBinder
