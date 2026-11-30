// Compile with app/src/main/cpp/qhy_usb_transfers.cpp and -Iapp/src/main/cpp -pthread.
#include "qhyccd/libusb-1.0/libusb.h"
#include <atomic>
#include <cassert>
#include <thread>

namespace {
libusb_transfer transfer{};
std::atomic<int> freeCalls{0}, cancelCalls{0};
std::atomic<bool> insideCancel{false}, releaseCancel{false};
}

extern "C" {
libusb_transfer* __wrap_libusb_alloc_transfer(int);
void __wrap_libusb_free_transfer(libusb_transfer*);
int __wrap_libusb_cancel_transfer(libusb_transfer*);

libusb_transfer* __real_libusb_alloc_transfer(int) { return &transfer; }
void __real_libusb_free_transfer(libusb_transfer*) { ++freeCalls; }
int __real_libusb_cancel_transfer(libusb_transfer*) {
    ++cancelCalls;
    insideCancel = true;
    while (!releaseCancel) std::this_thread::yield();
    assert(freeCalls == 0);
    return LIBUSB_SUCCESS;
}
}

int main() {
    auto slot = __wrap_libusb_alloc_transfer(0);
    std::thread stop([&] { assert(__wrap_libusb_cancel_transfer(slot) == LIBUSB_SUCCESS); });
    while (!insideCancel) std::this_thread::yield();
    std::atomic<bool> retiring{false};
    std::thread callback([&] {
        retiring = true;
        __wrap_libusb_free_transfer(slot);
    });
    while (!retiring) std::this_thread::yield();
    releaseCancel = true;
    stop.join();
    callback.join();
    // The SDK still has the slot after its error callback retired the transfer.
    assert(__wrap_libusb_cancel_transfer(slot) == LIBUSB_ERROR_NOT_FOUND);
    assert(freeCalls == 1 && cancelCalls == 1);
    slot = __wrap_libusb_alloc_transfer(0);
    __wrap_libusb_free_transfer(slot);
    assert(freeCalls == 2);
}
