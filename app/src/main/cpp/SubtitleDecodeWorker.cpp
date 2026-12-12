#include "SubtitleDecoder.h"

#include <atomic>
#include <chrono>
#include <condition_variable>
#include <deque>
#include <mutex>
#include <sstream>
#include <thread>
#include <sys/resource.h>
#include <sys/syscall.h>
#include <unistd.h>

namespace subtitle_probe {
    namespace {
        constexpr std::size_t kQueuePackets = 64, kQueueBytes = 512 * 1024;
        constexpr std::size_t kOutputEvents = 128, kOutputBytes = 512 * 1024;
        struct Output { int64_t start, end; std::string text; };
        void integer(std::vector<uint8_t>& out, uint64_t value, unsigned size) {
            for (unsigned i = 0; i < size; ++i) out.push_back(static_cast<uint8_t>(value >> (8 * i)));
        }
        int64_t nowUs() {
            return std::chrono::duration_cast<std::chrono::microseconds>(
                    std::chrono::steady_clock::now().time_since_epoch()).count();
        }
        struct Item {
            uint64_t generation;
            Packet* packet;
            Parameters* parameters;
            Rational timeBase;
            std::size_t bytes;
            int64_t offered;
        };
        struct Stats {
            uint64_t copied = 0, decoded = 0, cues = 0, clears = 0, textBytes = 0;
            uint64_t errors = 0, invalidTimes = 0, unknownEnds = 0, regressions = 0;
            uint64_t totalUs = 0, maxUs = 0, maxWaitUs = 0, copyTotalUs = 0, copyMaxUs = 0;
            int64_t firstUs = INT64_MIN, lastUs = INT64_MIN, lastEndUs = INT64_MIN;
            std::size_t highWater = 0;
            bool opened = false;
        };
        class Worker {
        public:
            Worker() { std::thread([this] { loop(); }).detach(); }
            void start(int index) {
                std::lock_guard guard(lock);
                generation.fetch_add(1);
                sessionId++;
                seekDepth = 0; seeks = 0;
                secondary.store(index);
                reason.store(index < 0 ? 1 : 0);
                configured = false;
                stats = Stats{};
                output.clear(); outputBytes = 0; outputEnabled = false;
                skipped.store(0); dropped.store(0); refused.store(0);
                wake.notify_one();
            }
            void cancel(int why) {
                int expected = reason.load();
                while (expected == 0 || expected == 11) {
                    if (reason.compare_exchange_weak(expected, why)) { generation.fetch_add(1); break; }
                }
                wake.notify_one();
            }
            uint64_t seek(bool native) {
                std::lock_guard guard(lock);
                if (!outputEnabled) { cancel(2); return 0; }
                if (reason.load() != 0 && reason.load() != 11) return 0;
                generation.fetch_add(1);
                reason.store(11);
                if (native) seekDepth++;
                seeks++;
                configured = false;
                output.clear(); outputBytes = 0;
                // Reset only per-segment ordering; preserve counters and track selection.
                stats.lastUs = INT64_MIN;
                wake.notify_one();
                return native ? sessionId : generation.load();
            }
            void seekFinished(uint64_t session, int result) {
                std::lock_guard guard(lock);
                if (!session || session != sessionId || !seekDepth) return;
                --seekDepth;
                // avformat_seek_file may call av_seek_frame: the outer result is authoritative.
                if (!seekDepth && result < 0) cancel(12);
                wake.notify_one();
            }
            bool resume(uint64_t epoch) {
                std::unique_lock guard(lock, std::try_to_lock);
                if (!guard.owns_lock() || epoch != generation.load() || seekDepth) return false;
                int expected = 11;
                reason.compare_exchange_strong(expected, 0);
                wake.notify_one();
                return reason.load() == 0;
            }
            uint64_t epoch() const { return generation.load(); }
            void offer(Format* format, Packet* packet, const Packet& value, Rational base, uint64_t epoch) {
                if ((reason.load() != 0 && reason.load() != 11) || value.stream != secondary.load()) return;
                std::unique_lock guard(lock, std::try_to_lock);
                if (!guard.owns_lock()) { skipped++; return; }
                if ((reason.load() != 0 && reason.load() != 11) || seekDepth || epoch != generation.load() || value.stream != secondary.load()) return;
                // Retired items are freed by the worker, never by the host reader/seek thread.
                if (!queue.empty() && queue.front().generation != generation.load()) { skipped++; return; }
                if (queue.size() >= kQueuePackets || queuedBytes + static_cast<unsigned>(value.size) > kQueueBytes) {
                    dropped++; cancel(7); return;
                }
                // Limit copied side data as well as payload; never deep-copy an
                // unbounded host allocation on the reader thread.
                struct Side { uint8_t* data; std::size_t size; int type; };
                std::size_t size = static_cast<unsigned>(value.size);
                if (value.size > 65536 || value.sideDataCount < 0 || value.sideDataCount > 16) {
                    refused++; cancel(8); return;
                }
                for (int i = 0; i < value.sideDataCount; ++i) {
                    Side side{};
                    if (!readMemory(static_cast<const uint8_t*>(value.sideData) + i * sizeof(Side), &side, sizeof(side)) ||
                        side.size > 65536 || size + side.size > 131072) { refused++; cancel(8); return; }
                    size += side.size;
                }
                if (queuedBytes + size > kQueueBytes) { dropped++; cancel(7); return; }
                Parameters* parameters = nullptr;
                if (!configured) {
                    Format header{};
                    Stream* pointer = nullptr;
                    Stream stream{};
                    if (!readObject(format, header) || !header.streams || value.stream < 0 ||
                        static_cast<unsigned>(value.stream) >= header.count ||
                        !readObject(header.streams + value.stream, pointer) || !readObject(pointer, stream) ||
                        stream.index != value.stream || !(parameters = copyParameters(stream.parameters))) {
                        refused++; cancel(8); return;
                    }
                }
                const int64_t copyStarted = nowUs();
                // clone preserves side data, duration and ownership. The worker makes
                // its payload writable before decoding, so host bytes stay untouched.
                auto* copy = api.clonePacket(packet);
                if (!copy) {
                    if (parameters) decoderApi.freeParameters(&parameters);
                    refused++; cancel(8); return;
                }
                queue.push_back({generation.load(), copy, parameters, base, size, nowUs()});
                configured = true;
                queuedBytes += size;
                stats.copied++;
                const auto copyUs = static_cast<uint64_t>(nowUs() - copyStarted);
                stats.copyTotalUs += copyUs;
                if (copyUs > stats.copyMaxUs) stats.copyMaxUs = copyUs;
                if (queue.size() > stats.highWater) stats.highWater = queue.size();
                wake.notify_one();
            }
            std::string report() {
                std::lock_guard guard(lock);
                std::ostringstream out;
                out << "\ndecodeState=" << (secondary.load() < 0 ? "disabled" : reason.load() == 11 ? "seeking" : reason.load() ? "stopped" : stats.opened ? "decoding" : "waiting")
                    << " secondary=" << secondary.load() << " reason=" << reason.load()
                    << " epoch=" << generation.load() << " seeks=" << seeks << " seekDepth=" << seekDepth
                    << " lifetime=session timeLimit=none"
                    << " reasonName=" << reasonName(reason.load())
                    << " decoderOpened=" << stats.opened << " copied=" << stats.copied << " decoded=" << stats.decoded
                    << " cues=" << stats.cues << " clears=" << stats.clears << " textBytes=" << stats.textBytes
                    << " errors=" << stats.errors << " invalidTimes=" << stats.invalidTimes << " unknownEnds=" << stats.unknownEnds
                    << " ptsRegressions=" << stats.regressions << " firstStartUs=" << stats.firstUs
                    << " lastStartUs=" << stats.lastUs << " lastEndUs=" << stats.lastEndUs
                    << " cueOutputPending=" << output.size() << " queue=" << queue.size() << " highWater=" << stats.highWater << " dropped=" << dropped.load()
                    << " skipped=" << skipped.load() << " refused=" << refused.load()
                    << " decodeMaxUs=" << stats.maxUs << " decodeTotalUs=" << stats.totalUs
                    << " queueWaitMaxUs=" << stats.maxWaitUs << " copyMaxUs=" << stats.copyMaxUs << " copyTotalUs=" << stats.copyTotalUs << " worker=true content=redacted";
                return out.str();
            }
            void outputMode(bool enabled) {
                std::lock_guard guard(lock);
                outputEnabled = enabled; output.clear(); outputBytes = 0;
            }
            std::vector<uint8_t> drain() {
                std::vector<uint8_t> out;
                std::unique_lock guard(lock, std::try_to_lock);
                const int state = guard.owns_lock() ? reason.load() : -1;
                integer(out, 2, 4);
                integer(out, static_cast<uint32_t>(state), 4);
                integer(out, generation.load(), 8);
                if (!guard.owns_lock() || (state != 0 && state != 11)) {
                    if (guard.owns_lock()) { output.clear(); outputBytes = 0; }
                    integer(out, 0, 4); return out;
                }
                std::deque<Output> ready;
                ready.swap(output); outputBytes = 0;
                guard.unlock();
                integer(out, ready.size(), 4);
                for (const auto& event : ready) {
                    integer(out, static_cast<uint64_t>(event.start), 8);
                    integer(out, static_cast<uint64_t>(event.end), 8);
                    integer(out, event.text.size(), 4);
                    out.insert(out.end(), event.text.begin(), event.text.end());
                }
                return out;
            }
        private:
            std::mutex lock;
            std::condition_variable wake;
            std::deque<Item> queue;
            std::size_t queuedBytes = 0;
            std::atomic<uint64_t> generation{0}, skipped{0}, dropped{0}, refused{0};
            std::atomic<int> reason{1}, secondary{-1};
            uint64_t sessionId = 0, seeks = 0;
            unsigned seekDepth = 0;
            bool configured = false;
            Stats stats;
            std::deque<Output> output;
            std::size_t outputBytes = 0;
            bool outputEnabled = false;
            static const char* reasonName(int code) {
                switch (code) {
                    case 0: return "none";
                    case 1: return "manual_or_lifecycle";
                    case 2: return "seek";
                    case 3: return "source_closed";
                    case 4: return "context_ambiguous";
                    case 7: return "queue_budget";
                    case 8: return "copy_refused";
                    case 9: return "decode_failed";
                    case 10: return "preview_output_budget";
                    case 11: return "seek_waiting_clock";
                    case 12: return "seek_failed";
                    case 13: return "source_or_tracks_changed";
                    default: return "unknown";
                }
            }
            void loop() {
                setpriority(PRIO_PROCESS, static_cast<id_t>(syscall(__NR_gettid)), 10);
                uint64_t current = 0;
                SubtitleDecoder* decoder = nullptr;
                for (;;) {
                    Item item{};
                    bool hasItem = false;
                    {
                        std::unique_lock guard(lock);
                        const auto changed = [this, current] { return !queue.empty() || generation.load() != current; };
                        wake.wait_for(guard, std::chrono::seconds(1), changed);
                        if (current != generation.load()) {
                            current = generation.load();
                            guard.unlock(); delete decoder; decoder = nullptr; guard.lock();
                        }
                        if (!queue.empty()) {
                            item = queue.front(); queue.pop_front(); queuedBytes -= item.bytes; hasItem = true;
                        }
                    }
                    if (!hasItem) continue;
                    const int64_t started = nowUs();
                    bool valid = (reason.load() == 0 || reason.load() == 11) && item.generation == generation.load();
                    // A new observation may start while the old decoder is being
                    // destroyed outside the mutex. Bind local decoder state to the
                    // dequeued item's generation before accepting its configuration.
                    if (valid && current != item.generation) {
                        delete decoder; decoder = nullptr; current = item.generation;
                    }
                    if (valid && item.parameters) {
                        delete decoder;
                        decoder = new SubtitleDecoder;
                        valid = decoder->open(item.parameters, item.timeBase);
                    }
                    if (item.parameters) decoderApi.freeParameters(&item.parameters);
                    DecodedCue cue;
                    valid = valid && decoder && decoderApi.makeWritable(item.packet) >= 0;
                    if (valid) cue = decoder->decode(item.packet);
                    api.freePacket(&item.packet);
                    const auto elapsed = static_cast<uint64_t>(nowUs() - started);
                    std::lock_guard guard(lock);
                    if ((reason.load() != 0 && reason.load() != 11) || item.generation != generation.load()) continue;
                    if (!valid || !cue.valid || cue.result < 0) { stats.errors++; cancel(9); continue; }
                    stats.opened = true; stats.decoded++;
                    stats.totalUs += elapsed;
                    if (elapsed > stats.maxUs) stats.maxUs = elapsed;
                    const auto wait = static_cast<uint64_t>(started - item.offered);
                    if (wait > stats.maxWaitUs) stats.maxWaitUs = wait;
                    if (outputEnabled && ((cue.got && cue.bytes && cue.startUs != INT64_MIN && cue.endUs > cue.startUs) ||
                                          (cue.clear && cue.startUs != INT64_MIN))) {
                        if (output.size() >= kOutputEvents || outputBytes + cue.text.size() > kOutputBytes) {
                            cancel(10); output.clear(); outputBytes = 0; continue;
                        }
                        outputBytes += cue.text.size();
                        output.push_back({cue.startUs, cue.clear ? cue.startUs : cue.endUs, std::move(cue.text)});
                    }
                    if (cue.clear) stats.clears++;
                    if (cue.got && cue.bytes) {
                        stats.cues++; stats.textBytes += cue.bytes;
                        if (cue.startUs == INT64_MIN) stats.invalidTimes++;
                        else {
                            if (stats.firstUs == INT64_MIN) stats.firstUs = cue.startUs;
                            if (stats.lastUs != INT64_MIN && cue.startUs < stats.lastUs) stats.regressions++;
                            stats.lastUs = cue.startUs;
                        }
                        stats.lastEndUs = cue.endUs;
                        if (cue.endUs == INT64_MIN) stats.unknownEnds++;
                        else if (cue.endUs < cue.startUs) stats.invalidTimes++;
                    }
                }
            }
        };
// The diagnostic hook library stays loaded for the process lifetime. Keep one
// worker, not one thread per observation. No Activity/Context is retained.
        Worker& worker() { static auto* value = new Worker; return *value; }
    }  // namespace
    void startDecode(int secondary) { worker().start(secondary); }
    void cancelDecode(int reason) { worker().cancel(reason); }
    uint64_t requestDecodeSeek() { return worker().seek(false); }
    uint64_t beginNativeDecodeSeek() { return worker().seek(true); }
    void endNativeDecodeSeek(uint64_t session, int result) { worker().seekFinished(session, result); }
    bool resumeDecodeSeek(uint64_t epoch) { return worker().resume(epoch); }
    uint64_t decodeEpoch() { return worker().epoch(); }
    void offerDecode(Format* format, Packet* packet, const Packet& value, Rational base, uint64_t epoch) { worker().offer(format, packet, value, base, epoch); }
    std::string decoderReport() { return worker().report(); }
}  // namespace subtitle_probe
namespace subtitle_probe { std::vector<uint8_t> drainDecoded() { return worker().drain(); }
    void enableDecodedOutput(bool enabled) { worker().outputMode(enabled); } }
