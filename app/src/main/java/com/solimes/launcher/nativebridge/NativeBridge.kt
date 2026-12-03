#include <jni.h>
#include <android/log.h>
#include <android/native_window.h>
#include <android/native_window_jni.h>
#include <string>
#include <vector>
#include <mutex>
#include <sstream>

#define LOG_TAG "SolimesNative"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace solimes {

struct VersionProfile {
    std::string id;
    std::string mainClass;
    std::string assetIndex;
    int javaVersion;
    int defaultHeapMb;
};

inline std::vector<std::string> supportedIds() {
    return {"1.8.8", "1.20.1"};
}

inline bool findProfile(const std::string& versionId, VersionProfile& outProfile) {
    if (versionId == "1.8.8") {
        outProfile = {"1.8.8", "net.minecraft.client.main.Main", "1.8", 8, 768};
        return true;
    }
    if (versionId == "1.20.1") {
        outProfile = {"1.20.1", "net.minecraft.client.main.Main", "5", 17, 1024};
        return true;
    }
    return false;
}

inline std::string toJson(const VersionProfile& profile) {
    std::ostringstream oss;
    oss << "{\"id\":\"" << profile.id
        << "\",\"mainClass\":\"" << profile.mainClass
        << "\",\"assetIndex\":\"" << profile.assetIndex
        << "\",\"javaVersion\":" << profile.javaVersion << "}";
    return oss.str();
}

inline std::string buildJvmArgs(const VersionProfile& profile, int heapMb, bool lowEnd) {
    int safeHeap = heapMb > 256 ? heapMb : (lowEnd ? profile.defaultHeapMb : 1024);
    int minHeap = safeHeap / 2 > 256 ? safeHeap / 2 : 256;
    std::ostringstream oss;
    oss << "-Xms" << minHeap << "m\n";
    oss << "-Xmx" << safeHeap << "m\n";
    oss << "-XX:+UseG1GC\n";
    if (lowEnd) {
        oss << "-XX:MaxGCPauseMillis=50\n";
    }
    oss << "-Dsolimes.version=" << profile.id;
    return oss.str();
}

inline int recommendedHeapMb(const VersionProfile& profile, long /*extra*/ = 0) {
    return profile.defaultHeapMb;
}

} // namespace solimes

namespace {
    std::mutex g_mutex;
    std::vector<std::string> g_logs;
    ANativeWindow* g_window = nullptr;
    int g_surface_width = 0;
    int g_surface_height = 0;

    void push_log(int level, const std::string& msg) {
        std::lock_guard<std::mutex> lock(g_mutex);
        std::string prefix = (level == 2) ? "[ERR] " : (level == 1) ? "[WRN] " : "[INF] ";
        g_logs.push_back(prefix + msg);
        if (level == 2) {
            LOGE("%s", msg.c_str());
        } else if (level == 1) {
            LOGW("%s", msg.c_str());
        } else {
            LOGI("%s", msg.c_str());
        }
    }

    void release_window_locked() {
        if (g_window != nullptr) {
            ANativeWindow_release(g_window);
            g_window = nullptr;
        }
        g_surface_width = 0;
        g_surface_height = 0;
    }

    std::string jstringToStd(JNIEnv* env, jstring value) {
        if (!value) return "";
        const char* chars = env->GetStringUTFChars(value, nullptr);
        std::string result = chars ? chars : "";
        if (chars) {
            env->ReleaseStringUTFChars(value, chars);
        }
        return result;
    }
}

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_solimes_launcher_nativebridge_NativeBridge_nativeInit(JNIEnv*, jobject) {
    push_log(0, "solimes_native initialized");
    return JNI_TRUE;
}

JNIEXPORT jstring JNICALL
Java_com_solimes_launcher_nativebridge_NativeBridge_nativeSupportedVersions(JNIEnv* env, jobject) {
    auto ids = solimes::supportedIds();
    std::ostringstream oss;
    for (size_t i = 0; i < ids.size(); ++i) {
        if (i > 0) oss << ',';
        oss << ids[i];
    }
    return env->NewStringUTF(oss.str().c_str());
}

JNIEXPORT jstring JNICALL
Java_com_solimes_launcher_nativebridge_NativeBridge_nativeVersionProfileJson(
        JNIEnv* env, jobject, jstring versionId) {
    std::string ver = jstringToStd(env, versionId);
    solimes::VersionProfile profile;
    if (!solimes::findProfile(ver, profile)) {
        return nullptr;
    }
    return env->NewStringUTF(solimes::toJson(profile).c_str());
}

JNIEXPORT jstring JNICALL
Java_com_solimes_launcher_nativebridge_NativeBridge_nativeBuildJvmArgs(
        JNIEnv* env, jobject, jstring versionId, jint heapMb, jboolean lowEnd) {
    std::string ver = jstringToStd(env, versionId);
    solimes::VersionProfile profile;
    if (!solimes::findProfile(ver, profile)) {
        solimes::findProfile("1.8.8", profile);
    }
    std::string args = solimes::buildJvmArgs(profile, static_cast<int>(heapMb), lowEnd == JNI_TRUE);
    return env->NewStringUTF(args.c_str());
}

JNIEXPORT jint JNICALL
Java_com_solimes_launcher_nativebridge_NativeBridge_nativeRecommendedHeapMb(
        JNIEnv* env, jobject, jstring versionId) {
    std::string ver = jstringToStd(env, versionId);
    solimes::VersionProfile profile;
    if (!solimes::findProfile(ver, profile)) {
        solimes::findProfile("1.8.8", profile);
    }
    return static_cast<jint>(solimes::recommendedHeapMb(profile, 0));
}

JNIEXPORT jstring JNICALL
Java_com_solimes_launcher_nativebridge_NativeBridge_nativeDeviceInfoJson(JNIEnv* env, jobject) {
    return env->NewStringUTF("{\"nativeBridge\":\"solimes_native\",\"gl4esSupported\":true}");
}

JNIEXPORT void JNICALL
Java_com_solimes_launcher_nativebridge_NativeBridge_nativeLog(
        JNIEnv* env, jobject, jint level, jstring message) {
    push_log(static_cast<int>(level), jstringToStd(env, message));
}

JNIEXPORT jstring JNICALL
Java_com_solimes_launcher_nativebridge_NativeBridge_nativeDrainLogs(JNIEnv* env, jobject) {
    std::lock_guard<std::mutex> lock(g_mutex);
    std::ostringstream oss;
    for (size_t i = 0; i < g_logs.size(); ++i) {
        if (i > 0) oss << '\n';
        oss << g_logs[i];
    }
    g_logs.clear();
    return env->NewStringUTF(oss.str().c_str());
}

JNIEXPORT void JNICALL
Java_com_solimes_launcher_nativebridge_NativeBridge_nativeSetSurface(
        JNIEnv* env, jobject, jobject surface, jint width, jint height) {
    std::lock_guard<std::mutex> lock(g_mutex);
    release_window_locked();
    if (surface != nullptr) {
        g_window = ANativeWindow_fromSurface(env, surface);
    }
    g_surface_width = static_cast<int>(width);
    g_surface_height = static_cast<int>(height);
    LOGI("Surface attached: %dx%d", g_surface_width, g_surface_height);
}

JNIEXPORT void JNICALL
Java_com_solimes_launcher_nativebridge_NativeBridge_nativeResizeSurface(
        JNIEnv*, jobject, jint width, jint height) {
    std::lock_guard<std::mutex> lock(g_mutex);
    g_surface_width = static_cast<int>(width);
    g_surface_height = static_cast<int>(height);
    if (g_window != nullptr && width > 0 && height > 0) {
        ANativeWindow_setBuffersGeometry(g_window, width, height, WINDOW_FORMAT_RGBA_8888);
    }
    LOGI("Surface resized: %dx%d", g_surface_width, g_surface_height);
}

JNIEXPORT void JNICALL
Java_com_solimes_launcher_nativebridge_NativeBridge_nativeDestroySurface(JNIEnv*, jobject) {
    std::lock_guard<std::mutex> lock(g_mutex);
    release_window_locked();
    LOGI("Surface destroyed");
}

} // extern "C"
