#include <android/bitmap.h>
#include <cstring>
#include <jni.h>
#include <new>
#include "heic_core.h"

namespace {
/** The Java array's bytes, released on scope exit. */
struct Bytes {
    JNIEnv* env;
    jbyteArray array;
    jbyte* data;
    Bytes(JNIEnv* e, jbyteArray a) : env(e), array(a), data(e->GetByteArrayElements(a, nullptr)) {}
    ~Bytes() { if (data) env->ReleaseByteArrayElements(array, data, JNI_ABORT); }
    const uint8_t* get() const { return reinterpret_cast<const uint8_t*>(data); }
    size_t size() const { return env->GetArrayLength(array); }
};
}

extern "C" JNIEXPORT jobject JNICALL
Java_dev_revaas_shutterline_storage_HeicDecoder_decodeNative(JNIEnv* env, jobject self, jbyteArray file, jint max_side) {
    const char* error = "not enough memory";
    try {
        Image image;
        {
            Bytes bytes(env, file);
            if (bytes.data) image = decode_heic(bytes.get(), bytes.size(), max_side, &error);
        }
        if (image) {
            const int width = heif_image_get_width(image.get(), heif_channel_interleaved);
            const int height = heif_image_get_height(image.get(), heif_channel_interleaved);
            jmethodID create = env->GetMethodID(env->GetObjectClass(self), "newBitmap", "(II)Landroid/graphics/Bitmap;");
            jobject bitmap = create ? env->CallObjectMethod(self, create, width, height) : nullptr;
            if (env->ExceptionCheck()) return nullptr;
            int from_stride = 0;
            const uint8_t* from = heif_image_get_plane_readonly(image.get(), heif_channel_interleaved, &from_stride);
            AndroidBitmapInfo info;
            void* to = nullptr;
            if (from && AndroidBitmap_getInfo(env, bitmap, &info) == 0 && AndroidBitmap_lockPixels(env, bitmap, &to) == 0) {
                for (int y = 0; y < height; y++) {
                    std::memcpy(static_cast<uint8_t*>(to) + size_t(y) * info.stride, from + size_t(y) * from_stride, size_t(width) * 4);
                }
                AndroidBitmap_unlockPixels(env, bitmap);
                return bitmap;
            }
            error = "the picture couldn't be read";
        }
    } catch (const std::bad_alloc&) {
    }
    env->ThrowNew(env->FindClass("java/io/IOException"), error);
    return nullptr;
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_dev_revaas_shutterline_storage_HeicDecoder_exifNative(JNIEnv* env, jobject, jbyteArray file) {
    try {
        std::vector<uint8_t> exif;
        {
            Bytes bytes(env, file);
            if (bytes.data) exif = read_exif(bytes.get(), bytes.size());
        }
        if (exif.empty()) return nullptr;
        jbyteArray out = env->NewByteArray(static_cast<jsize>(exif.size()));
        if (out) env->SetByteArrayRegion(out, 0, static_cast<jsize>(exif.size()), reinterpret_cast<const jbyte*>(exif.data()));
        return out;
    } catch (const std::bad_alloc&) {
        return nullptr;
    }
}
