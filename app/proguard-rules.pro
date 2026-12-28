# Keep exception class names readable in the shareable connection log.
-keepnames class * extends java.lang.Throwable

# Called by name from native code (app/src/main/cpp/heic_jni.cpp).
-keep class dev.revaas.shutterline.storage.HeicDecoder { *; }
