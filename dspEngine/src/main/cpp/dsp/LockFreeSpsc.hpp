#pragma once

#include <atomic>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <type_traits>
#include <vector>

namespace soundbrain::dsp {

/**
 * Wait-free single-producer single-consumer (SPSC) ring buffer for real-time audio.
 * Capacity must be a power of 2. Zero locks and zero heap allocations on push/pop/flush.
 */
template <typename T>
class LockFreeSpsc {
    static_assert(std::is_trivially_copyable_v<T>, "SPSC element must be trivially copyable");

public:
    explicit LockFreeSpsc(size_t capacityPowerOf2)
        : capacity_(nextPowerOfTwo(capacityPowerOf2)),
          mask_(capacity_ - 1),
          storage_(capacity_) {}

    size_t capacity() const noexcept { return capacity_; }

    size_t availableToRead() const noexcept {
        const size_t w = writeIndex_.load(std::memory_order_acquire);
        const size_t r = readIndex_.load(std::memory_order_relaxed);
        return w - r;
    }

    size_t availableToWrite() const noexcept {
        const size_t w = writeIndex_.load(std::memory_order_relaxed);
        const size_t r = readIndex_.load(std::memory_order_acquire);
        return capacity_ - (w - r);
    }

    // Producer-only: pushes up to count elements; returns actual count pushed.
    size_t push(const T* data, size_t count) noexcept {
        if (count == 0 || data == nullptr) return 0;
        const size_t w = writeIndex_.load(std::memory_order_relaxed);
        const size_t r = readIndex_.load(std::memory_order_acquire);
        const size_t space = capacity_ - (w - r);
        const size_t toWrite = (count < space) ? count : space;
        if (toWrite == 0) return 0;

        const size_t start = w & mask_;
        const size_t first = std::min(toWrite, capacity_ - start);
        std::memcpy(&storage_[start], data, first * sizeof(T));
        if (toWrite > first) {
            std::memcpy(&storage_[0], data + first, (toWrite - first) * sizeof(T));
        }
        writeIndex_.store(w + toWrite, std::memory_order_release);
        return toWrite;
    }

    bool pushOne(const T& item) noexcept {
        return push(&item, 1) == 1;
    }

    // Consumer-only: drains any pending flush request safely without racing the producer.
    bool consumeFlushIfRequested() noexcept {
        if (!flushRequested_.exchange(false, std::memory_order_acq_rel)) {
            return false;
        }
        const size_t w = writeIndex_.load(std::memory_order_acquire);
        readIndex_.store(w, std::memory_order_release);
        flushAck_.fetch_add(1, std::memory_order_release);
        return true;
    }

    // Consumer-only: pops up to count elements; returns actual count popped.
    size_t pop(T* out, size_t count) noexcept {
        if (count == 0 || out == nullptr) return 0;
        const size_t r = readIndex_.load(std::memory_order_relaxed);
        const size_t w = writeIndex_.load(std::memory_order_acquire);
        const size_t avail = w - r;
        const size_t toRead = (count < avail) ? count : avail;
        if (toRead == 0) return 0;

        const size_t start = r & mask_;
        const size_t first = std::min(toRead, capacity_ - start);
        std::memcpy(out, &storage_[start], first * sizeof(T));
        if (toRead > first) {
            std::memcpy(out + first, &storage_[0], (toRead - first) * sizeof(T));
        }
        readIndex_.store(r + toRead, std::memory_order_release);
        return toRead;
    }

    bool popOne(T& out) noexcept {
        return pop(&out, 1) == 1;
    }

    // Thread-safe flush request (producer calls on seek/reset; consumer applies lock-free).
    void requestFlush() noexcept {
        flushRequested_.store(true, std::memory_order_release);
    }

    // Only call when BOTH producer and consumer are stopped/quiescent.
    void resetUnsafe() noexcept {
        flushRequested_.store(false, std::memory_order_relaxed);
        readIndex_.store(0, std::memory_order_relaxed);
        writeIndex_.store(0, std::memory_order_relaxed);
    }

    uint64_t flushAckCount() const noexcept {
        return flushAck_.load(std::memory_order_acquire);
    }

private:
    static size_t nextPowerOfTwo(size_t n) noexcept {
        size_t p = 1;
        while (p < n) p <<= 1;
        return p;
    }

    const size_t capacity_;
    const size_t mask_;
    std::vector<T> storage_;

    alignas(64) std::atomic<size_t> writeIndex_{0};
    alignas(64) std::atomic<size_t> readIndex_{0};
    alignas(64) std::atomic<bool> flushRequested_{false};
    alignas(64) std::atomic<uint64_t> flushAck_{0};
};

} // namespace soundbrain::dsp
