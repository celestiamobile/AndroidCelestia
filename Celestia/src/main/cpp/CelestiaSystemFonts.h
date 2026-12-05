#pragma once

#include <memory>

namespace celestia::font
{
class Provider;
}

std::shared_ptr<celestia::font::Provider> createAndroidNativeFontProvider();
