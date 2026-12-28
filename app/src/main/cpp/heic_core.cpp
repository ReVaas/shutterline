#include "heic_core.h"
#include <algorithm>

namespace {
struct ContextDeleter { void operator()(heif_context* c) const { heif_context_free(c); } };
struct HandleDeleter { void operator()(heif_image_handle* h) const { heif_image_handle_release(h); } };
struct OptionsDeleter { void operator()(heif_decoding_options* o) const { heif_decoding_options_free(o); } };
using Context = std::unique_ptr<heif_context, ContextDeleter>;
using Handle = std::unique_ptr<heif_image_handle, HandleDeleter>;

/** data must outlive the context. */
Handle open_primary(Context& context, const uint8_t* data, size_t size, const char** error) {
    context.reset(heif_context_alloc());
    heif_image_handle* handle = nullptr;
    heif_error e = heif_context_read_from_memory_without_copy(context.get(), data, size, nullptr);
    if (e.code == heif_error_Ok) e = heif_context_get_primary_image_handle(context.get(), &handle);
    if (e.code != heif_error_Ok) *error = "not a readable HEIC file";
    return Handle(handle);
}

int longer_side(const heif_image_handle* h) {
    return std::max(heif_image_handle_get_width(h), heif_image_handle_get_height(h));
}
}

Image decode_heic(const uint8_t* data, size_t size, int max_side, const char** error) {
    Context context;
    Handle handle = open_primary(context, data, size, error);
    if (!handle) return nullptr;

    // A stored preview is far quicker, when it is big enough for what is being shown.
    if (max_side > 0 && heif_image_handle_get_number_of_thumbnails(handle.get()) > 0) {
        heif_item_id id;
        heif_image_handle* found = nullptr;
        if (heif_image_handle_get_list_of_thumbnail_IDs(handle.get(), &id, 1) == 1 &&
            heif_image_handle_get_thumbnail(handle.get(), id, &found).code == heif_error_Ok) {
            Handle preview(found);
            if (longer_side(preview.get()) >= max_side) handle = std::move(preview);
        }
    }

    std::unique_ptr<heif_decoding_options, OptionsDeleter> options(heif_decoding_options_alloc());
    options->convert_hdr_to_8bit = 1;
    heif_image* raw = nullptr;
    heif_error e = heif_decode_image(handle.get(), &raw, heif_colorspace_RGB, heif_chroma_interleaved_RGBA, options.get());
    if (e.code != heif_error_Ok) {
        *error = "this kind of HEIC can't be decoded";
        return nullptr;
    }
    Image image(raw);

    const int width = heif_image_get_width(image.get(), heif_channel_interleaved);
    const int height = heif_image_get_height(image.get(), heif_channel_interleaved);
    const int side = std::max(width, height);
    if (max_side > 0 && side > max_side) {
        heif_image* scaled = nullptr;
        e = heif_image_scale_image(image.get(), &scaled, std::max<int>(1, int64_t(width) * max_side / side),
                                   std::max<int>(1, int64_t(height) * max_side / side), nullptr);
        if (e.code != heif_error_Ok) {
            *error = "the picture couldn't be resized";
            return nullptr;
        }
        image.reset(scaled);
    }
    return image;
}

std::vector<uint8_t> read_exif(const uint8_t* data, size_t size) {
    Context context;
    const char* error = nullptr;
    Handle handle = open_primary(context, data, size, &error);
    heif_item_id id;
    if (!handle || heif_image_handle_get_list_of_metadata_block_IDs(handle.get(), "Exif", &id, 1) != 1) return {};
    std::vector<uint8_t> exif(heif_image_handle_get_metadata_size(handle.get(), id));
    if (exif.empty() || heif_image_handle_get_metadata(handle.get(), id, exif.data()).code != heif_error_Ok) return {};
    return exif;
}
