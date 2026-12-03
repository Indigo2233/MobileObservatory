#include <jni.h>
#include <android/log.h>
#include <cstring>
#include <cstdlib>
#include <cstdint>
#include <string>
#include <vector>
#include "toupcam.h"

#define TAG "ToupcamJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO,  TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

static HToupcam g_hcam = nullptr;
static HToupcam g_hfw  = nullptr;
static HToupcam g_heaf = nullptr;
static JavaVM*  g_jvm  = nullptr;
static jobject  g_callbackRef = nullptr;
static jmethodID g_onNativeEvent = nullptr;

static void __stdcall eventCallback(unsigned nEvent, void*) {
    if (nEvent != TOUPCAM_EVENT_IMAGE && nEvent != TOUPCAM_EVENT_ERROR &&
        nEvent != TOUPCAM_EVENT_DISCONNECTED) return;
    if (!g_jvm || !g_callbackRef || !g_onNativeEvent) return;
    JNIEnv* env = nullptr;
    bool attached = false;
    if (g_jvm->GetEnv((void**)&env, JNI_VERSION_1_6) < 0) {
        if (g_jvm->AttachCurrentThread(&env, nullptr) < 0) return;
        attached = true;
    }
    env->CallVoidMethod(g_callbackRef, g_onNativeEvent, (jint)nEvent);
    if (attached) g_jvm->DetachCurrentThread();
}

extern "C" {

JNIEXPORT jint JNI_OnLoad(JavaVM* vm, void*) {
    g_jvm = vm;
    return JNI_VERSION_1_6;
}

#define JNI_FN(name) Java_com_indigo_mobileobservatory_camera_toupcam_ToupcamJni_##name

JNIEXPORT jstring JNICALL JNI_FN(nGetModelName)(JNIEnv* env, jobject, jint vid, jint pid) {
    const ToupcamModelV2* model = Toupcam_get_Model((unsigned short)vid, (unsigned short)pid);
    if (!model || !model->name) return nullptr;
    return env->NewStringUTF(model->name);
}

JNIEXPORT jlong JNICALL JNI_FN(nGetModelFlag)(JNIEnv*, jobject, jint vid, jint pid) {
    const ToupcamModelV2* model = Toupcam_get_Model((unsigned short)vid, (unsigned short)pid);
    return model ? (jlong)model->flag : 0;
}

JNIEXPORT jfloat JNICALL JNI_FN(nGetModelPixelSize)(JNIEnv*, jobject, jint vid, jint pid) {
    const ToupcamModelV2* model = Toupcam_get_Model((unsigned short)vid, (unsigned short)pid);
    return model ? model->xpixsz : 0.0f;
}

JNIEXPORT jintArray JNICALL JNI_FN(nGetModelMaxResolution)(JNIEnv* env, jobject, jint vid, jint pid) {
    const ToupcamModelV2* model = Toupcam_get_Model((unsigned short)vid, (unsigned short)pid);
    jint res[2] = {0, 0};
    if (model && model->preview > 0) {
        res[0] = (jint)model->res[0].width;
        res[1] = (jint)model->res[0].height;
    }
    jintArray arr = env->NewIntArray(2);
    env->SetIntArrayRegion(arr, 0, 2, res);
    return arr;
}

JNIEXPORT jboolean JNICALL JNI_FN(nOpen)(JNIEnv* env, jobject, jint fd, jint vid, jint pid) {
    if (g_hcam) {
        Toupcam_Stop(g_hcam);
        Toupcam_Close(g_hcam);
        g_hcam = nullptr;
    }
    if (g_callbackRef) {
        env->DeleteGlobalRef(g_callbackRef);
        g_callbackRef = nullptr;
    }
    char camId[128];
    snprintf(camId, sizeof(camId), "fd-%d-%04x-%04x", fd, (unsigned)vid, (unsigned)pid);
    g_hcam = Toupcam_Open(camId);
    if (g_hcam) {
        LOGI("Opened camera: %s", camId);
        return JNI_TRUE;
    }
    LOGE("Failed to open camera: %s", camId);
    return JNI_FALSE;
}

JNIEXPORT void JNICALL JNI_FN(nClose)(JNIEnv* env, jobject) {
    if (g_hcam) {
        Toupcam_Close(g_hcam);
        g_hcam = nullptr;
    }
    if (g_callbackRef) {
        env->DeleteGlobalRef(g_callbackRef);
        g_callbackRef = nullptr;
    }
    LOGI("Camera closed");
}

JNIEXPORT jboolean JNICALL JNI_FN(nStartPull)(JNIEnv* env, jobject, jobject callback) {
    if (!g_hcam || !callback) return JNI_FALSE;
    jclass cls = env->GetObjectClass(callback);
    if (!cls) return JNI_FALSE;
    jmethodID method = env->GetMethodID(cls, "onNativeEvent", "(I)V");
    env->DeleteLocalRef(cls);
    if (!method) return JNI_FALSE;
    jobject ref = env->NewGlobalRef(callback);
    if (!ref) return JNI_FALSE;
    if (g_callbackRef) env->DeleteGlobalRef(g_callbackRef);
    g_callbackRef = ref;
    g_onNativeEvent = method;

    LOGI("StartPullModeWithCallback ...");
    HRESULT hr = Toupcam_StartPullModeWithCallback(g_hcam, eventCallback, nullptr);
    LOGI("StartPullModeWithCallback -> hr=0x%08x", hr);
    if (SUCCEEDED(hr)) {
        LOGI("Pull mode started");
        return JNI_TRUE;
    }
    LOGE("StartPullModeWithCallback failed: 0x%08x", hr);
    return JNI_FALSE;
}

JNIEXPORT jboolean JNICALL JNI_FN(nStop)(JNIEnv*, jobject) {
    return g_hcam && SUCCEEDED(Toupcam_Stop(g_hcam)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL JNI_FN(nPullImageRaw)(JNIEnv* env, jobject, jbyteArray buf, jint bits) {
    if (!g_hcam) return -1;
    jbyte* data = env->GetByteArrayElements(buf, nullptr);
    if (!data) return -1;
    ToupcamFrameInfoV2 info = {};
    HRESULT hr = Toupcam_PullImageV2(g_hcam, data, bits, &info);
    env->ReleaseByteArrayElements(buf, data, 0);
    if (SUCCEEDED(hr)) return 0;
    return (jint)hr;
}

JNIEXPORT jintArray JNICALL JNI_FN(nGetSize)(JNIEnv* env, jobject) {
    jint sz[2] = {0, 0};
    if (g_hcam) Toupcam_get_Size(g_hcam, &sz[0], &sz[1]);
    jintArray arr = env->NewIntArray(2);
    env->SetIntArrayRegion(arr, 0, 2, sz);
    return arr;
}

JNIEXPORT jdouble JNICALL JNI_FN(nRecentFrameRate)(JNIEnv*, jobject) {
    unsigned frames = 0, elapsedMs = 0, total = 0;
    if (!g_hcam || FAILED(Toupcam_get_FrameRate(g_hcam, &frames, &elapsedMs, &total)) || !elapsedMs) return -1;
    return frames * 1000.0 / elapsedMs;
}

JNIEXPORT jintArray JNICALL JNI_FN(nGetFinalSize)(JNIEnv* env, jobject) {
    jint size[2] = {};
    if (!g_hcam || FAILED(Toupcam_get_FinalSize(g_hcam, &size[0], &size[1]))) size[0] = size[1] = 0;
    jintArray result = env->NewIntArray(2);
    env->SetIntArrayRegion(result, 0, 2, size);
    return result;
}

static jobjectArray strings(JNIEnv* env, const std::vector<std::string>& values) {
    jclass type = env->FindClass("java/lang/String");
    if (!type) return nullptr;
    jobjectArray result = env->NewObjectArray(values.size(), type, nullptr);
    for (size_t i = 0; result && i < values.size(); ++i) {
        jstring value = env->NewStringUTF(values[i].c_str());
        env->SetObjectArrayElement(result, i, value);
        env->DeleteLocalRef(value);
    }
    env->DeleteLocalRef(type);
    return result;
}

JNIEXPORT jobjectArray JNICALL JNI_FN(nHardwareBinningValues)(JNIEnv* env, jobject) {
    std::vector<std::string> values;
    const HRESULT count = g_hcam ? Toupcam_get_BinningNumber(g_hcam) : 0;
    for (unsigned i = 0; count > 0 && i < static_cast<unsigned>(count) && i < 64; ++i) {
        const char* value = nullptr;
        if (SUCCEEDED(Toupcam_get_BinningValue(g_hcam, i, &value)) && value) values.emplace_back(value);
    }
    return strings(env, values);
}

JNIEXPORT jobjectArray JNICALL JNI_FN(nHardwareBinningMethods)(JNIEnv* env, jobject) {
    std::vector<std::string> methods;
    for (unsigned i = 0; g_hcam && i < 32; ++i) {
        const char* method = nullptr;
        if (FAILED(Toupcam_get_BinningMethod(g_hcam, i, &method))) break;
        if (method) methods.emplace_back(method);
    }
    return strings(env, methods);
}

JNIEXPORT jobjectArray JNICALL JNI_FN(nGetHardwareBinning)(JNIEnv* env, jobject) {
    const char *value = nullptr, *method = nullptr;
    if (!g_hcam || FAILED(Toupcam_get_Binning(g_hcam, &value, &method)) || !value || !method) return nullptr;
    return strings(env, {value, method});
}

JNIEXPORT jboolean JNICALL JNI_FN(nPutHardwareBinning)(JNIEnv* env, jobject, jstring value, jstring method) {
    if (!g_hcam || !value || !method) return JNI_FALSE;
    const char* v = env->GetStringUTFChars(value, nullptr);
    if (!v) return JNI_FALSE;
    const char* m = env->GetStringUTFChars(method, nullptr);
    if (!m) { env->ReleaseStringUTFChars(value, v); return JNI_FALSE; }
    const HRESULT result = Toupcam_put_Binning(g_hcam, v, m);
    LOGI("hardware binning %s %s -> 0x%08x", v, m, result);
    env->ReleaseStringUTFChars(value, v);
    env->ReleaseStringUTFChars(method, m);
    return SUCCEEDED(result) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL JNI_FN(nPullImageRawWithSize)(JNIEnv* env, jobject, jbyteArray buffer, jobject roiScratch, jint bits, jintArray dimensions) {
    if (!g_hcam || (buffer == nullptr) == (roiScratch == nullptr) || !dimensions || env->GetArrayLength(dimensions) < 4) return -1;
    const jint empty[4] = {};
    env->SetIntArrayRegion(dimensions, 0, 4, empty);
    const int bytes_per_pixel = bits == 48 ? 6 : bits == 24 ? 3 : bits == 16 ? 2 : bits == 8 ? 1 : 0;
    int base_width = 0, base_height = 0, final_width = 0, final_height = 0;
    if (!bytes_per_pixel || FAILED(Toupcam_get_Size(g_hcam, &base_width, &base_height)) ||
        FAILED(Toupcam_get_FinalSize(g_hcam, &final_width, &final_height)) ||
        base_width <= 0 || base_height <= 0 || final_width <= 0 || final_height <= 0) return -1;
    const int64_t capacity = roiScratch ? env->GetDirectBufferCapacity(roiScratch) : env->GetArrayLength(buffer);
    // Keep the full selected-resolution allocation, even for ROI/digital bin. An old
    // queued frame must not overrun a buffer allocated just for a smaller new crop.
    const int64_t base_pixels = static_cast<int64_t>(base_width) * base_height;
    const int64_t final_pixels = static_cast<int64_t>(final_width) * final_height;
    if (base_pixels > capacity / bytes_per_pixel || final_pixels > base_pixels) return -1;
    jbyte* data = roiScratch ? static_cast<jbyte*>(env->GetDirectBufferAddress(roiScratch)) :
        env->GetByteArrayElements(buffer, nullptr);
    if (!data) return -1;
    ToupcamFrameInfoV3 info = {};
    // -1 fixes the dense byte convention, including processed RGB's default DIB padding.
    const HRESULT hr = Toupcam_PullImageV3(g_hcam, data, 0, bits, -1, &info);
    if (buffer) env->ReleaseByteArrayElements(buffer, data, SUCCEEDED(hr) ? 0 : JNI_ABORT);
    if (FAILED(hr)) return static_cast<jint>(hr);
    if (info.width != static_cast<unsigned>(final_width) || info.height != static_cast<unsigned>(final_height) ||
        static_cast<int64_t>(info.width) * info.height * bytes_per_pixel > capacity) return -1;
    const jint actual[4] = { static_cast<jint>(info.width), static_cast<jint>(info.height), final_width, final_height };
    env->SetIntArrayRegion(dimensions, 0, 4, actual);
    return 0;
}

JNIEXPORT jboolean JNICALL JNI_FN(nPutSize)(JNIEnv*, jobject, jint w, jint h) {
    if (!g_hcam) return JNI_FALSE;
    return SUCCEEDED(Toupcam_put_Size(g_hcam, w, h)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL JNI_FN(nGetExpoTime)(JNIEnv*, jobject) {
    unsigned t = 0;
    if (g_hcam) Toupcam_get_ExpoTime(g_hcam, &t);
    return (jint)t;
}

JNIEXPORT jboolean JNICALL JNI_FN(nPutExpoTime)(JNIEnv*, jobject, jint us) {
    if (!g_hcam) return JNI_FALSE;
    return SUCCEEDED(Toupcam_put_ExpoTime(g_hcam, (unsigned)us)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jlongArray JNICALL JNI_FN(nGetExpoTimeRange)(JNIEnv* env, jobject) {
    unsigned nMin = 0, nMax = 0, nDef = 0;
    LOGI("getExpoTimeRange ...");
    if (g_hcam) Toupcam_get_ExpTimeRange(g_hcam, &nMin, &nMax, &nDef);
    LOGI("getExpoTimeRange -> min=%u max=%u def=%u", nMin, nMax, nDef);
    jlong vals[3] = { (jlong)nMin, (jlong)nMax, (jlong)nDef };
    jlongArray arr = env->NewLongArray(3);
    env->SetLongArrayRegion(arr, 0, 3, vals);
    return arr;
}

JNIEXPORT jint JNICALL JNI_FN(nGetExpoAGain)(JNIEnv*, jobject) {
    unsigned short g = 0;
    if (g_hcam) Toupcam_get_ExpoAGain(g_hcam, &g);
    return (jint)g;
}

JNIEXPORT jboolean JNICALL JNI_FN(nPutExpoAGain)(JNIEnv*, jobject, jint gain) {
    if (!g_hcam) return JNI_FALSE;
    return SUCCEEDED(Toupcam_put_ExpoAGain(g_hcam, (unsigned short)gain)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jintArray JNICALL JNI_FN(nGetExpoAGainRange)(JNIEnv* env, jobject) {
    unsigned short nMin = 0, nMax = 0, nDef = 0;
    LOGI("getExpoAGainRange ...");
    if (g_hcam) Toupcam_get_ExpoAGainRange(g_hcam, &nMin, &nMax, &nDef);
    LOGI("getExpoAGainRange -> min=%u max=%u def=%u", nMin, nMax, nDef);
    jint vals[3] = { nMin, nMax, nDef };
    jintArray arr = env->NewIntArray(3);
    env->SetIntArrayRegion(arr, 0, 3, vals);
    return arr;
}

JNIEXPORT jboolean JNICALL JNI_FN(nPutOption)(JNIEnv*, jobject, jint opt, jint val) {
    if (!g_hcam) return JNI_FALSE;
    LOGI("putOption: opt=0x%02x val=%d ...", opt, val);
    HRESULT hr = Toupcam_put_Option(g_hcam, (unsigned)opt, val);
    LOGI("putOption: opt=0x%02x val=%d -> hr=0x%08x", opt, val, hr);
    return SUCCEEDED(hr) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL JNI_FN(nGetOption)(JNIEnv*, jobject, jint opt) {
    int val = 0;
    if (!g_hcam) return 0;
    LOGI("getOption: opt=0x%02x ...", opt);
    HRESULT hr = Toupcam_get_Option(g_hcam, (unsigned)opt, &val);
    LOGI("getOption: opt=0x%02x -> val=%d hr=0x%08x", opt, val, hr);
    return val;
}

JNIEXPORT jboolean JNICALL JNI_FN(nPutRoi)(JNIEnv*, jobject, jint x, jint y, jint w, jint h) {
    if (!g_hcam) return JNI_FALSE;
    HRESULT hr = Toupcam_put_Roi(g_hcam, (unsigned)x, (unsigned)y, (unsigned)w, (unsigned)h);
    if (SUCCEEDED(hr)) {
        LOGI("putRoi(%d,%d,%d,%d) OK", x, y, w, h);
        return JNI_TRUE;
    }
    LOGE("putRoi(%d,%d,%d,%d) failed: 0x%08x", x, y, w, h, hr);
    return JNI_FALSE;
}

JNIEXPORT jintArray JNICALL JNI_FN(nGetRoi)(JNIEnv* env, jobject) {
    unsigned x = 0, y = 0, w = 0, h = 0;
    const bool valid = g_hcam && SUCCEEDED(Toupcam_get_Roi(g_hcam, &x, &y, &w, &h));
    jint vals[4] = { valid ? (jint)x : -1, valid ? (jint)y : -1, valid ? (jint)w : -1, valid ? (jint)h : -1 };
    jintArray arr = env->NewIntArray(4);
    env->SetIntArrayRegion(arr, 0, 4, vals);
    return arr;
}

JNIEXPORT jint JNICALL JNI_FN(nGetMaxBitDepth)(JNIEnv*, jobject) {
    if (!g_hcam) return 8;
    LOGI("getMaxBitDepth ...");
    int depth = Toupcam_get_MaxBitDepth(g_hcam);
    LOGI("getMaxBitDepth -> %d", depth);
    return (depth > 0 && depth <= 32) ? (jint)depth : 8;
}

JNIEXPORT jstring JNICALL JNI_FN(nGetSerialNumber)(JNIEnv* env, jobject) {
    char serial[32] = {};
    if (!g_hcam || FAILED(Toupcam_get_SerialNumber(g_hcam, serial))) return env->NewStringUTF("");
    serial[31] = '\0';
    return env->NewStringUTF(serial);
}

JNIEXPORT jboolean JNICALL JNI_FN(nPutAutoExpoEnable)(JNIEnv*, jobject, jint mode) {
    if (!g_hcam) return JNI_FALSE;
    LOGI("putAutoExpoEnable: %d ...", mode);
    HRESULT hr = Toupcam_put_AutoExpoEnable(g_hcam, mode);
    LOGI("putAutoExpoEnable: %d -> hr=0x%08x", mode, hr);
    return SUCCEEDED(hr) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL JNI_FN(nGetAutoExpoEnable)(JNIEnv*, jobject) {
    if (!g_hcam) return 0;
    int mode = 0;
    Toupcam_get_AutoExpoEnable(g_hcam, &mode);
    return (jint)mode;
}

JNIEXPORT jintArray JNICALL JNI_FN(nGetRawFormat)(JNIEnv* env, jobject) {
    unsigned fourcc = 0, bpp = 0;
    if (g_hcam) Toupcam_get_RawFormat(g_hcam, &fourcc, &bpp);
    jint vals[2] = { (jint)fourcc, (jint)bpp };
    jintArray arr = env->NewIntArray(2);
    env->SetIntArrayRegion(arr, 0, 2, vals);
    return arr;
}

JNIEXPORT jint JNICALL JNI_FN(nGetResolutionNumber)(JNIEnv*, jobject) {
    if (!g_hcam) return 0;
    HRESULT hr = Toupcam_get_ResolutionNumber(g_hcam);
    return SUCCEEDED(hr) ? (jint)hr : 0;
}

JNIEXPORT jintArray JNICALL JNI_FN(nGetResolution)(JNIEnv* env, jobject, jint index) {
    jint sz[2] = {0, 0};
    if (g_hcam) Toupcam_get_Resolution(g_hcam, (unsigned)index, &sz[0], &sz[1]);
    jintArray arr = env->NewIntArray(2);
    env->SetIntArrayRegion(arr, 0, 2, sz);
    return arr;
}

JNIEXPORT jint JNICALL JNI_FN(nGetTemperature)(JNIEnv*, jobject) {
    if (!g_hcam) return -2730;
    LOGI("getTemperature ...");
    short temp = 0;
    HRESULT hr = Toupcam_get_Temperature(g_hcam, &temp);
    LOGI("getTemperature -> temp=%d hr=0x%08x", (int)temp, hr);
    if (SUCCEEDED(hr)) return (jint)temp;
    LOGE("get_Temperature failed: 0x%08x", hr);
    return -2730;
}

JNIEXPORT jboolean JNICALL JNI_FN(nPutTemperature)(JNIEnv*, jobject, jint tenthDegC) {
    if (!g_hcam) return JNI_FALSE;
    HRESULT hr = Toupcam_put_Temperature(g_hcam, (short)tenthDegC);
    if (SUCCEEDED(hr)) {
        LOGI("put_Temperature(%d) OK", tenthDegC);
        return JNI_TRUE;
    }
    LOGE("put_Temperature(%d) failed: 0x%08x", tenthDegC, hr);
    return JNI_FALSE;
}

JNIEXPORT jboolean JNICALL JNI_FN(nIsFilterWheel)(JNIEnv*, jobject, jint vid, jint pid) {
    const ToupcamModelV2* model = Toupcam_get_Model((unsigned short)vid, (unsigned short)pid);
    if (!model) return JNI_FALSE;
    return (model->flag & TOUPCAM_FLAG_FILTERWHEEL) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL JNI_FN(nFwOpen)(JNIEnv* env, jobject, jint fd, jint vid, jint pid) {
    if (g_hfw) {
        Toupcam_Close(g_hfw);
        g_hfw = nullptr;
    }
    char fwId[128];
    snprintf(fwId, sizeof(fwId), "fd-%d-%04x-%04x", fd, (unsigned)vid, (unsigned)pid);
    g_hfw = Toupcam_Open(fwId);
    if (g_hfw) {
        LOGI("Opened filter wheel: %s", fwId);
        return JNI_TRUE;
    }
    LOGE("Failed to open filter wheel: %s", fwId);
    return JNI_FALSE;
}

JNIEXPORT void JNICALL JNI_FN(nFwClose)(JNIEnv*, jobject) {
    if (g_hfw) {
        Toupcam_Close(g_hfw);
        g_hfw = nullptr;
    }
    LOGI("Filter wheel closed");
}

JNIEXPORT jint JNICALL JNI_FN(nFwGetSlotCount)(JNIEnv*, jobject) {
    if (!g_hfw) return 0;
    int val = 0;
    Toupcam_get_Option(g_hfw, TOUPCAM_OPTION_FILTERWHEEL_SLOT, &val);
    return (jint)val;
}

JNIEXPORT jboolean JNICALL JNI_FN(nFwSetSlotCount)(JNIEnv*, jobject, jint count) {
    if (!g_hfw) return JNI_FALSE;
    return SUCCEEDED(Toupcam_put_Option(g_hfw, TOUPCAM_OPTION_FILTERWHEEL_SLOT, count)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL JNI_FN(nFwGetPosition)(JNIEnv*, jobject) {
    if (!g_hfw) return -2;
    int val = 0;
    Toupcam_get_Option(g_hfw, TOUPCAM_OPTION_FILTERWHEEL_POSITION, &val);
    return (jint)val;
}

JNIEXPORT jboolean JNICALL JNI_FN(nFwSetPosition)(JNIEnv*, jobject, jint pos, jboolean bidirectional) {
    if (!g_hfw) return JNI_FALSE;
    int val = pos;
    if (pos >= 0 && bidirectional) {
        val = (pos & 0xff) | (1 << 8);
    }
    LOGI("FwSetPosition: pos=%d, bidirectional=%d, val=0x%x", pos, bidirectional, val);
    HRESULT hr = Toupcam_put_Option(g_hfw, TOUPCAM_OPTION_FILTERWHEEL_POSITION, val);
    LOGI("FwSetPosition result: 0x%x", hr);
    return SUCCEEDED(hr) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL JNI_FN(nIsAutoFocuser)(JNIEnv*, jobject, jint vid, jint pid) {
    const ToupcamModelV2* model = Toupcam_get_Model((unsigned short)vid, (unsigned short)pid);
    if (!model) return JNI_FALSE;
    return (model->flag & TOUPCAM_FLAG_AUTOFOCUSER) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL JNI_FN(nEafOpen)(JNIEnv*, jobject, jint fd, jint vid, jint pid) {
    if (g_heaf) {
        Toupcam_Close(g_heaf);
        g_heaf = nullptr;
    }
    char eafId[128];
    snprintf(eafId, sizeof(eafId), "fd-%d-%04x-%04x", fd, (unsigned)vid, (unsigned)pid);
    g_heaf = Toupcam_Open(eafId);
    if (g_heaf) {
        LOGI("Opened EAF: %s", eafId);
        return JNI_TRUE;
    }
    LOGE("Failed to open EAF: %s", eafId);
    return JNI_FALSE;
}

JNIEXPORT void JNICALL JNI_FN(nEafClose)(JNIEnv*, jobject) {
    if (g_heaf) {
        Toupcam_Close(g_heaf);
        g_heaf = nullptr;
    }
    LOGI("EAF closed");
}

JNIEXPORT jstring JNICALL JNI_FN(nSdkVersion)(JNIEnv* env, jobject) {
    const char* version = Toupcam_Version();
    return version ? env->NewStringUTF(version) : nullptr;
}

JNIEXPORT jstring JNICALL JNI_FN(nEafVersions)(JNIEnv* env, jobject) {
    if (!g_heaf) return nullptr;
    char firmware[17] = {}, hardware[17] = {};
    const HRESULT firmwareStatus = Toupcam_get_FwVersion(g_heaf, firmware);
    const HRESULT hardwareStatus = Toupcam_get_HwVersion(g_heaf, hardware);
    char versions[128];
    snprintf(versions, sizeof(versions), "firmware=%s firmwareHr=0x%08x hardware=%s hardwareHr=0x%08x",
             SUCCEEDED(firmwareStatus) && firmware[0] ? firmware : "unavailable", static_cast<unsigned>(firmwareStatus),
             SUCCEEDED(hardwareStatus) && hardware[0] ? hardware : "unavailable", static_cast<unsigned>(hardwareStatus));
    return env->NewStringUTF(versions);
}

JNIEXPORT jint JNICALL JNI_FN(nEafAAF)(JNIEnv* env, jobject, jint action, jint outVal, jintArray result) {
    if (!g_heaf) return static_cast<jint>(0x80070006u); // E_HANDLE
    int input = 0;
    const HRESULT hr = Toupcam_AAF(g_heaf, action, outVal, result ? &input : nullptr);
    if (result && SUCCEEDED(hr)) {
        const jint value = input;
        env->SetIntArrayRegion(result, 0, 1, &value);
    }
    return static_cast<jint>(hr);
}

} // extern "C"
