// SPDX-License-Identifier: GPL-2.0-or-later
#pragma once

#include <jni.h>
#include <celscript/common/httprequest.h>

bool initCelestiaHttp(JavaVM *, JNIEnv *);
std::unique_ptr<celestia::scripts::HttpRequest>
startCelestiaHttp(const celestia::scripts::HttpRequestOptions &) noexcept;
