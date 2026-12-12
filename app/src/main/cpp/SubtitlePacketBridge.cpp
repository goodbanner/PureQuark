#include "SubtitlePacketAbi.h"
#include "SubtitleDecoder.h"
#include "SubtitlePacketLibrary.h"

#include <atomic>
#include <dlfcn.h>
#include <jni.h>
#include <mutex>

namespace {
    using namespace subtitle_probe;
    struct NativeApi { uint32_t version; Hook hook; int (*unhook)(void*); };
    using OnLoaded = void (*)(const char*, void*);
    std::atomic<Hook> frameworkHook{nullptr};
    std::mutex initialization;
    bool ready = false;
    template <typename T> bool symbol(void* handle, const char* name, T& target) {
        target = reinterpret_cast<T>(dlsym(handle, name));
        return target != nullptr;
    }
    std::string utf(JNIEnv* env, jstring value) {
        if (!value) return {};
        const char* text = env->GetStringUTFChars(value, nullptr);
        if (!text) return {};
        std::string result(text);
        env->ReleaseStringUTFChars(value, text);
        return result;
    }
    jstring text(JNIEnv* env, const std::string& value) { return env->NewStringUTF(value.c_str()); }
}  // namespace
extern "C" __attribute__((visibility("default"))) OnLoaded native_init(const NativeApi* entries) {
    if (entries && (entries->version == 1 || entries->version == 2)) frameworkHook.store(entries->hook);
    return observeLibraryLoad;
}
// NDK's empty JNICALL macro is omitted to avoid incorrect IDE JNI inspection.
extern "C" JNIEXPORT jstring
Java_com_purequark_app_feature_video_subtitle_runtime_SubtitlePacketNative_prepare(JNIEnv* env, jobject, jstring fixture) {
std::lock_guard guard(initialization);
if (ready) return text(env, "state=ready reused=true " + libraryResolution());
auto hook = frameworkHook.load();
if (!hook) return text(env, "state=unsupported reason=framework_native_api_missing");
void* handle = findLoadedFfmpeg();
if (!handle) return text(env, "state=unavailable reason=ffmpeg_handle_not_visible " + libraryResolution());
bool ok = true;
#define RESOLVE(field, name) ok = symbol(handle, name, api.field) && ok
RESOLVE(formatVersion, "avformat_version"); RESOLVE(codecVersion, "avcodec_version");
RESOLVE(utilVersion, "avutil_version"); RESOLVE(allocateFormat, "avformat_alloc_context");
RESOLVE(freeFormat, "avformat_free_context"); RESOLVE(newStream, "avformat_new_stream");
RESOLVE(allocatePacket, "av_packet_alloc"); RESOLVE(newPacket, "av_new_packet");
RESOLVE(clonePacket, "av_packet_clone"); RESOLVE(freePacket, "av_packet_free");
RESOLVE(read, "av_read_frame"); RESOLVE(open, "avformat_open_input");
RESOLVE(close, "avformat_close_input"); RESOLVE(codecName, "avcodec_get_name");
RESOLVE(seek, "av_seek_frame"); RESOLVE(seekFile, "avformat_seek_file");
#undef RESOLVE
if (!ok || !resolveDecoder(handle))
return text(env, "state=unsupported reason=required_exports_missing " + libraryResolution());
const auto path = utf(env, fixture);
if (path.empty() || path[0] != '/' || path.find("://") != std::string::npos)
return text(env, "state=failed reason=fixture_must_be_local");
const auto result = checkAbi(path.c_str());
if (result.rfind("state=ready ", 0) != 0) return text(env, result + " " + libraryResolution());
const auto decoder = checkDecoder(path.c_str());
if (decoder.rfind("state=ready ", 0) != 0) return text(env, decoder);
if (!installObserver(hook)) return text(env, "state=unsupported reason=framework_hook_failed");
ready = true;
return text(env, result + " hooks=read,open,close,seek,seek_file decoderSelfTest=passed decoderFixtureLocalOpens=1 mode=pass_through " + libraryResolution());
}
extern "C" JNIEXPORT jstring
Java_com_purequark_app_feature_video_subtitle_runtime_SubtitlePacketNative_arm(
        JNIEnv* env, jobject, jstring source, jintArray indexes, jobjectArray codecs, jint selected, jint secondary) {
if (!indexes || !codecs) return text(env, "state=failed reason=tracks_missing");
const int count = env->GetArrayLength(indexes);
if (count < 2 || env->GetArrayLength(codecs) != count) return text(env, "state=failed reason=track_count");
if (static_cast<unsigned>(count) > kMaxStreams)
return text(env, "state=unsupported reason=container_stream_budget maximum=" + std::to_string(kMaxStreams));
std::vector<jint> values(count);
env->GetIntArrayRegion(indexes, 0, count, values.data());
if (env->ExceptionCheck()) return nullptr;
std::vector<std::string> names(count);
for (int i = 0; i < count; ++i) {
auto name = static_cast<jstring>(env->GetObjectArrayElement(codecs, i));
names[i] = utf(env, name);
env->DeleteLocalRef(name);
if (env->ExceptionCheck()) return nullptr;
if (values[i] < 0 || static_cast<unsigned>(values[i]) >= kMaxStreams || names[i].empty() || names[i].size() > 64)
return text(env, "state=failed reason=invalid_track");
for (int j = 0; j < i; ++j) if (values[i] == values[j]) return text(env, "state=failed reason=duplicate_track");
}
return text(env, begin(utf(env, source), values.data(), names.data(), count, selected, secondary));
}
extern "C" JNIEXPORT jstring
Java_com_purequark_app_feature_video_subtitle_runtime_SubtitlePacketNative_snapshot(JNIEnv* env, jobject, jboolean stop) {
return text(env, report(stop));
}
// UTF-8 payload is moved only into a Java byte array; never through logs or NewStringUTF.
extern "C" JNIEXPORT jbyteArray
Java_com_purequark_app_feature_video_subtitle_runtime_SubtitlePacketNative_drain(JNIEnv* env, jobject) {
const auto bytes = drainDecoded();
auto result = env->NewByteArray(static_cast<jsize>(bytes.size()));
if (result) env->SetByteArrayRegion(result, 0, static_cast<jsize>(bytes.size()),
reinterpret_cast<const jbyte*>(bytes.data()));
return result;
}

extern "C" JNIEXPORT void Java_com_purequark_app_feature_video_subtitle_runtime_SubtitlePacketNative_previewOutput(
        JNIEnv*, jobject, jboolean enabled) {
return enableDecodedOutput(enabled);
}
extern "C" JNIEXPORT jlong
Java_com_purequark_app_feature_video_subtitle_runtime_SubtitlePacketNative_requestSeek(JNIEnv*, jobject) {
return static_cast<jlong>(requestDecodeSeek());
}
extern "C" JNIEXPORT jlong
Java_com_purequark_app_feature_video_subtitle_runtime_SubtitlePacketNative_epoch(JNIEnv*, jobject) {
return static_cast<jlong>(decodeEpoch());
}
extern "C" JNIEXPORT jboolean
Java_com_purequark_app_feature_video_subtitle_runtime_SubtitlePacketNative_resumeSeek(JNIEnv*, jobject, jlong epoch) {
return resumeDecodeSeek(static_cast<uint64_t>(epoch)) ? JNI_TRUE : JNI_FALSE;
}
