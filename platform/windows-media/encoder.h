#pragma once
#include <mfapi.h>
#include <mfidl.h>
#include <mferror.h>
#include <mftransform.h>
#include <codecapi.h>
#include <wmcodecdsp.h>
#include <vector>
#include <deque>

using winrt::com_ptr;
using winrt::check_hresult;
using Bytes = std::vector<BYTE>;

// Each pipeline is created, polled and released on its own MTA worker.
struct Apartment {
    Apartment() {
        winrt::init_apartment();
        try { check_hresult(MFStartup(MF_VERSION, MFSTARTUP_FULL)); }
        catch (...) { winrt::uninit_apartment(); throw; }
    }
    ~Apartment() { MFShutdown(); winrt::uninit_apartment(); }
};

struct BufferLock {
    IMFMediaBuffer* buffer;
    BYTE* data{};
    DWORD size{};
    BufferLock(IMFMediaBuffer* b) : buffer(b) { check_hresult(b->Lock(&data, nullptr, &size)); }
    ~BufferLock() { buffer->Unlock(); }
};

struct Encoder {
    com_ptr<IMFTransform> codec;
    std::deque<Bytes> output;

    com_ptr<IMFMediaEventGenerator> events;
    com_ptr<IMFActivate> activation;
    unsigned inputCredit{};
    unsigned long long busyDrops{};
    bool streaming = false;
    bool drained = false;

    void resetHardware() {
        if (streaming && events) {
            // Complete outstanding async requests before releasing the driver and MF.
            codec->ProcessMessage(MFT_MESSAGE_NOTIFY_END_OF_STREAM, 0);
            if (SUCCEEDED(codec->ProcessMessage(MFT_MESSAGE_COMMAND_DRAIN, 0))) {
                const auto until = GetTickCount64() + 300;
                try {
                    while (!drained && GetTickCount64() < until) {
                        pump();
                        if (!drained) Sleep(2);
                    }
                } catch (...) {}
            }
            codec->ProcessMessage(MFT_MESSAGE_COMMAND_FLUSH, 0);
            codec->ProcessMessage(MFT_MESSAGE_NOTIFY_END_STREAMING, 0);
        }
        streaming = drained = false;
        events = nullptr;
        codec = nullptr;
        if (activation) activation->ShutdownObject();
        activation = nullptr;
        inputCredit = 0;
        output.clear();
    }
    ~Encoder() { resetHardware(); }

    bool requestKeyframe() {
        auto api = codec.try_as<ICodecAPI>();
        if (!api) return false;
        VARIANT v{};
        v.vt = VT_UI4;
        v.ulVal = 1;
        return SUCCEEDED(api->SetValue(&CODECAPI_AVEncVideoForceKeyFrame, &v));
    }

    bool setBitrate(int value) {
        auto api = codec.try_as<ICodecAPI>();
        if (!api) return false;
        VARIANT v{};
        v.vt = VT_UI4;
        v.ulVal = value;
        return SUCCEEDED(api->SetValue(&CODECAPI_AVEncCommonMeanBitRate, &v));
    }

    void openVideo(int w, int h, int fps, int bitrate, bool preferHardware, bool requireHardware = false, bool hevc = false) {
        const GUID& subtype = hevc ? MFVideoFormat_HEVC : MFVideoFormat_H264;
        if (preferHardware) {
            MFT_REGISTER_TYPE_INFO sink{MFMediaType_Video, subtype};
            MFT_REGISTER_TYPE_INFO source{MFMediaType_Video, MFVideoFormat_NV12};
            IMFActivate** candidates{};
            UINT32 count{};
            if (SUCCEEDED(MFTEnumEx(MFT_CATEGORY_VIDEO_ENCODER, MFT_ENUM_FLAG_HARDWARE |
                MFT_ENUM_FLAG_SORTANDFILTER, &source, &sink, &candidates, &count))) {
                for (UINT32 i = 0; i < count; ++i) {
                    com_ptr<IMFActivate> candidate;
                    candidate.attach(candidates[i]);
                    if (codec) continue;
                    try {
                        activation = candidate;
                        check_hresult(activation->ActivateObject(IID_PPV_ARGS(codec.put())));
                        com_ptr<IMFAttributes> attributes;
                        check_hresult(codec->GetAttributes(attributes.put()));
                        check_hresult(attributes->SetUINT32(MF_TRANSFORM_ASYNC_UNLOCK, TRUE));
                        events = codec.as<IMFMediaEventGenerator>();
                        configureVideo(w, h, fps, bitrate, subtype);
                    } catch (...) { resetHardware(); }
                }
                CoTaskMemFree(candidates);
                if (codec) return;
            }
        }
        if (hevc || requireHardware) throw winrt::hresult_not_implemented();
        codec = winrt::create_instance<IMFTransform>(CLSID_CMSH264EncoderMFT);
        configureVideo(w, h, fps, bitrate, subtype);
    }

    void configureVideo(int w, int h, int fps, int bitrate, const GUID& subtype) {
        if (auto api = codec.try_as<ICodecAPI>()) {
            VARIANT value{};
            value.vt = VT_BOOL;
            value.boolVal = VARIANT_TRUE;
            api->SetValue(&CODECAPI_AVLowLatencyMode, &value);
            value.vt = VT_UI4;
            value.ulVal = 0;
            api->SetValue(&CODECAPI_AVEncMPVDefaultBPictureCount, &value);
            value.ulVal = eAVEncCommonRateControlMode_CBR;
            api->SetValue(&CODECAPI_AVEncCommonRateControlMode, &value);
            value.ulVal = fps * 2;
            api->SetValue(&CODECAPI_AVEncMPVGOPSize, &value);
        }
        // Microsoft's synchronous AVC encoder requires the output type first.
        for (bool encoded : {true, false}) {
            com_ptr<IMFMediaType> type;
            check_hresult(MFCreateMediaType(type.put()));
            check_hresult(type->SetGUID(MF_MT_MAJOR_TYPE, MFMediaType_Video));
            check_hresult(type->SetGUID(MF_MT_SUBTYPE, encoded ? subtype : MFVideoFormat_NV12));
            check_hresult(MFSetAttributeSize(type.get(), MF_MT_FRAME_SIZE, w, h));
            check_hresult(MFSetAttributeRatio(type.get(), MF_MT_FRAME_RATE, fps, 1));
            check_hresult(MFSetAttributeRatio(type.get(), MF_MT_PIXEL_ASPECT_RATIO, 1, 1));
            check_hresult(type->SetUINT32(MF_MT_INTERLACE_MODE, MFVideoInterlace_Progressive));
            if (encoded) {
                check_hresult(type->SetUINT32(MF_MT_AVG_BITRATE, bitrate));
                check_hresult(type->SetUINT32(MF_MT_MPEG2_PROFILE, subtype == MFVideoFormat_HEVC
                    ? UINT32(eAVEncH265VProfile_Main_420_8) : UINT32(eAVEncH264VProfile_Base)));
                check_hresult(codec->SetOutputType(0, type.get(), 0));
            } else {
                check_hresult(type->SetUINT32(MF_MT_DEFAULT_STRIDE, w));
                check_hresult(type->SetUINT32(MF_MT_SAMPLE_SIZE, w*h*3/2));
                check_hresult(codec->SetInputType(0, type.get(), 0));
            }
        }
        start();
        com_ptr<IMFMediaType> format;
        check_hresult(codec->GetOutputCurrentType(0, format.put()));
        UINT32 count{};
        if (SUCCEEDED(format->GetBlobSize(MF_MT_MPEG_SEQUENCE_HEADER, &count)) && count) {
            Bytes header(count);
            check_hresult(format->GetBlob(MF_MT_MPEG_SEQUENCE_HEADER, header.data(), count, nullptr));
            // The packetizer can extract VPS/SPS/PPS from hvcC as well as Annex B.
            if ((count >= 4 && header[0] == 0 && header[1] == 0) ||
                (subtype == MFVideoFormat_HEVC && count >= 23 && header[0] == 1)) {
                output.push_back(std::move(header));
            }
        }
    }

    void openAudio() {
        codec = winrt::create_instance<IMFTransform>(CLSID_AACMFTEncoder);
        for (bool encoded : {false, true}) {
            com_ptr<IMFMediaType> type;
            check_hresult(MFCreateMediaType(type.put()));
            check_hresult(type->SetGUID(MF_MT_MAJOR_TYPE, MFMediaType_Audio));
            check_hresult(type->SetGUID(MF_MT_SUBTYPE, encoded ? MFAudioFormat_AAC : MFAudioFormat_PCM));
            check_hresult(type->SetUINT32(MF_MT_AUDIO_NUM_CHANNELS, 2));
            check_hresult(type->SetUINT32(MF_MT_AUDIO_SAMPLES_PER_SECOND, 48000));
            check_hresult(type->SetUINT32(MF_MT_AUDIO_BITS_PER_SAMPLE, 16));
            check_hresult(type->SetUINT32(MF_MT_AUDIO_AVG_BYTES_PER_SECOND, encoded ? 16000 : 192000));
            if (encoded) {
                check_hresult(type->SetUINT32(MF_MT_AAC_PAYLOAD_TYPE, 0));
                check_hresult(codec->SetOutputType(0, type.get(), 0));
            } else {
                check_hresult(type->SetUINT32(MF_MT_AUDIO_BLOCK_ALIGNMENT, 4));
                check_hresult(codec->SetInputType(0, type.get(), 0));
            }
        }
        start();
    }

    void start() {
        check_hresult(codec->ProcessMessage(MFT_MESSAGE_NOTIFY_BEGIN_STREAMING, 0));
        check_hresult(codec->ProcessMessage(MFT_MESSAGE_NOTIFY_START_OF_STREAM, 0));
        streaming = true;
    }

    bool submit(const BYTE* data, DWORD size, LONGLONG pts, LONGLONG duration) {
        if (events) {
            pump();
            // A hardware MFT accepts exactly one sample per NeedInput event.
            // Skip an unencoded source frame if the device is still busy.
            if (!inputCredit) { ++busyDrops; return false; }
            --inputCredit;
        }
        com_ptr<IMFSample> input;
        com_ptr<IMFMediaBuffer> memory;
        check_hresult(MFCreateSample(input.put()));
        check_hresult(MFCreateMemoryBuffer(size, memory.put()));
        { BufferLock lock(memory.get()); memcpy(lock.data, data, size); }
        check_hresult(memory->SetCurrentLength(size));
        check_hresult(input->AddBuffer(memory.get()));
        check_hresult(input->SetSampleTime(pts));
        check_hresult(input->SetSampleDuration(duration));
        check_hresult(codec->ProcessInput(0, input.get(), 0));
        if (events) pump(); else drain();
        return true;
    }

    void pump() {
        for (;;) {
            com_ptr<IMFMediaEvent> event;
            HRESULT hr = events->GetEvent(MF_EVENT_FLAG_NO_WAIT, event.put());
            if (hr == MF_E_NO_EVENTS_AVAILABLE) return;
            check_hresult(hr);
            MediaEventType type{};
            HRESULT result{};
            check_hresult(event->GetType(&type));
            check_hresult(event->GetStatus(&result));
            check_hresult(result);
            if (type == METransformNeedInput) ++inputCredit;
            else if (type == METransformHaveOutput) drain();
            else if (type == METransformDrainComplete) drained = true;
            else if (type == MEError) throw winrt::hresult_error(E_FAIL);
        }
    }

    void drain() {
        for (;;) {
            MFT_OUTPUT_STREAM_INFO info{};
            check_hresult(codec->GetOutputStreamInfo(0, &info));
            com_ptr<IMFSample> sample;
            if (!(info.dwFlags & MFT_OUTPUT_STREAM_PROVIDES_SAMPLES)) {
                com_ptr<IMFMediaBuffer> buffer;
                check_hresult(MFCreateSample(sample.put()));
                check_hresult(MFCreateMemoryBuffer(info.cbSize, buffer.put()));
                check_hresult(sample->AddBuffer(buffer.get()));
            }
            MFT_OUTPUT_DATA_BUFFER result{0, sample.get()};
            DWORD status{};
            HRESULT hr = codec->ProcessOutput(0, 1, &result, &status);
            if (result.pEvents) result.pEvents->Release();
            if (!sample) sample.attach(result.pSample);
            if (hr == MF_E_TRANSFORM_NEED_MORE_INPUT) break;
            if (hr == MF_E_TRANSFORM_STREAM_CHANGE) {
                com_ptr<IMFMediaType> type;
                check_hresult(codec->GetOutputAvailableType(0, 0, type.put()));
                check_hresult(codec->SetOutputType(0, type.get(), 0));
                continue;
            }
            check_hresult(hr);
            if (!sample) break;
            com_ptr<IMFMediaBuffer> buffer;
            check_hresult(sample->ConvertToContiguousBuffer(buffer.put()));
            BufferLock lock(buffer.get());
            if (lock.size) output.emplace_back(lock.data, lock.data + lock.size);
            if (events) return;
        }
    }
};
