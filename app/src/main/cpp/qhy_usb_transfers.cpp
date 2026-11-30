#include "qhyccd/libusb-1.0/libusb.h"
#include <mutex>
#include <new>

// The QHY SDK keeps a USB transfer array until StopAsyQCamLive. Its asynchronous
// error callback can free a transfer without clearing its array slot. Serialize
// cancellation with retirement so libusb never locks an already freed transfer.
// Only references from the statically linked QHY SDK are wrapped.
namespace {
struct TransferEntry {
    libusb_transfer* transfer;
    TransferEntry* next;
};
std::mutex transfersMutex;
TransferEntry* transfers = nullptr;

TransferEntry** findEntry(libusb_transfer* transfer) {
    auto entry = &transfers;
    while (*entry && (*entry)->transfer != transfer) entry = &(*entry)->next;
    return entry;
}
}

extern "C" {
libusb_transfer* __real_libusb_alloc_transfer(int isoPackets);
void __real_libusb_free_transfer(libusb_transfer* transfer);
int __real_libusb_cancel_transfer(libusb_transfer* transfer);

__attribute__((visibility("hidden")))
libusb_transfer* __wrap_libusb_alloc_transfer(int isoPackets) {
    auto entry = new (std::nothrow) TransferEntry;
    if (!entry) return nullptr;
    auto transfer = __real_libusb_alloc_transfer(isoPackets);
    if (!transfer) {
        delete entry;
        return nullptr;
    }
    std::lock_guard<std::mutex> lock(transfersMutex);
    *entry = {transfer, transfers};
    transfers = entry;
    return transfer;
}

__attribute__((visibility("hidden")))
void __wrap_libusb_free_transfer(libusb_transfer* transfer) {
    TransferEntry* retired;
    {
        std::lock_guard<std::mutex> lock(transfersMutex);
        auto entry = findEntry(transfer);
        if (!*entry) return;
        retired = *entry;
        *entry = retired->next;
    }
    __real_libusb_free_transfer(transfer);
    delete retired;
}

__attribute__((visibility("hidden")))
int __wrap_libusb_cancel_transfer(libusb_transfer* transfer) {
    std::lock_guard<std::mutex> lock(transfersMutex);
    if (!*findEntry(transfer)) return LIBUSB_ERROR_NOT_FOUND;
    return __real_libusb_cancel_transfer(transfer);
}
}
