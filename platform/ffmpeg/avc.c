// SPDX-License-Identifier: GPL-3.0-only
// The optional decoder is built and replaced independently from Android UI code.
#include <jni.h>
#include <android/native_window_jni.h>
#include <libavcodec/avcodec.h>
#include <libavutil/log.h>
#include <libavutil/mem.h>
#include <libswscale/swscale.h>

typedef struct {
    AVCodecContext *codec;
    AVPacket *packet;
    AVFrame *frame;
    struct SwsContext *convert;
    ANativeWindow *window;
    int width, height;
} Decoder;

static void destroy(Decoder *d) {
    if (!d) return;
    if (d->window) ANativeWindow_release(d->window);
    sws_freeContext(d->convert);
    av_packet_free(&d->packet);
    av_frame_free(&d->frame);
    avcodec_free_context(&d->codec);
    av_free(d);
}

#define METHOD(name) Java_io_github_zhaibingye_flowlight_media_NativeAvc_##name

JNIEXPORT jlong JNICALL METHOD(open)(JNIEnv *env, jobject self, jobject surface,
        jint width, jint height, jbyteArray config) {
    av_log_set_level(AV_LOG_QUIET);
    int size = (*env)->GetArrayLength(env, config);
    if (width < 64 || height < 64 || width > 1920 || height > 1920 ||
        width * height > 1920 * 1080 || size < 10 || size > 65536) return 0;
    Decoder *d = av_mallocz(sizeof(*d));
    if (!d) return 0;
    d->width = width;
    d->height = height;
    const AVCodec *avc = avcodec_find_decoder(AV_CODEC_ID_H264);
    d->codec = avc ? avcodec_alloc_context3(avc) : NULL;
    d->packet = av_packet_alloc();
    d->frame = av_frame_alloc();
    d->window = ANativeWindow_fromSurface(env, surface);
    if (!d->codec || !d->packet || !d->frame || !d->window) goto fail;
    d->codec->thread_type = FF_THREAD_SLICE;
    d->codec->thread_count = 2;
    d->codec->max_pixels = 1920 * 1088;
    d->codec->extradata = av_mallocz(size + AV_INPUT_BUFFER_PADDING_SIZE);
    if (!d->codec->extradata) goto fail;
    d->codec->extradata_size = size;
    (*env)->GetByteArrayRegion(env, config, 0, size, (jbyte*)d->codec->extradata);
    if ((*env)->ExceptionCheck(env) || avcodec_open2(d->codec, avc, NULL) < 0) goto fail;
    if (ANativeWindow_setBuffersGeometry(d->window, width, height, WINDOW_FORMAT_RGBA_8888)) goto fail;
    return (jlong)(intptr_t)d;
fail:
    destroy(d);
    return 0;
}

JNIEXPORT jint JNICALL METHOD(decode)(JNIEnv *env, jobject self, jlong handle, jobject input, jint count) {
    Decoder *d = (Decoder*)(intptr_t)handle;
    const void *data = (*env)->GetDirectBufferAddress(env, input);
    if (!data || count < 1 || count > 16*1024*1024 || count > (*env)->GetDirectBufferCapacity(env, input)) return -1;
    if (av_new_packet(d->packet, count) < 0) return -1;
    memcpy(d->packet->data, data, count);
    int ret = avcodec_send_packet(d->codec, d->packet);
    av_packet_unref(d->packet);
    if (ret < 0) return -1;
    int displayed = 0;
    AVFrame *f = d->frame;
    while ((ret = avcodec_receive_frame(d->codec, f)) >= 0) {
        if (f->width != d->width || f->height != d->height ||
            (f->format != AV_PIX_FMT_YUV420P && f->format != AV_PIX_FMT_YUVJ420P)) return -1;
        d->convert = sws_getCachedContext(d->convert, d->width, d->height, f->format,
            d->width, d->height, AV_PIX_FMT_RGBA, SWS_FAST_BILINEAR, NULL, NULL, NULL);
        if (!d->convert) return -1;
        ANativeWindow_Buffer out;
        if (ANativeWindow_lock(d->window, &out, NULL)) return -1;
        int rows = 0;
        if (out.width == d->width && out.height == d->height && out.stride >= d->width &&
            out.format == WINDOW_FORMAT_RGBA_8888) {
            uint8_t *dst[4] = {out.bits};
            int stride[4] = {4 * out.stride};
            rows = sws_scale(d->convert, (const uint8_t *const*)f->data, f->linesize,
                0, d->height, dst, stride);
        }
        av_frame_unref(f);
        if (ANativeWindow_unlockAndPost(d->window) || rows != d->height) return -1;
        displayed++;
    }
    return ret == AVERROR(EAGAIN) ? displayed : -1;
}

JNIEXPORT void JNICALL METHOD(close)(JNIEnv *env, jobject self, jlong handle) {
    destroy((Decoder*)(intptr_t)handle);
}
