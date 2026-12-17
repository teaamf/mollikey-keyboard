# kotlinx.serialization ships its own R8 rules for generated serializers. Configuration and compiled-bundle classes
# are also decoded from stored JSON written by older builds, so keep their serializers and names stable.
-keep,includedescriptorclasses class dev.mollikey.core.**$$serializer { *; }
-keepclassmembers class dev.mollikey.core.** { *** Companion; }
-keepclasseswithmembers class dev.mollikey.core.** { kotlinx.serialization.KSerializer serializer(...); }
-keepattributes *Annotation*, InnerClasses
