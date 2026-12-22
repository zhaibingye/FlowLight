#pragma once
#include <windns.h>
#include <memory>
#include <mutex>
#include <deque>
#include <string>
#include <vector>

namespace flowlight {
// One worker owns the JNI handle. DNSAPI may still call back after cancellation,
// so each accepted operation retains itself until its terminal callback.
class DnsOperation {
    std::mutex lock;
    std::shared_ptr<DnsOperation> pending;
    DNS_SERVICE_CANCEL cancel{};
    DNS_SERVICE_BROWSE_REQUEST browse{};
    DNS_SERVICE_RESOLVE_REQUEST resolve{};
    std::wstring name;
    std::deque<std::vector<std::wstring>> events;
    bool resolving{};

    void finish() {
        std::shared_ptr<DnsOperation> keep;
        std::lock_guard guard(lock);
        keep = std::move(pending);
    }

    static void WINAPI onBrowse(DWORD status, void* context, PDNS_RECORD records) noexcept {
        auto self = static_cast<DnsOperation*>(context);
        try {
            if (status == ERROR_SUCCESS) {
                std::lock_guard guard(self->lock);
                for (auto r = records; r && self->events.size() < 64; r = r->pNext) {
                    auto event = browseEvent(*r);
                    if (!event.empty()) self->events.push_back(std::move(event));
                }
            }
        } catch (...) { /* An unavailable discovery path must not stop casting. */ }
        if (records) DnsRecordListFree(records, DnsFreeRecordList);
        if (status == ERROR_CANCELLED) self->finish();
    }

    static void WINAPI onResolve(DWORD status, void* context, PDNS_SERVICE_INSTANCE instance) noexcept {
        auto self = static_cast<DnsOperation*>(context);
        try {
            std::lock_guard guard(self->lock);
            if (status == ERROR_SUCCESS && instance) self->events.push_back(fields(*instance));
        } catch (...) {}
        if (instance) DnsServiceFreeInstance(instance);
        self->finish();
    }

public:
    static std::vector<std::wstring> browseEvent(const DNS_RECORD& record) {
        if (record.wType != DNS_TYPE_PTR || !record.Data.PTR.pNameHost) return {};
        return {record.dwTtl ? L"+" : L"-", record.Data.PTR.pNameHost};
    }

    static std::vector<std::wstring> fields(const DNS_SERVICE_INSTANCE& service) {
        if (!service.ip4Address || !service.wPort || service.dwPropertyCount > 32 ||
            !service.keys || !service.values) return {};
        const auto ip = reinterpret_cast<const BYTE*>(service.ip4Address);
        std::vector<std::wstring> row{std::to_wstring(ip[0]) + L"." + std::to_wstring(ip[1]) +
            L"." + std::to_wstring(ip[2]) + L"." + std::to_wstring(ip[3]), std::to_wstring(service.wPort)};
        for (DWORD i = 0; i < service.dwPropertyCount; ++i) {
            if (!service.keys[i]) return {};
            row.emplace_back(service.keys[i]);
            row.emplace_back(service.values[i] ? service.values[i] : L"");
        }
        return row;
    }

    using Handle = std::shared_ptr<DnsOperation>;
    static Handle start(ULONG index, const std::wstring& instance) {
        if (!index) return {};
        auto op = std::make_shared<DnsOperation>();
        op->name = instance;
        op->resolving = !instance.empty();
        op->pending = op;
        DNS_STATUS result;
        if (op->resolving) {
            op->resolve = {DNS_QUERY_REQUEST_VERSION1, index, op->name.data(), onResolve, op.get()};
            result = DnsServiceResolve(&op->resolve, &op->cancel);
        } else {
            op->browse.Version = DNS_QUERY_REQUEST_VERSION1;
            op->browse.InterfaceIndex = index;
            op->browse.QueryName = L"_flowlight._tcp.local";
            op->browse.pBrowseCallback = onBrowse;
            op->browse.pQueryContext = op.get();
            result = DnsServiceBrowse(&op->browse, &op->cancel);
        }
        if (result == DNS_REQUEST_PENDING) return op;
        op->finish();
        return {};
    }

    bool next(std::vector<std::wstring>& row) {
        std::lock_guard guard(lock);
        if (events.empty()) return !pending; // Empty result means completion without an answer.
        row = std::move(events.front());
        events.pop_front();
        return true;
    }

    void close() {
        { std::lock_guard guard(lock); if (!pending) return; }
        // Do not hold the lock while calling into DNSAPI: cancellation can be synchronous.
        if (resolving) DnsServiceResolveCancel(&cancel);
        else DnsServiceBrowseCancel(&cancel);
    }
};
} // namespace flowlight
