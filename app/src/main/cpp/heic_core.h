#pragma once
#include <cstddef>
#include <cstdint>
#include <memory>
#include <vector>
#include <libheif/heif.h>

struct ImageDeleter { void operator()(heif_image* i) const { heif_image_release(i); } };
using Image = std::unique_ptr<heif_image, ImageDeleter>;

/**
 * Decodes the main photo to 8-bit RGBA, already rotated upright. With max_side > 0 the result is
 * scaled so its longer side is at most that. Returns null, with the reason in error, on failure.
 */
Image decode_heic(const uint8_t* data, size_t size, int max_side, const char** error);

/** The photo's EXIF block as stored in the file (a 4-byte offset, then TIFF data), or empty. */
std::vector<uint8_t> read_exif(const uint8_t* data, size_t size);
