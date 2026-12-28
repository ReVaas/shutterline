// Decodes a HEIC on a computer, to test files from a camera: heic_check in.heic out.ppm [max_side]
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <fstream>
#include <iterator>
#include "heic_core.h"

int main(int argc, char** argv) {
    if (argc < 3) return 2;
    std::ifstream in(argv[1], std::ios::binary);
    std::vector<uint8_t> file((std::istreambuf_iterator<char>(in)), {});
    const auto start = std::chrono::steady_clock::now();
    const char* error = "";
    Image image = decode_heic(file.data(), file.size(), argc > 3 ? std::atoi(argv[3]) : 0, &error);
    if (!image) { std::fprintf(stderr, "%s\n", error); return 1; }
    const int w = heif_image_get_width(image.get(), heif_channel_interleaved);
    const int h = heif_image_get_height(image.get(), heif_channel_interleaved);
    std::printf("%dx%d in %.1f s, %zu bytes of EXIF\n", w, h,
                std::chrono::duration<double>(std::chrono::steady_clock::now() - start).count(), read_exif(file.data(), file.size()).size());
    int stride = 0;
    const uint8_t* p = heif_image_get_plane_readonly(image.get(), heif_channel_interleaved, &stride);
    std::ofstream out(argv[2], std::ios::binary);
    out << "P6\n" << w << ' ' << h << "\n255\n";
    for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) out.write(reinterpret_cast<const char*>(p + size_t(y) * stride + x * 4), 3);
}
