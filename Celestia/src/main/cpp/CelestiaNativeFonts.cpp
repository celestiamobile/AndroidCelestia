#include "CelestiaSystemFonts.h"

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <limits>
#include <memory>
#include <string>
#include <unordered_map>
#include <utility>
#include <vector>

#include <android/api-level.h>
#include <android/font.h>
#include <android/font_matcher.h>
#include <dlfcn.h>
#include <ft2build.h>
#include FT_FREETYPE_H
#include FT_MULTIPLE_MASTERS_H
#include FT_SYNTHESIS_H
#include <unicode/ubidi.h>
#include <unicode/uloc.h>
#include <unicode/utf16.h>

#include <celttf/fontprovider.h>
#include <celutil/logger.h>
#include <celutil/unicode.h>

namespace
{

namespace font = celestia::font;
using celestia::util::GetLogger;

struct AndroidFonts
{
    ~AndroidFonts()
    {
        if (library)
            dlclose(library);
    }

    bool load()
    {
        library = dlopen("libandroid.so", RTLD_NOW | RTLD_LOCAL);
        if (!library)
        {
            GetLogger()->error("Could not load Android font APIs: {}\n", dlerror());
            return false;
        }
#define LOAD_FONT_API(name) \
        name = reinterpret_cast<decltype(name)>(dlsym(library, #name)); \
        if (!name) \
        { \
            GetLogger()->error("Missing Android font API: {}\n", #name); \
            return false; \
        }
        LOAD_FONT_API(AFontMatcher_create)
        LOAD_FONT_API(AFontMatcher_destroy)
        LOAD_FONT_API(AFontMatcher_setStyle)
        LOAD_FONT_API(AFontMatcher_setLocales)
        LOAD_FONT_API(AFontMatcher_match)
        LOAD_FONT_API(AFont_close)
        LOAD_FONT_API(AFont_getFontFilePath)
        LOAD_FONT_API(AFont_getCollectionIndex)
        LOAD_FONT_API(AFont_getAxisCount)
        LOAD_FONT_API(AFont_getAxisTag)
        LOAD_FONT_API(AFont_getAxisValue)
        LOAD_FONT_API(AFont_getWeight)
#undef LOAD_FONT_API
        return true;
    }

    void* library{nullptr};
    // Resolve API-29 functions dynamically so the library still loads on API 24.
    AFontMatcher* (*AFontMatcher_create)(){nullptr};
    void (*AFontMatcher_destroy)(AFontMatcher*){nullptr};
    void (*AFontMatcher_setStyle)(AFontMatcher*, std::uint16_t, bool){nullptr};
    void (*AFontMatcher_setLocales)(AFontMatcher*, const char*){nullptr};
    AFont* (*AFontMatcher_match)(const AFontMatcher*, const char*, const std::uint16_t*,
                                std::uint32_t, std::uint32_t*){nullptr};
    void (*AFont_close)(AFont*){nullptr};
    const char* (*AFont_getFontFilePath)(const AFont*){nullptr};
    std::size_t (*AFont_getCollectionIndex)(const AFont*){nullptr};
    std::size_t (*AFont_getAxisCount)(const AFont*){nullptr};
    std::uint32_t (*AFont_getAxisTag)(const AFont*, std::uint32_t){nullptr};
    float (*AFont_getAxisValue)(const AFont*, std::uint32_t){nullptr};
    std::uint16_t (*AFont_getWeight)(const AFont*){nullptr};
};

struct Library
{
    ~Library()
    {
        if (value)
            FT_Done_FreeType(value);
    }
    FT_Library value{nullptr};
};

struct Axis
{
    FT_ULong tag;
    FT_Fixed value;
    bool operator==(const Axis&) const = default;
};

struct Face final : font::Face
{
    explicit Face(std::shared_ptr<Library> library) : library(std::move(library)) {}
    std::shared_ptr<Library> library;
    std::string path;
    int index{0};
    std::vector<Axis> axes;
    std::unique_ptr<FT_FaceRec_, decltype(&FT_Done_Face)> value{nullptr, FT_Done_Face};
    float rasterScale{1.0f};
    bool embolden{false};
};

struct Glyph
{
    std::shared_ptr<Face> face;
    std::uint32_t index{0};
    float advance{0};
};

class Session final : public font::Session
{
public:
    Session(std::shared_ptr<AndroidFonts> api, std::shared_ptr<Library> library,
            const font::Request& request) :
        api(std::move(api)), library(std::move(library)), request(request),
        matcher(this->api->AFontMatcher_create(), this->api->AFontMatcher_destroy),
        bidi(ubidi_open(), ubidi_close)
    {
    }

    bool initialize()
    {
        if (!matcher || !bidi || !std::isfinite(request.pixelSize) || request.pixelSize <= 0
            || request.pixelSize > 1024 || request.collectionIndex < 0)
        {
            GetLogger()->error("Invalid Android native font request or allocation failure\n");
            return false;
        }
        api->AFontMatcher_setStyle(matcher.get(), request.bold ? 700 : 400, false);
        if (!request.locale.empty())
        {
            std::array<char, ULOC_FULLNAME_CAPACITY> locale{};
            UErrorCode error = U_ZERO_ERROR;
            auto length = uloc_toLanguageTag(request.locale.c_str(), locale.data(),
                static_cast<std::int32_t>(locale.size()), true, &error);
            if (U_FAILURE(error) || length >= static_cast<std::int32_t>(locale.size()))
            {
                GetLogger()->error("Invalid Android native font locale: {}\n", u_errorName(error));
                return false;
            }
            api->AFontMatcher_setLocales(matcher.get(), locale.data());
        }
        primary = request.path.empty() ? match(u"M") : load(request.path.string(), request.collectionIndex, {}, 0);
        if (!primary)
            return false;
        const auto& metrics = primary->value->size->metrics;
        fontMetrics = {metrics.ascender / 64.0f * primary->rasterScale,
                       -metrics.descender / 64.0f * primary->rasterScale};
        return true;
    }

    font::Metrics metrics() const override
    {
        return fontMetrics;
    }

    bool shape(std::u16string_view text, font::Layout& output) override
    {
        output = {};
        if (text.empty())
            return true;
        if (text.size() > static_cast<std::size_t>(std::numeric_limits<std::int32_t>::max()))
        {
            GetLogger()->error("Android native font text exceeds ICU limits\n");
            return false;
        }
        bool plain = request.direction != font::Direction::RightToLeft
            && std::all_of(text.begin(), text.end(), [](char16_t ch) { return ch >= 0x20 && ch <= 0x7e; });
        if (!plain)
        {
            using celestia::util::ApplyBidiAndShaping;
            using celestia::util::ConversionOption;
            if (request.direction == font::Direction::Auto)
            {
                if (!ApplyBidiAndShaping(text, visual,
                    ConversionOption::ArabicShaping | ConversionOption::BidiReordering))
                {
                    GetLogger()->error("Android native ICU text conversion failed\n");
                    return false;
                }
            }
            else
            {
                if (!ApplyBidiAndShaping(text, arabic, ConversionOption::ArabicShaping))
                {
                    GetLogger()->error("Android native ICU Arabic conversion failed\n");
                    return false;
                }
                UErrorCode error = U_ZERO_ERROR;
                ubidi_setPara(bidi.get(), arabic.data(), static_cast<std::int32_t>(arabic.size()),
                    request.direction == font::Direction::RightToLeft ? UBIDI_RTL : UBIDI_LTR,
                    nullptr, &error);
                if (U_FAILURE(error))
                {
                    GetLogger()->error("Android native ICU paragraph failed: {}\n", u_errorName(error));
                    return false;
                }
                constexpr auto options = UBIDI_DO_MIRRORING | UBIDI_REMOVE_BIDI_CONTROLS;
                visual.resize(arabic.size());
                auto length = ubidi_writeReordered(bidi.get(), visual.data(),
                    static_cast<std::int32_t>(visual.size()), options, &error);
                if (U_FAILURE(error))
                {
                    GetLogger()->error("Android native ICU reordering failed: {}\n", u_errorName(error));
                    return false;
                }
                visual.resize(length);
            }
            text = visual;
        }
        output.glyphs.reserve(text.size());
        for (std::int32_t offset = 0; offset < static_cast<std::int32_t>(text.size());)
        {
            auto start = offset;
            UChar32 codepoint;
            U16_NEXT(text.data(), offset, static_cast<std::int32_t>(text.size()), codepoint);
            if (U_IS_SURROGATE(codepoint))
            {
                GetLogger()->error("Invalid UTF-16 in Android native font input\n");
                return false;
            }
            const Glyph* glyph = getGlyph(codepoint, text.substr(start, offset - start));
            if (!glyph)
                return false;
            output.glyphs.push_back({glyph->face, glyph->index, output.advance, 0.0f});
            output.advance += glyph->advance;
        }
        return true;
    }

    bool rasterize(std::span<const font::Glyph> glyphs, std::vector<font::Bitmap>& output) override
    {
        output.clear();
        output.reserve(glyphs.size());
        for (const auto& glyph : glyphs)
        {
            const auto& owner = static_cast<const Face&>(*glyph.face);
            auto face = owner.value.get();
            if (!loadGlyph(owner, glyph.index))
                return false;
            if (face->glyph->format != FT_GLYPH_FORMAT_BITMAP)
            {
                auto error = FT_Render_Glyph(face->glyph, FT_RENDER_MODE_NORMAL);
                if (error != 0)
                {
                    GetLogger()->error("Android native glyph rasterization failed: {}\n", error);
                    return false;
                }
            }
            const auto& bitmap = face->glyph->bitmap;
            font::Bitmap result;
            auto scale = owner.rasterScale;
            result.left = static_cast<int>(std::floor(face->glyph->bitmap_left * scale));
            result.top = static_cast<int>(std::ceil(face->glyph->bitmap_top * scale));
            if (bitmap.width == 0 || bitmap.rows == 0)
            {
                output.push_back(std::move(result));
                continue;
            }
            result.width = static_cast<int>(std::ceil(
                (face->glyph->bitmap_left + static_cast<int>(bitmap.width)) * scale)) - result.left;
            result.height = result.top - static_cast<int>(std::floor(
                (face->glyph->bitmap_top - static_cast<int>(bitmap.rows)) * scale));
            if (result.width <= 0 || result.height <= 0 || result.width > 2046 || result.height > 2046
                || (bitmap.pixel_mode != FT_PIXEL_MODE_GRAY && bitmap.pixel_mode != FT_PIXEL_MODE_MONO
                    && bitmap.pixel_mode != FT_PIXEL_MODE_BGRA))
            {
                GetLogger()->error("Invalid Android native font bitmap\n");
                return false;
            }
            auto alpha = [&bitmap](int x, int y) -> float {
                if (x < 0 || y < 0 || x >= static_cast<int>(bitmap.width) || y >= static_cast<int>(bitmap.rows))
                    return 0;
                auto row = bitmap.pitch >= 0 ? bitmap.buffer + y * bitmap.pitch
                    : bitmap.buffer + (bitmap.rows - 1 - y) * -bitmap.pitch;
                if (bitmap.pixel_mode == FT_PIXEL_MODE_BGRA)
                    return row[x * 4 + 3];
                if (bitmap.pixel_mode == FT_PIXEL_MODE_MONO)
                    return (row[x / 8] & (0x80 >> (x % 8))) ? 255 : 0;
                return row[x] * 255.0f / std::max(1, static_cast<int>(bitmap.num_grays) - 1);
            };
            result.alpha.resize(static_cast<std::size_t>(result.width) * result.height);
            for (int y = 0; y < result.height; ++y)
            {
                auto sy = face->glyph->bitmap_top - (result.top - y - 0.5f) / scale - 0.5f;
                auto iy = static_cast<int>(std::floor(sy));
                auto fy = sy - iy;
                for (int x = 0; x < result.width; ++x)
                {
                    auto sx = (result.left + x + 0.5f) / scale - face->glyph->bitmap_left - 0.5f;
                    auto ix = static_cast<int>(std::floor(sx));
                    auto fx = sx - ix;
                    auto coverage = (alpha(ix, iy) * (1 - fx) + alpha(ix + 1, iy) * fx) * (1 - fy)
                        + (alpha(ix, iy + 1) * (1 - fx) + alpha(ix + 1, iy + 1) * fx) * fy;
                    result.alpha[static_cast<std::size_t>(y) * result.width + x]
                        = static_cast<std::uint8_t>(std::lround(coverage));
                }
            }
            output.push_back(std::move(result));
        }
        return true;
    }

private:
    bool loadGlyph(const Face& owner, std::uint32_t glyph)
    {
        auto error = FT_Load_Glyph(owner.value.get(), glyph, FT_LOAD_DEFAULT | FT_LOAD_COLOR);
        if (error != 0)
        {
            GetLogger()->error("Android native glyph {} in {} could not load: {}\n", glyph, owner.path, error);
            return false;
        }
        if (owner.embolden)
            FT_GlyphSlot_Embolden(owner.value->glyph);
        return true;
    }

    const Glyph* getGlyph(UChar32 codepoint, std::u16string_view character)
    {
        Glyph* cached;
        if (codepoint >= 0 && codepoint < static_cast<UChar32>(ascii.size()))
            cached = &ascii[codepoint];
        else
        {
            auto found = fallback.find(codepoint);
            if (found != fallback.end() && found->second.face)
                return &found->second;
            if (fallback.size() >= 16384)
                fallback.clear();
            cached = &fallback[codepoint];
        }
        if (cached->face)
            return cached;
        auto face = primary;
        auto index = FT_Get_Char_Index(face->value.get(), codepoint);
        if (index == 0)
        {
            face = match(character);
            if (!face)
                return nullptr;
            index = FT_Get_Char_Index(face->value.get(), codepoint);
        }
        if (index == 0)
            GetLogger()->warn("No Android system glyph for U+{:04X}; rendering .notdef\n", codepoint);
        if (!loadGlyph(*face, index))
            return nullptr;
        auto advance = std::floor(face->value->glyph->advance.x / 64.0f * face->rasterScale);
        *cached = {std::move(face), index, advance};
        return cached;
    }

    std::shared_ptr<Face> match(std::u16string_view text)
    {
        std::uint32_t length = 0;
        std::unique_ptr<AFont, decltype(api->AFont_close)> matched(
            api->AFontMatcher_match(matcher.get(), "sans-serif",
                reinterpret_cast<const std::uint16_t*>(text.data()), text.size(), &length),
            api->AFont_close);
        if (!matched || length == 0 || length > text.size())
        {
            GetLogger()->error("Android system font matching failed\n");
            return nullptr;
        }
        std::vector<Axis> axes;
        auto count = api->AFont_getAxisCount(matched.get());
        axes.reserve(count);
        for (std::size_t i = 0; i < count; ++i)
            axes.push_back({api->AFont_getAxisTag(matched.get(), i),
                static_cast<FT_Fixed>(std::lround(api->AFont_getAxisValue(matched.get(), i) * 65536.0))});
        return load(api->AFont_getFontFilePath(matched.get()),
            api->AFont_getCollectionIndex(matched.get()), std::move(axes),
            api->AFont_getWeight(matched.get()));
    }

    std::shared_ptr<Face> load(std::string path, int index, std::vector<Axis> axes, int weight)
    {
        for (const auto& face : faces)
            if (face->path == path && face->index == index && face->axes == axes)
                return face;
        auto result = std::make_shared<Face>(library);
        result->path = std::move(path);
        result->index = index;
        result->axes = std::move(axes);
        FT_Face raw = nullptr;
        auto error = FT_New_Face(library->value, result->path.c_str(), index, &raw);
        if (error != 0)
        {
            GetLogger()->error("Could not open Android font {}: {}\n", result->path, error);
            return nullptr;
        }
        result->value.reset(raw);
        if (!result->axes.empty())
        {
            FT_MM_Var* variations = nullptr;
            error = FT_Get_MM_Var(raw, &variations);
            if (error != 0)
            {
                GetLogger()->error("Could not read Android font variations: {}\n", error);
                return nullptr;
            }
            auto release = [this](FT_MM_Var* value) { FT_Done_MM_Var(library->value, value); };
            std::unique_ptr<FT_MM_Var, decltype(release)> owned(variations, release);
            std::vector<FT_Fixed> coordinates(variations->num_axis);
            for (FT_UInt i = 0; i < variations->num_axis; ++i)
            {
                coordinates[i] = variations->axis[i].def;
                for (const auto& axis : result->axes)
                    if (axis.tag == variations->axis[i].tag)
                        coordinates[i] = axis.value;
            }
            error = FT_Set_Var_Design_Coordinates(raw, coordinates.size(), coordinates.data());
            if (error != 0)
            {
                GetLogger()->error("Could not set Android font variations: {}\n", error);
                return nullptr;
            }
        }
        if (FT_IS_SCALABLE(raw))
            error = FT_Set_Char_Size(raw, 0, std::lround(request.pixelSize * 64), 72, 72);
        else if (raw->num_fixed_sizes > 0)
        {
            int best = 0;
            for (int i = 1; i < raw->num_fixed_sizes; ++i)
                if (std::abs(raw->available_sizes[i].y_ppem / 64.0f - request.pixelSize)
                    < std::abs(raw->available_sizes[best].y_ppem / 64.0f - request.pixelSize))
                    best = i;
            error = FT_Select_Size(raw, best);
            if (error == 0)
                result->rasterScale = request.pixelSize / raw->size->metrics.y_ppem;
        }
        else
            error = FT_Err_Invalid_Pixel_Size;
        if (error != 0)
        {
            GetLogger()->error("Could not size Android font {}: {}\n", result->path, error);
            return nullptr;
        }
        if (weight == 0)
            weight = (raw->style_flags & FT_STYLE_FLAG_BOLD) ? 700 : 400;
        for (const auto& axis : result->axes)
            if (axis.tag == FT_MAKE_TAG('w', 'g', 'h', 't'))
                weight = static_cast<int>(axis.value / 65536);
        result->embolden = request.bold && weight < 600;
        faces.push_back(result);
        return result;
    }

    std::shared_ptr<AndroidFonts> api;
    std::shared_ptr<Library> library;
    font::Request request;
    std::unique_ptr<AFontMatcher, decltype(AndroidFonts::AFontMatcher_destroy)> matcher;
    std::unique_ptr<UBiDi, decltype(&ubidi_close)> bidi;
    std::shared_ptr<Face> primary;
    std::vector<std::shared_ptr<Face>> faces;
    std::array<Glyph, 128> ascii;
    std::unordered_map<UChar32, Glyph> fallback;
    std::u16string arabic;
    std::u16string visual;
    font::Metrics fontMetrics{};
};

class Provider final : public font::Provider
{
public:
    Provider(std::shared_ptr<AndroidFonts> api, std::shared_ptr<Library> library) :
        api(std::move(api)), library(std::move(library))
    {
    }

    std::unique_ptr<font::Session> create(const font::Request& request) override
    {
        auto result = std::make_unique<Session>(api, library, request);
        return result->initialize() ? std::move(result) : nullptr;
    }

private:
    std::shared_ptr<AndroidFonts> api;
    std::shared_ptr<Library> library;
};

} // namespace

std::shared_ptr<celestia::font::Provider>
createAndroidNativeFontProvider()
{
    if (android_get_device_api_level() < 29)
        return nullptr;
    static auto api = [] {
        auto value = std::make_shared<AndroidFonts>();
        return value->load() ? value : nullptr;
    }();
    if (!api)
        return nullptr;
    auto library = std::make_shared<Library>();
    auto error = FT_Init_FreeType(&library->value);
    if (error != 0)
    {
        GetLogger()->error("Could not initialize native Android FreeType fonts: {}\n", error);
        return nullptr;
    }
    return std::make_shared<Provider>(api, std::move(library));
}
