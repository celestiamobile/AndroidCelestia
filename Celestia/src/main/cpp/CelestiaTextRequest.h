// SPDX-License-Identifier: GPL-2.0-or-later
#pragma once

#include <jni.h>
#include <celscript/common/textrequest.h>

bool initCelestiaTextRequest(JavaVM *, JNIEnv *, jclass);
std::unique_ptr<celestia::scripts::TextRequest>
startCelestiaTextRequest(jobject, const celestia::scripts::TextRequestOptions &) noexcept;
