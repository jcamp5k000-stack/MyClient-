# Size-only shrinking: remove unused code and resources, but do NOT rename anything and do NOT optimize.
# (The relay uses reflection and Class.forName on the protocol library, so names must stay as they are.)
-dontobfuscate
-dontoptimize

# Reflection / by-name loading targets: keep completely.
-keep class dev.myclient.** { *; }
-keep class org.cloudburstmc.** { *; }
-keep class org.allaymc.** { *; }
-keep class com.nukkitx.** { *; }
-keep class io.netty.** { *; }
-keep class net.raphimc.** { *; }
-keep class org.jose4j.** { *; }
-keep class org.bitbucket.b_c.** { *; }
-keep class io.jsonwebtoken.** { *; }
-keep class com.google.gson.** { *; }
-keep class org.slf4j.** { *; }

-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,Exceptions,RuntimeVisibleAnnotations,RuntimeVisibleParameterAnnotations,AnnotationDefault

# Server libraries reference many desktop-Java classes that do not exist on Android; they are never reached.
-dontwarn **
