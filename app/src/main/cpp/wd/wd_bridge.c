/*
 * Husk WD (Wayland direct) 宿主侧 JNI 桥。
 *
 * 链路：
 *   guest: mutter --wd ──(unix socket)──► libdisplay_daemon
 *                                             │ dma-buf fd
 *   app: libdisplay_consumer ◄────────────────┘
 *              │ dequeueBuffer / queueBuffer
 *              ▼
 *          SurfaceView 自己的 BufferQueue ──► SurfaceFlinger
 *
 * 呈现使用 SurfaceView 的 ANativeWindow BufferQueue，而不是另建一个
 * SurfaceControl。后者会继承父 Surface 的 rotation/crop，出现竖屏几何、
 * 横屏内容被横向拉伸、Dock/顶栏残影等问题。BufferQueue 路径同时提供
 * acquire/release fence 和正确的槽位所有权。
 *
 * 本文件只做显示；输入走 anland 协议自带虚拟输入通道。
 * GPL-3.0（上游 Anland 组件），见 app/src/main/cpp/anland/LICENSE。
 */

#define LOG_TAG "HuskWD"

#include <jni.h>
#include <android/log.h>
#include <android/native_window.h>
#include <android/native_window_jni.h>
#include <android/hardware_buffer.h>
#include <aaudio/AAudio.h>
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <pthread.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/uio.h>
#include <sys/stat.h>
#include <unistd.h>
#include <time.h>

#include "anw_hidden.h"
#include "common/protocol.h"
#include "libdisplay_consumer/display_consumer.h"
#include "libdisplay_daemon/display_daemon.h"
#include <android/hardware_buffer.h>
#define EGL_EGLEXT_PROTOTYPES 1
#define GL_GLEXT_PROTOTYPES 1
#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <GLES2/gl2.h>
#include <GLES2/gl2ext.h>
#include <dlfcn.h>

#ifndef EGL_OPENGL_ES3_BIT_KHR
#define EGL_OPENGL_ES3_BIT_KHR 0x00000040
#endif
#ifndef GL_UNPACK_ROW_LENGTH
#define GL_UNPACK_ROW_LENGTH 0x0CF2
#endif

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

#define MAX_COLLECT_BUFS 20
#define ENCODER_EXPECTED_BUFS 17
#define PIXEL_FORMAT_ABGR8888 1u
typedef int (*pfn_set_buffers_timestamp)(ANativeWindow *, int64_t);
static pfn_set_buffers_timestamp load_timestamp_fn(void);
static int64_t monotonic_ns(void);
/* BufferQueue is allocated as RGBX so SurfaceFlinger ignores alpha. The byte
 * layout is identical to ABGR8888; telling Clutter ABGR keeps its RGBA render
 * target valid, while the alpha channel is not composited. */

/* 像素 dma-buf 的 fd 不能按下标取。
 *
 * 高通 gralloc 只给 1 个 fd，data[0] 就是像素；MTK gralloc 给 3 个，
 * data[0] 是 anon_inode:gralloc_extra（size 0），data[1] 才是 /dmabuf。
 * 写死下标在两平台上不能同时成立：MTK 上拿到 size 0 的元数据通道，
 * guest 侧 import 会直接报 KBASE_IOCTL_MEM_IMPORT failed。
 *
 * 按 readlink 认 /dmabuf 前缀，认不到退 data[1]，再退 data[0]。
 * 高通上认不到时退回 data[0]，与旧行为完全一致，零影响。 */
static int pick_pixel_fd(const native_handle_t *h) {
    if (!h || h->numFds < 1)
        return -1;
    for (int i = 0; i < h->numFds; i++) {
        int fd = h->data[i];
        if (fd < 0)
            continue;
        char path[64], link[256];
        snprintf(path, sizeof path, "/proc/self/fd/%d", fd);
        ssize_t n = readlink(path, link, sizeof link - 1);
        if (n > 0 && n < (ssize_t)sizeof link) {
            link[n] = '\0';
            if (strncmp(link, "/dmabuf", 7) == 0)
                return fd;
        }
    }
    if (h->numFds > 1 && h->data[1] >= 0)
        return h->data[1];
    return h->data[0];
}

struct session {
    volatile int running;
    volatile int connected;
    volatile int present_running;
    volatile unsigned long frames;
    volatile unsigned long stale_drops;
    /* 认槽失败计数：只用来限流日志。60 行/秒会把 logcat 冲干净，
     * 反而把真正有用的行（池子表、首帧）挤掉。 */
    unsigned long long unknown_slots;
    unsigned long long select_misses;
    ANativeWindow *window;
    /* 远程呈现目标（MediaCodec 的 input Surface）。非空时呈现线程改用它，
     * 本地 SurfaceView 暂停：guest 一次只渲染到一个环里，换目标必须重连。 */
    ANativeWindow *remote_window;
    volatile int remote_active;
    /* Authoritative selection from the guest kbase probe. When this is set,
     * the local SurfaceView also uses the host-owned linear AHB ring instead
     * of handing SurfaceView buffers straight to the guest. */
    volatile int newgen_host_present;
    /* Settings desktopFps: 0 means unbounded, matching the legacy WD setting. */
    volatile int local_target_fps;
    /* SurfaceView geometry; distinct from the desktop ring size in settings. */
    uint32_t window_w;
    uint32_t window_h;
    /* Presentation viewport in Surface coordinates (Anland/WD 正规分辨率：
     * guest 缓冲保持设置分辨率，只在 Surface 的这个矩形里按比例显示，
     * 其余区域填黑 = 等比居中留边）。0 宽高表示铺满 Surface。 */
    int viewport_left;
    int viewport_top;
    int viewport_width;
    int viewport_height;
    /* 环是会话级单例：只有一份，尺寸变了才重建。
     * 现场（2026-12-06 18:46）：CmaFree=0，CmaTotal=564MB，而一个
     * 2560x1596 的环是 4 块 x 16.3MB ≈ 65MB；同时活过 7 个呈现线程
     * 就等于 457MB 的 CMA —— 之后 AHardwareBuffer_allocate 全部失败，
     * frames 恒为 0，画面永久定格。高负载（全屏大窗口）只是让每一份环
     * 更大、耗尽得更快而已。 */
    uint32_t remote_ring_w;
    uint32_t remote_ring_h;
    daemon_ctx *daemon;
    display_ctx *consumer;

    ANativeWindowBuffer *anbs[MAX_COLLECT_BUFS];
    int raw_fds[MAX_COLLECT_BUFS];
    /* 同一个 dmabuf 在不同时刻可能拿到不同的 fd 号（dup / 重新包装），所以按
     * 设备+inode 认块，不按 fd 号认。MediaCodec 的 input Surface 就是这种情况：
     * fd 号对不上，但底层还是我们交出去的那几块内存。 */
    dev_t raw_dev[MAX_COLLECT_BUFS];
    ino_t raw_ino[MAX_COLLECT_BUFS];
    int fds[MAX_COLLECT_BUFS];
    struct buf_info infos[MAX_COLLECT_BUFS];
    int buf_count;
    struct anw_api anw;

    /* ---- 远程呈现：宿主自有的线性 AHardwareBuffer 环 + EGL blit ----
     * 这块和上面的本地环互不影响：本地环来自 SurfaceView 的 BufferQueue，
     * 远程环我们自己分配。两者不会同时被 guest 使用。 */
    AHardwareBuffer *remote_ahb[MAX_COLLECT_BUFS];
    int remote_ahb_count;
    EGLDisplay egl_dpy;
    EGLSurface egl_surf;
    EGLContext egl_ctx;
    EGLConfig  egl_cfg;
    EGLImageKHR egl_img[MAX_COLLECT_BUFS];
    GLuint egl_tex;
    GLuint egl_prog;
    int gl_es3;
    GLint  egl_a_pos;
    GLint  egl_a_uv;
    /* 当前呈现线程的目标：1=编码器 Surface，0=本地 SurfaceView。 */
    volatile int present_encoder;
    PFNGLEGLIMAGETARGETTEXTURE2DOESPROC gl_image_target;
    PFNEGLPRESENTATIONTIMEANDROIDPROC egl_present_time;

    uint32_t width, height, refresh;
    char socket_path[512];

    pthread_t daemon_thread;
    pthread_t present_thread;
    pthread_t event_thread;
    pthread_t audio_thread;
    int daemon_thread_up;
    int present_thread_up;
    int event_thread_up;
    int audio_thread_up;
    volatile int audio_running;
    volatile int event_running;
    jlong session_id;

    /* Per-session mutable state. Previously these were process globals, which
     * made two Mutter sessions steal each other's generation, input queue,
     * clipboard callback and fps gate. */
    unsigned long present_gen;
    int present_alive;
    int present_spawned;
    int target_fps;
    struct InputEvent *inq;
    int inq_cap;
    pthread_mutex_t inq_lock;
    pthread_cond_t inq_cond;
    int inq_started;
    int inq_head;
    int inq_tail;
    int inq_count;
    unsigned inq_dropped, inq_sent, inq_failed, inq_noconsumer, inq_fallback;
    jobject clip_target;
    jmethodID clip_set;
    pthread_mutex_t clip_lock;
};

#define MAX_SESSIONS 8
static struct session g_sessions[MAX_SESSIONS];
static pthread_mutex_t g_lock = PTHREAD_MUTEX_INITIALIZER;
/* Serializes present-thread stop/start without holding g_lock across join. */
static pthread_mutex_t present_ctl_lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_mutex_t g_sessions_lock = PTHREAD_MUTEX_INITIALIZER;
static volatile unsigned long g_session_seq;

/* 每个 socket 是一条独立的 WD 会话：桌面固定 display.sock，独立应用按任务
 * 使用 display-<task>.sock。旧单会话接口（session_id=0）仍指向桌面会话，
 * 保证完整桌面链路与历史 JNI 调用不受影响。 */
static struct session *session_by_id_locked(jlong session_id)
{
    if (session_id <= 0)
        return &g_sessions[0];
    for (int i = 0; i < MAX_SESSIONS; i++) {
        if (g_sessions[i].running && g_sessions[i].session_id == session_id)
            return &g_sessions[i];
    }
    return NULL;
}

static struct session *session_for_socket_locked(const char *socket_path)
{
    if (!socket_path || !socket_path[0])
        return NULL;
    for (int i = 0; i < MAX_SESSIONS; i++) {
        if (g_sessions[i].running && g_sessions[i].socket_path[0] &&
            strcmp(g_sessions[i].socket_path, socket_path) == 0)
            return &g_sessions[i];
    }
    return NULL;
}

static struct session *session_get(jlong session_id)
{
    struct session *s;
    pthread_mutex_lock(&g_sessions_lock);
    s = session_by_id_locked(session_id);
    pthread_mutex_unlock(&g_sessions_lock);
    return s;
}

static struct session *session_alloc_for_id_locked(jlong session_id)
{
    if (session_id <= 0)
        return &g_sessions[0];
    struct session *existing = session_by_id_locked(session_id);
    if (existing)
        return existing;
    for (int i = 1; i < MAX_SESSIONS; i++) {
        if (!g_sessions[i].running && !g_sessions[i].daemon && !g_sessions[i].present_thread_up)
            return &g_sessions[i];
    }
    return NULL;
}

/* 剪贴板：桌面(producer) → 安卓。目标对象由 Java 侧注册，
 * 方法名与上游 anland-termux Clipboard.java 完全一致。 */
static JavaVM *g_jvm;

void handle_resource_request(struct display_ctx *ctx, struct OutputEvent *event);

static void start_event_thread_locked(struct session *s);
static void stop_event_thread(struct session *s);
static int start_present_thread_locked(struct session *s);
static void stop_present_thread(struct session *s);

static void *daemon_main(void *arg)
{
    daemon_run((daemon_ctx *) arg);
    return NULL;
}

static void cleanup_dmabufs(struct session *s)
{
    for (int i = 0; i < s->buf_count; i++) {
        if (s->fds[i] >= 0) {
            close(s->fds[i]);
            s->fds[i] = -1;
        }
        s->anbs[i] = NULL;
        s->raw_fds[i] = -1;
        s->raw_dev[i] = 0;
        s->raw_ino[i] = 0;
    }
    s->buf_count = 0;
}


/* ---- 编码器（零拷贝）池子 ---------------------------------------------------
 *
 * MediaCodec 的 input Surface 不是我们的队列，池子归 codec 管，而且**会重建**：
 * 它收到第一帧（或我们改了 geometry / bufferCount）之后就换一批 graphic block，
 * 之前摸到的 dma-buf fd 全部作废。原来的实现在枚举完立刻把 fd 交给 guest，
 * 结果 guest 画进死内存、我们从 codec 队列里 dequeue 出来的块一个都认不出来：
 *   dequeued an unknown slot (… 8 slots known) ×60/s，frames 永远是 3。
 *
 * 现在分两步：先把几帧"预热帧"喂进去让池子定下来，等一下，再枚举。
 * 枚举用"绕回起点"判断池子大小，而不是猜一个固定值。
 */

static int buffer_identity(ANativeWindowBuffer *anb, int *out_fd,
                           dev_t *out_dev, ino_t *out_ino)
{
    int raw_fd = pick_pixel_fd(anb->handle);
    if (raw_fd < 0)
        return -1;
    *out_fd = raw_fd;
    struct stat st;
    if (fstat(raw_fd, &st) == 0) {
        *out_dev = st.st_dev;
        *out_ino = st.st_ino;
    } else {
        *out_dev = 0;
        *out_ino = 0;
    }
    return 0;
}

/* Encoder Surface 的 queueBuffer 会直接把槽交给 MediaCodec。探测帧若全部
 * 使用 timestamp=0，vendor 编码器可能不消费，16 个槽被 acquire 后永远不归还。
 * 每次给一个严格递增的单调时间戳，让它按正常视频帧处理并释放槽。 */
static void queue_encoder_frame(ANativeWindow *win, ANativeWindowBuffer *anb)
{
    static int64_t next_timestamp_ns;
    int64_t now = monotonic_ns();
    if (next_timestamp_ns <= now)
        next_timestamp_ns = now + 1;
    else
        next_timestamp_ns++;
    pfn_set_buffers_timestamp stamp = load_timestamp_fn();
    if (stamp)
        stamp(win, next_timestamp_ns);
}

/* 喂 4 帧垃圾进去，逼 C2 把池子建好并稳定下来。这些帧本来就要被丢掉：
 * 编码链没有订阅者时会自己丢输入帧。 */
static void warm_encoder_pool(struct session *s, ANativeWindow *win)
{
    int fed = 0;
    for (int i = 0; i < 4; i++) {
        ANativeWindowBuffer *anb = NULL;
        int fence = -1;
        if (s->anw.dequeueBuffer(win, &anb, &fence) != 0 || !anb) {
            if (fence >= 0) close(fence);
            break;
        }
        if (fence >= 0) close(fence);
        queue_encoder_frame(win, anb);
        s->anw.queueBuffer(win, anb, -1);
        fed++;
    }
    LOGI("编码器池子预热：喂了 %d 帧，等它稳定", fed);
    usleep(300 * 1000);
}

static int collect_encoder_dmabufs(struct session *s, ANativeWindow *win)
{
    int found = 0;
    int64_t last_progress_ns = monotonic_ns();
    for (int attempt = 0; attempt < MAX_COLLECT_BUFS * 3 && found < MAX_COLLECT_BUFS; attempt++) {
        ANativeWindowBuffer *anb = NULL;
        int fence = -1;
        if (s->anw.dequeueBuffer(win, &anb, &fence) != 0 || !anb) {
            LOGE("编码器池子 dequeue 失败（第 %d 次）", attempt);
            if (fence >= 0) close(fence);
            break;
        }
        if (fence >= 0) close(fence);

        int raw_fd = -1;
        dev_t dev = 0;
        ino_t ino = 0;
        if (buffer_identity(anb, &raw_fd, &dev, &ino) != 0) {
            LOGE("编码器 buffer 上没有可用 fd（第 %d 次）", attempt);
            s->anw.cancelBuffer(win, anb, -1);
            continue;
        }

        /* 绕回起点 = 整个池子走完了一遍。按 (dev,ino) 判重，codec 会重新包装
         * handle 换 fd 号，按 fd 号判重会一直以为有新块。 */
        bool seen = false;
        for (int i = 0; i < found; i++) {
            if (s->raw_dev[i] == dev && s->raw_ino[i] == ino) {
                seen = true;
                break;
            }
        }
        /* Encoder Surface 必须 queueBuffer 才能让池子轮转到下一个槽。
         * 每个探测帧都带递增时间戳，编码器消费后会归还槽；遇到已经见过的
         * 槽不能提前退出——它可能只是最先被归还的那一块，后面仍有新槽。 */
        queue_encoder_frame(win, anb);
        s->anw.queueBuffer(win, anb, -1);
        if (seen) {
            /* Snapdragon's codec pool grows lazily; a short run of already-seen
             * slots does not prove the pool is complete. Stop only after the
             * expected 17 slots are known, or after 4 s without any new slot. */
            if (found >= ENCODER_EXPECTED_BUFS ||
                monotonic_ns() - last_progress_ns > 4LL * 1000LL * 1000LL * 1000LL)
                break;
            continue;
        }

        int dup_fd = dup(raw_fd);
        if (dup_fd < 0) {
            LOGE("编码器 dma-buf dup 失败：%s", strerror(errno));
            continue;
        }
        s->anbs[found] = anb;
        s->raw_fds[found] = raw_fd;
        s->raw_dev[found] = dev;
        s->raw_ino[found] = ino;
        s->fds[found] = dup_fd;
        s->infos[found].stride = (uint32_t)anb->stride * 4u;
        s->infos[found].width = (uint32_t)anb->width;
        s->infos[found].height = (uint32_t)anb->height;
        s->infos[found].format = PIXEL_FORMAT_ABGR8888;
        s->infos[found].modifier = 0;
        s->infos[found].offset = 0;
        LOGI("  编码器 buf[%d] raw_fd=%d dev=%llu ino=%llu %dx%d stride=%d fmt=%d usage=0x%llx",
             found, raw_fd, (unsigned long long)dev, (unsigned long long)ino,
             anb->width, anb->height, anb->stride, anb->format,
             (unsigned long long)anb->usage);
        found++;
        last_progress_ns = monotonic_ns();
        if (found >= ENCODER_EXPECTED_BUFS)
            break;
    }
    if (found < 1) {
        s->buf_count = 0;
        return -1;
    }
    s->buf_count = found;
    LOGI("编码器池子枚举完成：%d 块", found);
    if (found >= MAX_COLLECT_BUFS) {
        /* 收满了说明可能还有多出来的块，再探一次：探到不认识的块就把它退回队列
         * 并记一行，下一轮直接知道池子比协议上限大。 */
        ANativeWindowBuffer *anb = NULL;
        int fence = -1;
        if (s->anw.dequeueBuffer(win, &anb, &fence) == 0 && anb) {
            if (fence >= 0) close(fence);
            int fd = -1;
            dev_t dev = 0;
            ino_t ino = 0;
            bool known = false;
            if (buffer_identity(anb, &fd, &dev, &ino) == 0) {
                for (int i = 0; i < found; i++)
                    if (s->raw_ino[i] == ino && s->raw_dev[i] == dev) known = true;
            }
            LOGW("池子探针：%s（fd=%d dev=%llu ino=%llu，已收 %d 块）",
                 known ? "绕回已知块，池子就是这么大" : "还有额外块，池子比协议上限大",
                 fd, (unsigned long long)dev, (unsigned long long)ino, found);
            queue_encoder_frame(win, anb);
            s->anw.queueBuffer(win, anb, -1);
        }
    }
    return 0;
}

/* 认槽失败只打一次全表：一次就够定位，重复打会把 logcat 冲掉。 */
static void dump_slot_table(struct session *s, int dequeued_fd, dev_t dev, ino_t ino)
{
    LOGE("认槽失败全表（%d 个已知，dequeue fd=%d dev=%llu ino=%llu）：",
         s->buf_count, dequeued_fd, (unsigned long long)dev, (unsigned long long)ino);
    for (int i = 0; i < s->buf_count; i++) {
        LOGE("  [%d] fd=%d dev=%llu ino=%llu anb=%p",
             i, s->raw_fds[i], (unsigned long long)s->raw_dev[i],
             (unsigned long long)s->raw_ino[i], (void *)s->anbs[i]);
    }
}

static int collect_dmabufs(struct session *s, ANativeWindow *win)
{
    int target = s->buf_count;
    int found = 0;

    LOGI("collecting %d dma-bufs via SurfaceView dequeue/queue", target);
    for (int attempt = 0; attempt < target * 4 && found < target; attempt++) {
        ANativeWindowBuffer *anb = NULL;
        int fence = -1;
        if (s->anw.dequeueBuffer(win, &anb, &fence) != 0 || !anb) {
            LOGE("dequeueBuffer failed on attempt %d", attempt);
            if (fence >= 0)
                close(fence);
            break;
        }
        if (fence >= 0)
            close(fence); /* enumeration only */

        if (!anb->handle || anb->handle->numFds < 1) {
            LOGE("dequeued buffer has no dma-buf handle on attempt %d", attempt);
            s->anw.cancelBuffer(win, anb, -1);
            continue;
        }

        int raw_fd = pick_pixel_fd(anb->handle);
        if (raw_fd < 0) {
            LOGE("dequeued buffer has no usable fd on attempt %d", attempt);
            s->anw.cancelBuffer(win, anb, -1);
            continue;
        }
        int width = anb->width;
        int height = anb->height;
        int stride = anb->stride;

        /* ANativeWindowBuffer wrappers are recycled by BLASTBufferQueue, while
         * the underlying dma-buf fd identifies the actual slot. Pointer identity
         * here caused only one slot to be delivered to the guest and black
         * frames for every other dequeued wrapper. */
        bool duplicate = false;
        for (int i = 0; i < found; i++) {
            if (s->raw_fds[i] == raw_fd) {
                duplicate = true;
                break;
            }
        }

        /* Return it to the queue so dequeue rotates to the next slot. */
        s->anw.queueBuffer(win, anb, -1);
        if (duplicate)
            continue;

        int dup_fd = dup(raw_fd);
        if (dup_fd < 0) {
            LOGE("dup dma-buf failed: %s", strerror(errno));
            continue;
        }

        s->anbs[found] = anb;
        s->raw_fds[found] = raw_fd;
        struct stat stbuf;
        if (fstat(raw_fd, &stbuf) == 0) {
            s->raw_dev[found] = stbuf.st_dev;
            s->raw_ino[found] = stbuf.st_ino;
        } else {
            s->raw_dev[found] = 0;
            s->raw_ino[found] = 0;
        }
        s->fds[found] = dup_fd;
        s->infos[found].stride = (uint32_t)stride * 4u;
        s->infos[found].width = (uint32_t)width;
        s->infos[found].height = (uint32_t)height;
        s->infos[found].format = PIXEL_FORMAT_ABGR8888;
        s->infos[found].modifier = 0;
        s->infos[found].offset = 0;
        LOGI("  buf[%d] anb=%p raw_fd=%d dup=%d %dx%d stride=%d px=%d B anb_format=%d",
             found, (void *)anb, raw_fd, dup_fd, width, height, stride, stride * 4,
             anb->format);
        found++;
    }

    if (found < target) {
        LOGE("only collected %d/%d dma-bufs", found, target);
        s->buf_count = found;
        cleanup_dmabufs(s);
        return -1;
    }
    s->buf_count = found;
    LOGI("collected %d SurfaceView dma-bufs", found);
    return 0;
}

/* ---- 音频：guest 桌面声音 → 安卓扬声器 --------------------------------
 *
 * 协议（common/protocol.h）：consumer 在 hello 里随 fd 交出一条 SEQPACKET
 * socketpair，每条消息是 8 字节 audio_msg 头 + payload。consumer 先发一条
 * AUDIO_MSG_FORMAT 说明设备实际的采样率/声道，producer 之后持续推
 * AUDIO_MSG_PCM（S16LE 交织，立体声是 L,R）。
 *
 * 这里收到 PCM 直接写进本进程的 AAudio 流：不落文件、不经过宿主侧的
 * PulseAudio/PipeWire 服务。guest 里的 PipeWire 仍然负责混音，宿主只做
 * 「把 buffer 交给 Android 音频设备」这一件事。
 *
 * 为什么必须做在应用进程里：AAudio 用的是应用自己的音频焦点与音量通道，
 * 换成 guest 里的某个 relay 进程再转一道，会多一次拷贝，还要额外的唤醒延迟。
 */
#define AUDIO_RX_MAX          (64 * 1024)
#define AUDIO_WRITE_TIMEOUT_NS (100LL * 1000 * 1000)
/* 连续静音多久就停流；2 s 够长，不会在语音停顿处反复起停。 */
#define AUDIO_IDLE_STOP_MS     2000

struct audio_format_msg {
    struct audio_msg    hdr;
    struct audio_format fmt;
} __attribute__((packed));

static int audio_send_format(int fd, uint32_t rate, uint32_t channels, uint32_t quantum)
{
    struct audio_format_msg msg;

    memset(&msg, 0, sizeof msg);
    msg.hdr.type = AUDIO_MSG_FORMAT;
    msg.hdr.size = sizeof msg.fmt;
    msg.fmt.rate = rate;
    msg.fmt.channels = channels;
    msg.fmt.format = AUDIO_FORMAT_S16LE;
    msg.fmt.role = AUDIO_ROLE_PLAYBACK;
    msg.fmt.quantum = quantum;

    ssize_t n = send(fd, &msg, sizeof msg, MSG_DONTWAIT | MSG_NOSIGNAL);
    if (n != (ssize_t) sizeof msg) {
        LOGW("audio: 发送 AUDIO_MSG_FORMAT 失败 n=%zd errno=%d", n, errno);
        return -1;
    }
    return 0;
}

/* 打开输出流。
 *
 * 先试 EXCLUSIVE/MMAP：能开出来时 buffer 直接对着 HAL 的环形缓冲，burst 从
 * 2052 帧掉到一两百帧，端到端延迟少一大截。MTK 上 MMAP 不一定给，开不出来
 * 就退回 SHARED——那里 burst 由 HAL 定死（这颗是 2052 = 42.75 ms），只能靠
 * 「少报 quantum、少攒帧」把延迟往下压。
 */
static AAudioStream *audio_open_stream_mode(uint32_t *rate_out, uint32_t *ch_out,
                                            uint32_t *quantum_out,
                                            aaudio_sharing_mode_t mode)
{
    AAudioStreamBuilder *builder = NULL;
    AAudioStream *stream = NULL;

    if (AAudio_createStreamBuilder(&builder) != AAUDIO_OK || !builder)
        return NULL;

    AAudioStreamBuilder_setDirection(builder, AAUDIO_DIRECTION_OUTPUT);
    AAudioStreamBuilder_setSharingMode(builder, mode);
    AAudioStreamBuilder_setPerformanceMode(builder, AAUDIO_PERFORMANCE_MODE_LOW_LATENCY);
    AAudioStreamBuilder_setFormat(builder, AAUDIO_FORMAT_PCM_I16);
    AAudioStreamBuilder_setChannelCount(builder, 2);
    AAudioStreamBuilder_setSampleRate(builder, 48000);
    AAudioStreamBuilder_setUsage(builder, AAUDIO_USAGE_MEDIA);
    AAudioStreamBuilder_setContentType(builder, AAUDIO_CONTENT_TYPE_MUSIC);

    if (AAudioStreamBuilder_openStream(builder, &stream) != AAUDIO_OK)
        stream = NULL;
    AAudioStreamBuilder_delete(builder);
    if (!stream)
        return NULL;

    if (AAudioStream_requestStart(stream) != AAUDIO_OK) {
        AAudioStream_close(stream);
        return NULL;
    }

    int32_t rate = AAudioStream_getSampleRate(stream);
    int32_t ch = AAudioStream_getChannelCount(stream);
    int32_t burst = AAudioStream_getFramesPerBurst(stream);
    if (rate > 0)
        *rate_out = (uint32_t) rate;
    if (ch > 0)
        *ch_out = (uint32_t) ch;
    *quantum_out = burst > 0 ? (uint32_t) burst : 0;

    /* SHARED 下默认容量常常是 4~6 个 burst（170~260 ms），压到 1.25 个 burst；
     * 真能更小的设备（MMAP）也照样跟着 burst 走。 */
    if (burst > 0) {
        /* 最小可用容量就是 1 个 burst。再小 HAL 会给它自己的下限，
         * 实测 depth 不再下降（见 evidence 386）。 */
        int32_t want = burst;
        int32_t got = AAudioStream_setBufferSizeInFrames(stream, want);
        LOGI("audio: %s 流，buffer %d -> %d 帧（burst=%d）",
             mode == AAUDIO_SHARING_MODE_EXCLUSIVE ? "EXCLUSIVE" : "SHARED",
             want, got, burst);
    }
    return stream;
}

static AAudioStream *audio_open_stream(uint32_t *rate_out, uint32_t *ch_out,
                                       uint32_t *quantum_out)
{
    AAudioStream *stream = audio_open_stream_mode(rate_out, ch_out, quantum_out,
                                                  AAUDIO_SHARING_MODE_EXCLUSIVE);
    if (stream)
        return stream;
    return audio_open_stream_mode(rate_out, ch_out, quantum_out,
                                  AAUDIO_SHARING_MODE_SHARED);
}

#define AUDIO_CAP_FRAMES   480
#define AUDIO_CAP_TIMEOUT_NS (20LL * 1000 * 1000)

struct audio_capture_args {
    int fd;
    volatile int *running;
};

static void *audio_capture_main(void *arg)
{
    struct audio_capture_args *ca = arg;
    AAudioStreamBuilder *builder = NULL;
    AAudioStream *stream = NULL;
    static int16_t samples[AUDIO_CAP_FRAMES];

    pthread_setname_np(pthread_self(), "HuskWDMic");

    if (AAudio_createStreamBuilder(&builder) != AAUDIO_OK || !builder)
        return NULL;
    AAudioStreamBuilder_setDirection(builder, AAUDIO_DIRECTION_INPUT);
    AAudioStreamBuilder_setSharingMode(builder, AAUDIO_SHARING_MODE_SHARED);
    AAudioStreamBuilder_setPerformanceMode(builder, AAUDIO_PERFORMANCE_MODE_LOW_LATENCY);
    AAudioStreamBuilder_setFormat(builder, AAUDIO_FORMAT_PCM_I16);
    AAudioStreamBuilder_setChannelCount(builder, 1);
    AAudioStreamBuilder_setSampleRate(builder, 48000);
    AAudioStreamBuilder_setInputPreset(builder, AAUDIO_INPUT_PRESET_VOICE_RECOGNITION);

    if (AAudioStreamBuilder_openStream(builder, &stream) != AAUDIO_OK)
        stream = NULL;
    AAudioStreamBuilder_delete(builder);
    if (!stream) {
        /* 拿不到麦克风（权限/被占用）不是致命错误：桌面播放照旧，只是
         * guest 里的录音设备拿到静音。 */
        LOGW("audio: 麦克风流打不开，音频输入暂缺");
        return NULL;
    }
    if (AAudioStream_requestStart(stream) != AAUDIO_OK) {
        AAudioStream_close(stream);
        LOGW("audio: 麦克风流启动失败");
        return NULL;
    }

    int32_t rate = AAudioStream_getSampleRate(stream);
    int32_t ch = AAudioStream_getChannelCount(stream);
    uint32_t quantum = (uint32_t) AAudioStream_getFramesPerBurst(stream);
    if (rate <= 0) rate = 48000;
    if (ch <= 0) ch = 1;
    /* quantum 传 0：不参与图调度。
     *
     * 播放侧按 AAudio 的 burst（≈2052 帧）报 latency，图就跑在 43 ms 的
     * quantum 上。麦克风如果也把自己的 burst（几百帧）报上去，整个图会被压到
     * 2.7 ms —— 桌面在渲染、guest 又是 zink→PanVK，根本给不出这个节拍，
     * 实测 anland-speaker 的 ERR 以每秒 10 次的速度涨。麦克风只需要「有数据
     * 就填进环形缓冲」，不决定图的节拍。 */
    audio_send_format(ca->fd, (uint32_t) rate, (uint32_t) ch, 0);
    LOGI("audio: 麦克风已接入，设备 %d Hz / %d ch（不参与图调度）", rate, ch);

    const uint32_t bytes_per_frame = (uint32_t) sizeof(int16_t) * (uint32_t) ch;

    while (*ca->running) {
        aaudio_result_t got = AAudioStream_read(stream, samples, AUDIO_CAP_FRAMES,
                                                AUDIO_CAP_TIMEOUT_NS);
        if (got <= 0)
            continue;

        struct audio_msg hdr = {
            .type = AUDIO_MSG_PCM,
            .size = (uint32_t) got * bytes_per_frame,
        };
        struct iovec iov[2] = {
            { .iov_base = &hdr, .iov_len = sizeof hdr },
            { .iov_base = samples, .iov_len = hdr.size },
        };
        struct msghdr msg = { .msg_iov = iov, .msg_iovlen = 2 };
        if (sendmsg(ca->fd, &msg, MSG_DONTWAIT | MSG_NOSIGNAL) < 0 &&
            errno != EAGAIN && errno != EWOULDBLOCK && errno != EINTR)
            break;
    }

    AAudioStream_requestStop(stream);
    AAudioStream_close(stream);
    return NULL;
}

/* 全零判定：producer 把 sink 设成 always-process，没声音时也在推静音帧。
 * 一直往 AAudio 写静音会让系统认为「正在播放」——一直占着音频焦点、挡深睡。
 * 所以检测到连续静音就把流停掉，真有声音再起。 */
static int audio_is_silent(const uint8_t *p, size_t n)
{
    const uint64_t *w = (const uint64_t *) p;
    size_t whole = n / sizeof(uint64_t);

    for (size_t i = 0; i < whole; i++)
        if (w[i] != 0)
            return 0;
    for (size_t i = whole * sizeof(uint64_t); i < n; i++)
        if (p[i] != 0)
            return 0;
    return 1;
}

static void *audio_main(void *arg)
{
    struct session *s = arg;
    static uint8_t rx[AUDIO_RX_MAX];

    pthread_setname_np(pthread_self(), "HuskWDAudio");

    while (s->running && s->audio_running) {
        int shared_fd = -1;

        /* consumer 归 present 线程所有；只在这里读一次 fd 再 dup，避免和
         * fallback 重建抢同一个描述符。 */
        pthread_mutex_lock(&g_lock);
        if (s->consumer)
            shared_fd = get_audio_fd(s->consumer);
        pthread_mutex_unlock(&g_lock);

        if (shared_fd >= 0)
            shared_fd = dup(shared_fd);
        if (shared_fd < 0) {
            /* 诊断：区分「会话没有音频通道」和「通道在但没数据」。 */
            static int waited;
            if (++waited % 25 == 0)
                LOGI("audio: 会话没有可用音频 fd（已等 %d 次），consumer=%p",
                     waited, (void *) s->consumer);
            usleep(200 * 1000);
            continue;
        }

        uint32_t rate = 48000, channels = 2, quantum = 0;
        AAudioStream *stream = audio_open_stream(&rate, &channels, &quantum);
        if (!stream) {
            LOGW("audio: AAudio 流打不开，稍后重试");
            close(shared_fd);
            usleep(500 * 1000);
            continue;
        }

        /* 报给 producer 的 quantum 决定「guest 侧 PipeWire 一帧攒多久」。
         * 直接用 AAudio 的 burst（MTK 上是 2052 = 43 ms）会让声音在 guest 里
         * 就先垫 43 ms；按 1024 帧（21 ms）报，图仍跑得动（对照：报 128 帧
         * 时 anland-speaker 的 ERR 每秒涨 10 次）。 */
        /* 1024 帧 = 21.3 ms。实测边界：
         *   128 帧（2.7 ms）→ anland-speaker 的 ERR 每秒涨 10 次，桌面渲染
         *     跟不上这个节拍；
         *   512 帧（10.7 ms）→ ERR 约每 7 秒 1 次（仍会有小爆音）；
         *   1024 帧 → 30 s 连续播放 ERR 恒为 0。
         * 桌面是 60 fps（16.7 ms 一帧），图跑到 21 ms 才稳。 */
        uint32_t report_quantum = 1024;
        audio_send_format(shared_fd, rate, channels, report_quantum);
        LOGI("audio: 已接管会话音频，设备 %u Hz / %u ch / burst %u（报 quantum %u）",
             rate, channels, quantum, report_quantum);

        volatile int mic_running = 1;
        struct audio_capture_args ca = { .fd = shared_fd, .running = &mic_running };
        pthread_t mic_thread;
        int mic_thread_up = 0;
        if (pthread_create(&mic_thread, NULL, audio_capture_main, &ca) == 0)
            mic_thread_up = 1;

        const uint32_t bytes_per_frame = (uint32_t) sizeof(int16_t) * channels;
        unsigned long long total_bytes = 0;
        unsigned long datagrams = 0;
        int stream_started = 1;
        int silent_ms = 0;

        while (s->running && s->audio_running) {
            struct pollfd pfd = { .fd = shared_fd, .events = POLLIN };
            int pr = poll(&pfd, 1, 200);
            if (pr < 0 && errno == EINTR)
                continue;
            if (pr <= 0)
                continue;                       /* 超时：回去看会话是否还在 */
            if (!(pfd.revents & POLLIN))
                break;                          /* HUP/ERR：producer 断链 */

            ssize_t n = recv(shared_fd, rx, sizeof rx, 0);
            if (n <= 0) {
                if (n < 0 && errno == EINTR)
                    continue;
                break;
            }
            if ((size_t) n < sizeof(struct audio_msg))
                continue;

            struct audio_msg hdr;
            memcpy(&hdr, rx, sizeof hdr);
            if (hdr.type != AUDIO_MSG_PCM)
                continue;                       /* FORMAT 是本端发的，不会回流 */

            size_t avail = (size_t) n - sizeof hdr;
            size_t bytes = hdr.size < avail ? hdr.size : avail;
            bytes -= bytes % bytes_per_frame;
            const uint8_t *p = rx + sizeof hdr;

            if (bytes && audio_is_silent(p, bytes)) {
                static unsigned long silent_n;
                if (++silent_n % 300 == 0)
                    LOGI("audio: 静音帧 %lu（累计 %d ms）", silent_n, silent_ms);
                silent_ms += (int) ((bytes / bytes_per_frame) * 1000ull / rate);
                if (stream_started && silent_ms > AUDIO_IDLE_STOP_MS) {
                    AAudioStream_requestStop(stream);
                    stream_started = 0;
                    LOGI("audio: 静音 %d ms，暂停 AAudio 流（不占音频焦点）", silent_ms);
                }
                continue;
            }
            if (bytes) {
                silent_ms = 0;
                if (!stream_started) {
                    if (AAudioStream_requestStart(stream) == AAUDIO_OK) {
                        stream_started = 1;
                        LOGI("audio: 有声音了，恢复 AAudio 流");
                    }
                }
            }

            /* 一次 write 可能只吃下一部分；剩下的继续喂，绝不丢帧中段，
             * 否则左右声道会错位成噪音。 */
            while (bytes > 0 && s->running && s->audio_running) {
                int32_t frames = (int32_t) (bytes / bytes_per_frame);
                aaudio_result_t wrote = AAudioStream_write(stream, p, frames,
                                                           AUDIO_WRITE_TIMEOUT_NS);
                if (wrote <= 0) {
                    LOGW("audio: AAudioStream_write 失败 %d", (int) wrote);
                    break;
                }
                p += (size_t) wrote * bytes_per_frame;
                bytes -= (size_t) wrote * bytes_per_frame;
            }

            /* 心跳：每 100 个数据报（约 4 秒）报一次吞吐，和 pw-top 的
             * R 状态对照，就能确认「producer 在推」和「宿主在写 AAudio」
             * 这两件事同时成立，而不是只有一边。 */
            total_bytes += (unsigned long long) (hdr.size < avail ? hdr.size : avail);
            if (++datagrams % 100 == 0) {
                LOGI("audio: %u 个数据报 / %.1f MB 已写入 AAudio",
                     (unsigned) datagrams, (double) total_bytes / (1024.0 * 1024.0));

                /* 端到端音频延迟 = 已写帧数 - 硬件已呈现帧数，可直接当
                 * 「声音落后画面多少毫秒」的上界看。 */
                int64_t pos = 0, ts_ns = 0;
                if (AAudioStream_getTimestamp(stream, CLOCK_MONOTONIC, &pos, &ts_ns) == AAUDIO_OK) {
                    int64_t written = AAudioStream_getFramesWritten(stream);
                    double depth_ms = written > pos
                        ? (double) (written - pos) * 1000.0 / (double) rate : 0.0;
                    LOGI("audio: 缓冲深度 %.1f ms（written=%lld pos=%lld）",
                         depth_ms, (long long) written, (long long) pos);
                }
            }
        }

        mic_running = 0;
        if (mic_thread_up)
            pthread_join(mic_thread, NULL);

        AAudioStream_requestStop(stream);
        AAudioStream_close(stream);
        close(shared_fd);
        usleep(100 * 1000);
    }

    return NULL;
}

static void stop_audio_thread(struct session *s)
{
    if (!s)
        return;
    s->audio_running = 0;
    if (s->audio_thread_up) {
        pthread_join(s->audio_thread, NULL);
        s->audio_thread_up = 0;
    }
}

/* 编码器要单调 PTS：SurfaceView 那边传 -1 无所谓，MediaCodec 收帧必须有时间戳，
 * 否则码率控制和关键帧节奏会乱。两个符号在不同版本上只有一个存在，都试。 */
static pfn_set_buffers_timestamp load_timestamp_fn(void)
{
    static pfn_set_buffers_timestamp fn;
    static int tried;
    if (!tried) {
        tried = 1;
        void *lib = dlopen("libnativewindow.so", RTLD_NOW);
        if (lib) {
            fn = (pfn_set_buffers_timestamp)dlsym(lib, "ANativeWindow_setBuffersTimestamp");
            if (!fn)
                fn = (pfn_set_buffers_timestamp)dlsym(lib, "native_window_set_buffers_timestamp");
        }
        if (!fn) {
            void *liba = dlopen("libandroid.so", RTLD_NOW);
            if (liba)
                fn = (pfn_set_buffers_timestamp)dlsym(liba, "ANativeWindow_setBuffersTimestamp");
        }
        if (!fn)
            LOGW("没有 setBuffersTimestamp；编码器将按 queue 时刻打时间戳");
    }
    return fn;
}

static int64_t monotonic_ns(void)
{
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (int64_t)ts.tv_sec * 1000000000LL + ts.tv_nsec;
}

/* ============================================================================
 * 远程呈现：宿主自有线性 buffer 环 + 一次 EGL blit 进编码器
 *
 * 为什么不能把 MediaCodec 的 input Surface 直接当 guest 的渲染目标（旧做法）：
 * codec 的 buffer 池按 usage = VIDEO_ENCODE|GPU_SAMPLED|GPU_FRAMEBUFFER 分配，
 * gralloc 会给 UBWC/tiled 这类私有布局；而 Anland guest 后端只接受
 * DRM_FORMAT_MOD_LINEAR（mutter 侧 import 时非 0 modifier 直接拒绝）。我们把这些
 * 块按 modifier=0、stride=width*4 声明给 guest，guest 就用线性的行地址去写一块
 * tiled 内存，编码器再按 tiled 去读 —— 结果就是整屏竖条纹彩噪、且几乎不出帧。
 *
 * 上游 husk-wd（host/wd/present.rs）是反过来的：宿主自己 AHardwareBuffer_allocate
 * 一个环，**必须带 CPU_READ_OFTEN|CPU_WRITE_OFTEN**（gralloc 只有在 CPU 可见时才
 * 给线性布局），再把 fd 交给 guest。这里照这个来，多出来的唯一一步是：一帧完成后
 * 用 EGL 把这块线性 buffer blit 进编码器 input Surface（写进去的是 GPU，编码器
 * 内部什么布局都无所谓）。
 * ========================================================================== */

#define REMOTE_RING_BUFS 4

static const char *REMOTE_VS =
    "attribute vec2 a_pos;\n"
    "attribute vec2 a_uv;\n"
    "varying vec2 v_uv;\n"
    "void main() { v_uv = a_uv; gl_Position = vec4(a_pos, 0.0, 1.0); }\n";

static const char *REMOTE_FS =
    "precision mediump float;\n"
    "varying vec2 v_uv;\n"
    "uniform sampler2D u_tex;\n"
    "void main() { gl_FragColor = texture2D(u_tex, v_uv); }\n";

static GLuint compile_shader(GLenum type, const char *src)
{
    GLuint sh = glCreateShader(type);
    glShaderSource(sh, 1, &src, NULL);
    glCompileShader(sh);
    GLint ok = 0;
    glGetShaderiv(sh, GL_COMPILE_STATUS, &ok);
    if (!ok) {
        char log[512];
        GLsizei n = 0;
        glGetShaderInfoLog(sh, sizeof log, &n, log);
        LOGE("远程 blit shader 编译失败: %.*s", (int)n, log);
        glDeleteShader(sh);
        return 0;
    }
    return sh;
}

/* NDK 头里没有 AHardwareBuffer_getNativeHandle（平台 API 有），而协议要的正是
 * 底层 dma-buf fd。用 dlsym 拿，两个库在真机上都导出这个符号。 */
static const native_handle_t *ahb_native_handle(AHardwareBuffer *ahb)
{
    typedef const native_handle_t *(*fn_t)(const AHardwareBuffer *);
    static fn_t fn;
    static int tried;
    if (!tried) {
        tried = 1;
        void *lib = dlopen("libnativewindow.so", RTLD_NOW);
        if (!lib)
            lib = dlopen("libandroid.so", RTLD_NOW);
        if (lib)
            fn = (fn_t)dlsym(lib, "AHardwareBuffer_getNativeHandle");
        if (!fn)
            LOGE("没有 AHardwareBuffer_getNativeHandle，远程环拿不到 fd");
    }
    return fn ? fn(ahb) : NULL;
}

static int ahb_dup_pixel_fd(AHardwareBuffer *ahb)
{
    const native_handle_t *nh = ahb_native_handle(ahb);
    if (!nh) {
        LOGE("AHB native_handle 为空");
        return -1;
    }
    int fd = pick_pixel_fd(nh);
    if (fd < 0) {
        LOGE("AHB native_handle 里没有 dma-buf fd（numFds=%d）", nh->numFds);
        return -1;
    }
    int dup_fd = dup(fd);
    if (dup_fd < 0)
        LOGE("dup 失败: %s", strerror(errno));
    return dup_fd;
}

/* 分配远程环：线性、CPU 可见、GPU 可采样/可渲染。 */
static void remote_ring_destroy(struct session *s);

static int remote_ring_create(struct session *s, uint32_t w, uint32_t h)
{
    AHardwareBuffer_Desc desc;
    memset(&desc, 0, sizeof desc);
    desc.width = w;
    desc.height = h;
    desc.layers = 1;
    desc.format = AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM;
    /* CPU 位是刻意的：没有它就退回 tiled/UBWC，guest 侧按线性画会花屏。 */
    desc.usage = AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE |
                 AHARDWAREBUFFER_USAGE_GPU_FRAMEBUFFER |
                 AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN |
                 AHARDWAREBUFFER_USAGE_CPU_WRITE_OFTEN;

    if (s->remote_ahb_count > 0 && s->remote_ring_w == w && s->remote_ring_h == h) {
        /* 已经有一份同尺寸的环：直接复用，绝不再分配第二份。
         * 这是"多一个线程就多 65MB CMA"的唯一源头。 */
        LOGI("远程环复用 %ux%u（%d 块，不再重复分配）", w, h, s->remote_ahb_count);
        return 0;
    }
    if (s->remote_ahb_count > 0)
        remote_ring_destroy(s);
    s->remote_ahb_count = 0;
    for (int i = 0; i < REMOTE_RING_BUFS; i++) {
        AHardwareBuffer *ahb = NULL;
        if (AHardwareBuffer_allocate(&desc, &ahb) != 0 || !ahb) {
            LOGE("远程环 AHardwareBuffer_allocate 失败（第 %d 块）", i);
            break;
        }
        AHardwareBuffer_Desc got;
        memset(&got, 0, sizeof got);
        AHardwareBuffer_describe(ahb, &got);
        int dup_fd = ahb_dup_pixel_fd(ahb);
        if (dup_fd < 0) {
            LOGE("远程环第 %d 块拿不到 dma-buf fd", i);
            AHardwareBuffer_release(ahb);
            break;
        }
        s->remote_ahb[i] = ahb;
        s->fds[i] = dup_fd;
        s->infos[i].stride = (uint32_t)got.stride * 4u;
        s->infos[i].width = (uint32_t)got.width;
        s->infos[i].height = (uint32_t)got.height;
        s->infos[i].format = PIXEL_FORMAT_ABGR8888;
        s->infos[i].modifier = 0;
        s->infos[i].offset = 0;
        if (i == 0)
            LOGI("远程环：%ux%u stride=%u 字节（AHB 线性，CPU 可见）",
                 got.width, got.height, s->infos[i].stride);
        s->remote_ahb_count++;
    }
    if (s->remote_ahb_count < 2) {
        LOGE("远程环只分配到 %d 块，放弃远程呈现", s->remote_ahb_count);
        return -1;
    }
    s->remote_ring_w = w;
    s->remote_ring_h = h;
    return 0;
}

static void remote_ring_destroy(struct session *s)
{
    s->remote_ring_w = 0;
    s->remote_ring_h = 0;
    if (s->egl_dpy != EGL_NO_DISPLAY && s->egl_surf != EGL_NO_SURFACE)
        eglMakeCurrent(s->egl_dpy, s->egl_surf, s->egl_surf, s->egl_ctx);
    for (int i = 0; i < MAX_COLLECT_BUFS; i++) {
        if (s->egl_img[i] && s->egl_dpy != EGL_NO_DISPLAY)
            eglDestroyImageKHR(s->egl_dpy, s->egl_img[i]);
        s->egl_img[i] = EGL_NO_IMAGE_KHR;
    }
    if (s->egl_dpy != EGL_NO_DISPLAY) {
        eglMakeCurrent(s->egl_dpy, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
        if (s->egl_tex)
            glDeleteTextures(1, &s->egl_tex);
        if (s->egl_prog)
            glDeleteProgram(s->egl_prog);
        if (s->egl_surf != EGL_NO_SURFACE)
            eglDestroySurface(s->egl_dpy, s->egl_surf);
        if (s->egl_ctx != EGL_NO_CONTEXT)
            eglDestroyContext(s->egl_dpy, s->egl_ctx);
        eglTerminate(s->egl_dpy);
        s->egl_dpy = EGL_NO_DISPLAY;
    }
    s->egl_tex = 0;
    s->egl_prog = 0;
    s->gl_es3 = 0;
    s->egl_surf = EGL_NO_SURFACE;
    s->egl_ctx = EGL_NO_CONTEXT;
    for (int i = 0; i < MAX_COLLECT_BUFS; i++) {
        if (s->fds[i] >= 0) {
            close(s->fds[i]);
            s->fds[i] = -1;
        }
        if (s->remote_ahb[i]) {
            AHardwareBuffer_release(s->remote_ahb[i]);
            s->remote_ahb[i] = NULL;
        }
        s->anbs[i] = NULL;
        s->raw_fds[i] = -1;
        s->raw_dev[i] = 0;
        s->raw_ino[i] = 0;
    }
    s->remote_ahb_count = 0;
    s->buf_count = 0;
}

/* 在这个线程上建 EGL：window surface 直接绑到目标 Surface。
 * prefer_es3 只给新驱动本地宿主呈现启用；远程编码器继续走原来的 ES2 路径，
 * 避免改变高通/旧驱动的编码行为。
 */
static int remote_egl_init(struct session *s, ANativeWindow *win, int prefer_es3)
{
    for (int i = 0; i < MAX_COLLECT_BUFS; i++)
        s->egl_img[i] = EGL_NO_IMAGE_KHR;
    s->egl_dpy = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    if (s->egl_dpy == EGL_NO_DISPLAY) {
        LOGE("eglGetDisplay 失败");
        return -1;
    }
    EGLint major = 0, minor = 0;
    if (!eglInitialize(s->egl_dpy, &major, &minor)) {
        LOGE("eglInitialize 失败: 0x%x", eglGetError());
        s->egl_dpy = EGL_NO_DISPLAY;
        return -1;
    }
    if (!eglBindAPI(EGL_OPENGL_ES_API)) {
        LOGE("eglBindAPI(ES) 失败");
        return -1;
    }
    /* 新驱动本地路径优先 GLES3，用 GL_UNPACK_ROW_LENGTH 直接上传线性 AHB
     * stride；ES2 保留逐行打包兜底。编码器路径原本就是 ES2，不在这里升级。 */
    EGLint n = 0;
    s->gl_es3 = 0;
    EGLint es3_recordable[] = {
        EGL_SURFACE_TYPE, EGL_WINDOW_BIT,
        EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT_KHR,
        EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8,
        EGL_RECORDABLE_ANDROID, 1,
        EGL_NONE
    };
    if (prefer_es3 && eglChooseConfig(s->egl_dpy, es3_recordable, &s->egl_cfg, 1, &n) && n >= 1) {
        s->gl_es3 = 1;
    } else {
        EGLint es3_plain[] = {
            EGL_SURFACE_TYPE, EGL_WINDOW_BIT,
            EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT_KHR,
            EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8,
            EGL_NONE
        };
        n = 0;
        if (prefer_es3 && eglChooseConfig(s->egl_dpy, es3_plain, &s->egl_cfg, 1, &n) && n >= 1) {
            s->gl_es3 = 1;
        } else {
            EGLint es2_recordable[] = {
                EGL_SURFACE_TYPE, EGL_WINDOW_BIT,
                EGL_RENDERABLE_TYPE, EGL_OPENGL_ES2_BIT,
                EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8,
                EGL_RECORDABLE_ANDROID, 1,
                EGL_NONE
            };
            n = 0;
            if (!eglChooseConfig(s->egl_dpy, es2_recordable, &s->egl_cfg, 1, &n) || n < 1) {
                /* 有些实现不认 EGL_RECORDABLE_ANDROID，退回不带它的配置 */
                EGLint es2_plain[] = {
                    EGL_SURFACE_TYPE, EGL_WINDOW_BIT,
                    EGL_RENDERABLE_TYPE, EGL_OPENGL_ES2_BIT,
                    EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8,
                    EGL_NONE
                };
                n = 0;
                if (!eglChooseConfig(s->egl_dpy, es2_plain, &s->egl_cfg, 1, &n) || n < 1) {
                    LOGE("eglChooseConfig 失败: 0x%x", eglGetError());
                    return -1;
                }
            }
        }
    }
    EGLint ctx_attrs[] = { EGL_CONTEXT_CLIENT_VERSION, s->gl_es3 ? 3 : 2, EGL_NONE };
    s->egl_ctx = eglCreateContext(s->egl_dpy, s->egl_cfg, EGL_NO_CONTEXT, ctx_attrs);
    if (s->egl_ctx == EGL_NO_CONTEXT) {
        LOGE("eglCreateContext 失败: 0x%x", eglGetError());
        return -1;
    }
    EGLint surf_attrs[] = { EGL_NONE };
    s->egl_surf = eglCreateWindowSurface(s->egl_dpy, s->egl_cfg,
                                         (EGLNativeWindowType)win, surf_attrs);
    if (s->egl_surf == EGL_NO_SURFACE) {
        LOGE("eglCreateWindowSurface 失败: 0x%x（编码器 Surface 不接受窗口渲染？）",
             eglGetError());
        return -1;
    }
    if (!eglMakeCurrent(s->egl_dpy, s->egl_surf, s->egl_surf, s->egl_ctx)) {
        LOGE("eglMakeCurrent 失败: 0x%x", eglGetError());
        return -1;
    }
    LOGI("宿主呈现 EGL 就绪：EGL %d.%d GLES%d，画布 %dx%d", major, minor,
         s->gl_es3 ? 3 : 2, ANativeWindow_getWidth(win), ANativeWindow_getHeight(win));

    GLuint vs = compile_shader(GL_VERTEX_SHADER, REMOTE_VS);
    GLuint fs = compile_shader(GL_FRAGMENT_SHADER, REMOTE_FS);
    if (!vs || !fs)
        return -1;
    s->egl_prog = glCreateProgram();
    glAttachShader(s->egl_prog, vs);
    glAttachShader(s->egl_prog, fs);
    glLinkProgram(s->egl_prog);
    glDeleteShader(vs);
    glDeleteShader(fs);
    GLint linked = 0;
    glGetProgramiv(s->egl_prog, GL_LINK_STATUS, &linked);
    if (!linked) {
        char log[512];
        GLsizei ln = 0;
        glGetProgramInfoLog(s->egl_prog, sizeof log, &ln, log);
        LOGE("远程 blit 程序链接失败: %.*s", (int)ln, log);
        return -1;
    }
    s->egl_a_pos = glGetAttribLocation(s->egl_prog, "a_pos");
    s->egl_a_uv = glGetAttribLocation(s->egl_prog, "a_uv");
    glGenTextures(1, &s->egl_tex);
    glBindTexture(GL_TEXTURE_2D, s->egl_tex);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
    glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, (GLsizei)s->width, (GLsizei)s->height,
                 0, GL_RGBA, GL_UNSIGNED_BYTE, NULL);

    s->gl_image_target = (PFNGLEGLIMAGETARGETTEXTURE2DOESPROC)
        eglGetProcAddress("glEGLImageTargetTexture2DOES");
    s->egl_present_time = (PFNEGLPRESENTATIONTIMEANDROIDPROC)
        eglGetProcAddress("eglPresentationTimeANDROID");
    /* 上传不走 EGLImage（见 remote_blit 注释），这个符号只作为诊断打印。 */
    if (!s->gl_image_target)
        LOGW("没有 glEGLImageTargetTexture2DOES（不影响，走 CPU 上传）");
    if (!s->egl_present_time)
        LOGW("没有 eglPresentationTimeANDROID：编码器按换帧时刻打时间戳");
    return 0;
}

/* 把第 idx 块线性 buffer 画进编码器。 */
static int remote_blit(struct session *s, int idx)
{
    if (!s->egl_surf || idx < 0 || idx >= s->remote_ahb_count)
        return -1;
    if (!eglMakeCurrent(s->egl_dpy, s->egl_surf, s->egl_surf, s->egl_ctx)) {
        LOGE("blit makeCurrent 失败: 0x%x", eglGetError());
        return -1;
    }
    /* 上传路径：AHB 本身是 CPU 可读的线性内存，直接 lock 出来喂纹理。
     * 不走 EGLImage：Adreno 的 eglCreateImageKHR 对
     *   - EGL_NATIVE_BUFFER_ANDROID + AHardwareBuffer* → EGL_BAD_PARAMETER(0x300C)
     *   - EGL_LINUX_DMA_BUF_EXT                        → EGL_BAD_MATCH(0x3009)
     * 两条路在真机上都失败，实测日志见 2026-12-05 07:04。CPU 上传是确定能work 的，
     * 代价是每帧一次 6.7 MB 的拷贝（1080p 级别，NEON memcpy 量级）。 */
    void *bits = NULL;
    if (AHardwareBuffer_lock(s->remote_ahb[idx], AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN,
                             -1, NULL, &bits) != 0 || !bits) {
        LOGE("AHardwareBuffer_lock 失败 slot=%d", idx);
        return -1;
    }
    /* 关键：AHB 的**真实行距**（stride）不一定等于 宽度×4 —— gralloc 会做行对齐
     * （1796 宽会被对到 1856 之类）。以前这里直接把 bits 交给 GL，GL 就按
     * "每行 = width 个像素" 去读，只要 stride != width*4，整幅画面就被斜切成一
     * 片噪声行（花屏）。宽度刚好对齐时（例如 1920）两者相等，所以表现成
     * "满屏能用、别的比例全花"。GLES2 没有 GL_UNPACK_ROW_LENGTH，这里按行
     * 自己压成紧凑缓冲再上传；两者相等时不做任何额外拷贝（零开销）。 */
    const void *upload = bits;
    const size_t row_bytes = (size_t)s->infos[idx].width * 4u;
    const size_t stride_bytes = (size_t)s->infos[idx].stride;
    GLint upload_row_length = 0;
    if (stride_bytes > row_bytes && row_bytes > 0) {
        if (s->gl_es3 && (stride_bytes % 4u) == 0) {
            /* GLES3 can consume the gralloc row pitch directly. This is the same
             * lock + direct-stride upload path used by the proven remote presenter,
             * without the former per-row CPU repack (~10 MB/frame at 1080p). */
            upload_row_length = (GLint)(stride_bytes / 4u);
        } else {
            static uint8_t *pack;
            static size_t pack_size;
            const size_t need = row_bytes * (size_t)s->infos[idx].height;
            if (pack_size < need) {
                free(pack);
                pack = (uint8_t *)malloc(need);
                pack_size = pack ? need : 0;
            }
            if (pack) {
                for (uint32_t y = 0; y < s->infos[idx].height; y++)
                    memcpy(pack + (size_t)y * row_bytes,
                           (const uint8_t *)bits + (size_t)y * stride_bytes, row_bytes);
                upload = pack;
            }
        }
    }
    glBindTexture(GL_TEXTURE_2D, s->egl_tex);
    glPixelStorei(GL_UNPACK_ALIGNMENT, 4);
    if (s->gl_es3)
        glPixelStorei(GL_UNPACK_ROW_LENGTH, upload_row_length);
    glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0,
                    (GLsizei)s->infos[idx].width, (GLsizei)s->infos[idx].height,
                    GL_RGBA, GL_UNSIGNED_BYTE, upload);
    if (s->gl_es3)
        glPixelStorei(GL_UNPACK_ROW_LENGTH, 0);
    AHardwareBuffer_unlock(s->remote_ahb[idx], NULL);
    static const GLfloat quad[] = {
        /* x, y, u, v —— v=0 是内存第一行（图像顶部） */
        -1.f, -1.f, 0.f, 1.f,
         1.f, -1.f, 1.f, 1.f,
        -1.f,  1.f, 0.f, 0.f,
         1.f,  1.f, 1.f, 0.f,
    };
    glUseProgram(s->egl_prog);
    glDisable(GL_BLEND);
    glDisable(GL_SCISSOR_TEST);
    /* 画布尺寸：编码器=桌面尺寸；本地 SurfaceView=Surface 尺寸。 */
    int dst_w = s->present_encoder ? (int)s->width
                                  : (s->window_w > 0 ? (int)s->window_w : (int)s->width);
    int dst_h = s->present_encoder ? (int)s->height
                                  : (s->window_h > 0 ? (int)s->window_h : (int)s->height);
    int vp_left = 0, vp_top = 0, vp_w = dst_w, vp_h = dst_h;
    if (!s->present_encoder) {
        pthread_mutex_lock(&g_lock);
        if (s->viewport_width > 0 && s->viewport_height > 0) {
            vp_left = s->viewport_left;
            vp_top = s->viewport_top;
            vp_w = s->viewport_width;
            vp_h = s->viewport_height;
        }
        pthread_mutex_unlock(&g_lock);
        if (vp_w > dst_w) vp_w = dst_w;
        if (vp_h > dst_h) vp_h = dst_h;
    }
    /* 整张画布先清黑（留边区域），再把桌面画面画进等比视口。 */
    glViewport(0, 0, (GLsizei)dst_w, (GLsizei)dst_h);
    glClearColor(0.f, 0.f, 0.f, 1.f);
    glClear(GL_COLOR_BUFFER_BIT);
    glViewport(vp_left, dst_h - vp_top - vp_h, (GLsizei)vp_w, (GLsizei)vp_h);
    glVertexAttribPointer((GLuint)s->egl_a_pos, 2, GL_FLOAT, GL_FALSE,
                          4 * sizeof(GLfloat), quad);
    glVertexAttribPointer((GLuint)s->egl_a_uv, 2, GL_FLOAT, GL_FALSE,
                          4 * sizeof(GLfloat), quad + 2);
    glEnableVertexAttribArray((GLuint)s->egl_a_pos);
    glEnableVertexAttribArray((GLuint)s->egl_a_uv);
    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
    if (s->egl_present_time)
        s->egl_present_time(s->egl_dpy, s->egl_surf, monotonic_ns());
    EGLBoolean ok = eglSwapBuffers(s->egl_dpy, s->egl_surf);
    if (!ok) {
        LOGE("eglSwapBuffers 失败: 0x%x", eglGetError());
        return -1;
    }
    return 0;
}

/* 宿主 AHB 环呈现线程：guest 画进我们自己的线性环，我们 blit 到目标 Surface。
 * is_encoder=1 时目标是 MediaCodec；0 时是本地 SurfaceView。 */
static void *remote_present_main(struct session *s, ANativeWindow *win, int is_encoder)
{
    display_ctx *ctx = NULL;
    int egl_ok = 0;
    const unsigned long my_gen = s->present_gen;

    /* 这里以前会把 remote_ahb_count 清零，然后每来一个线程就重新分配 4 块
     * 16MB 的 AHB —— 泄漏线程越多，CMA 掉得越快。现在环由会话持有，不清零。 */

    LOGI("宿主呈现(%s)：自建线性环 %dx%d", is_encoder ? "编码器" : "SurfaceView",
         s->width, s->height);
    if (remote_ring_create(s, s->width, s->height) != 0)
        goto out;

    for (int i = 0; i < 240 && s->running && s->present_running && s->present_gen == my_gen; i++) {
        if (connect_to_deamon(&ctx, s->socket_path) == 0 && ctx)
            break;
        ctx = NULL;
        usleep(250 * 1000);
    }
    if (!ctx) {
        LOGE("连不上 WD daemon: %s", s->socket_path);
        goto out;
    }
    pthread_mutex_lock(&g_lock);
    s->consumer = ctx;
    s->connected = 1;
    start_event_thread_locked(s);
    pthread_mutex_unlock(&g_lock);

    if (set_screen_info(ctx, s->width, s->height, PIXEL_FORMAT_ABGR8888,
                        s->refresh * 1000u) != 0) {
        LOGE("set_screen_info 失败");
        goto out;
    }
    if (push_dmabufs(ctx, s->fds, s->infos, s->remote_ahb_count) != 0) {
        LOGE("push_dmabufs 失败");
        goto out;
    }
    LOGI("已交付 %d 个自有线性 dmabuf 给 producer", s->remote_ahb_count);

    s->audio_running = 1;
    if (pthread_create(&s->audio_thread, NULL, audio_main, s) != 0) {
        LOGW("audio: 线程起不来");
    } else {
        s->audio_thread_up = 1;
    }

    /* 编码器只接受可转换的 RGBA（RGBX 会被高通 C2 拒），EGL 的画布也要
     * 跟它对上；这一步在 eglCreateWindowSurface 之前做完。
     * 本地 SurfaceView：EGL 画布用 Surface 自己的尺寸，桌面画面由 remote_blit
     * 画进 viewport 矩形、其余填黑，这样 exact/custom/scaled 才能按比例显示，
     * 不会被 SurfaceFlinger 拉成满屏。 */
    int win_w = ANativeWindow_getWidth(win);
    int win_h = ANativeWindow_getHeight(win);
    int geom_w = is_encoder ? (int32_t)s->width : (int32_t)win_w;
    int geom_h = is_encoder ? (int32_t)s->height : (int32_t)win_h;
    int geom_ret = ANativeWindow_setBuffersGeometry(
        win, geom_w, geom_h, AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM);
    LOGI("%s画布 geometry_ret=%d format=%d canvas=%dx%d desktop=%ux%u",
         is_encoder ? "编码器" : "本地", geom_ret, ANativeWindow_getFormat(win),
         geom_w, geom_h, s->width, s->height);
    s->present_encoder = is_encoder ? 1 : 0;

    if (remote_egl_init(s, win, !is_encoder) != 0)
        goto out;
    egl_ok = 1;

    int slot = 0;
    /* 1 = 已经发布了一条 buf_ready 还在等回执（见下面 "一次只挂一个请求"）。 */
    int have_request = 0;
    /* 下一帧最早可以请求的时刻（单调时钟 ns）。0 = 还没开始。 */
    int64_t next_frame_at = 0;
    unsigned long long frames = 0, misses = 0, blit_fail = 0;
    unsigned long long hb_frames = 0;
    long hb_last = 0;
    while (s->running && s->present_running && s->present_gen == my_gen) {
        long hb_now = (long)(monotonic_ns() / 1000000000ULL);
        if (hb_now != hb_last) {
            if (hb_last != 0)
                LOGI("owned-present hb: target=%s fps=%d frames=%llu misses=%llu blit_fail=%llu fallback=%d slot=%d",
                     is_encoder ? "encoder" : "local",
                     is_encoder ? s->target_fps : s->local_target_fps,
                     hb_frames, misses, blit_fail, display_is_fallback(ctx),
                     slot % (s->remote_ahb_count > 0 ? s->remote_ahb_count : 1));
            hb_frames = 0;
            hb_last = hb_now;
        }

        /* 帧率闸门：不追帧。落后超过 200ms 就重新对齐，避免限速失效时补帧风暴。 */
        const int fps_now = is_encoder ? s->target_fps : s->local_target_fps;
        const int64_t frame_interval = fps_now > 0 ? (1000000000LL / fps_now) : 0;
        if (frame_interval > 0) {
            const int64_t now_ns = monotonic_ns();
            if (next_frame_at == 0 || now_ns - next_frame_at > 200000000LL)
                next_frame_at = now_ns;
            else if (next_frame_at > now_ns)
                usleep((useconds_t)((next_frame_at - now_ns) / 1000));
        }

        int idx = slot % s->remote_ahb_count;
        /* 一次只挂一个请求。上游 anland 的契约是"严格一问一答"：
         * 消费者发布一次 buf_ready（= 请渲染到槽 N），生产者回一条 frame-done，
         * 而下一条 buf_ready 就是上一帧的完成确认（pump 里 presented(inflight_commit)）。
         *
         * 所以请求已经挂着的时候**绝对不能重复发布**：多出来的那一条会被
         * present() 里的 drain_buffer_ready() 当成"flip 前的残留信号"丢掉，
         * 丢掉的如果正好是本该当 ack 的那一条，inflight_commit 就永远清不掉，
         * 之后每一次提交都被 legacy_submit 拒绝 —— guest 主线程就会在
         * "画了→提交被拒→再画"里空转（2026-12-06 现场：48% CPU、KMS 线程 0 flip）。
         *
         * refresh_done_ex2() 自己每 250ms 就超时返回一次，所以"挂着等"不会吊死线程。 */
        if (!have_request) {
            if (select_dmabuf(ctx, idx) != 0) {
                usleep(4 * 1000);
                continue;
            }
            /* select_dmabuf 在 fallback 里是空操作（返回 0 但什么都没发出去）。 */
            if (display_is_fallback(ctx)) {
                usleep(20 * 1000);
                continue;
            }
            have_request = 1;
        }
        int got_frame = 0, got_slot = -1;
        int fence = refresh_done_ex2(ctx, &got_frame, &got_slot);
        if (!s->running || !s->present_running || s->present_gen != my_gen)
            break;
        if (!got_frame) {
            /* 静态桌面下 guest 本来就可以不出帧：**同一个槽继续请求**，每 250ms
             * 重试一次，不做任何轮转。
             *
             * 以前这里是 `slot = idx + 1`（换下一个槽），后果是我们在 4 次/秒地
             * 改写共享页里的 current_fb_raw()。而 guest 侧 anland_scene_legacy_pump()
             * 有一条硬约束：
             *     ready_slot == anland_device_current_fb_raw(b->dev)
             * 不相等就 drop_session() + force_fallback()。也就是说我们一边等帧、
             * 一边主动把它的不变量踩掉，最后把自己推进"会话被砸掉、双方各自握着
             * 不同代 fd"的永久失步里。
             *
             * 2026-12-06 19:20 现场取证：frames=0 misses=+4/s fallback=0，
             * guest 主线程 48% CPU 在 ioctl 里空转、KMS 线程 0 tick（一次 flip
             * 都没发生），eventfd 全被抽干。只有重建会话才恢复 —— 因为
             * drop_session() 会把 inflight_commit 归零。
             *
             * 换槽本来是为了"一帧没回来也别吊死"，但 refresh_done_ex2() 本身
             * 每 250ms 就超时返回一次，同槽重试已经没有吊死的风险。 */
            if (fence >= 0)
                close(fence);
            misses++;
            /* 请求仍然挂着：下一轮直接再等，不重新发布。
             * 但如果通道掉了（fallback 会换掉内部 eventfd，buffer_pending 随之失效），
             * 必须把"挂着"清掉，让下一轮重新走 select_dmabuf 去重连，
             * 否则 refresh_done_ex2 会因为 !buffer_pending 立刻返回，把这里变成忙等。 */
            if (display_is_fallback(ctx)) {
                have_request = 0;
                usleep(20 * 1000);
            }
            continue;
        }
        int use = (got_slot >= 0 && got_slot < s->remote_ahb_count) ? got_slot : idx;
        if (fence >= 0) {
            /* guest 的渲染 fence：等它 signaled 再采样这块 buffer。 */
            struct pollfd pfd = { .fd = fence, .events = POLLIN };
            (void)poll(&pfd, 1, 500);
            close(fence);
        }
        have_request = 0;   /* 这一问一答结束了，下一轮可以发布新请求 */
        /* 只有真的拿到并 blit 了一帧，才推进下一次的允许时刻；
         * 没拿到帧（静态桌面/掉帧）不推进，否则会攒下一串"欠账"。 */
        if (frame_interval > 0)
            next_frame_at = monotonic_ns() + frame_interval;
        if (remote_blit(s, use) != 0) {
            blit_fail++;
        } else {
            frames++;
            hb_frames++;
            /* Java WdBridge.frameCount() reads g.frames.  The host-AHB path
             * used to increment only this thread-local counter, so the frame
             * was really on screen while GuestAppSession kept showing
             * "waiting for first frame" forever.  Keep both counters in sync. */
            s->frames++;
            if (frames == 1)
                LOGI("宿主呈现首帧已输出 target=%s slot=%d", is_encoder ? "encoder" : "local", use);
        }
        slot = use + 1;
    }

out:
    if (s->present_gen != my_gen)
        LOGI("宿主呈现线程退出 target=%s（第 %lu 代被第 %lu 代取代）",
             is_encoder ? "encoder" : "local", my_gen, s->present_gen);
    stop_audio_thread(s);
    pthread_mutex_lock(&g_lock);
    if (s->consumer == ctx)
        s->consumer = NULL;
    s->connected = 0;
    pthread_mutex_unlock(&g_lock);
    if (ctx)
        disconnect(ctx);
    (void)egl_ok;
    /* 只有当前代才有资格销毁会话级的环；被取代的旧代直接走开，
     * 否则它会把新代正在用的环释放掉（use-after-free）。 */
    if (s->present_gen == my_gen)
        remote_ring_destroy(s);
    return NULL;
}

static void *present_main_body(void *arg);

/* 统一在这里减计数：present_main_body 有十几处 return，逐处改容易漏。 */
static void *present_main(void *arg)
{
    struct session *s = arg;
    void *rc = present_main_body(arg);
    if (s)
        __sync_sub_and_fetch(&s->present_alive, 1);
    return rc;
}

static void *present_main_body(void *arg)
{
    struct session *s = arg;
    pthread_setname_np(pthread_self(), "HuskWDPresent");
    const unsigned long my_gen = s->present_gen;
    int alive = __sync_add_and_fetch(&s->present_alive, 1);
    if (alive > 1)
        LOGE("呈现线程重叠！当前 %d 个同时活着（第 %lu 代）—— 会互相抢帧", alive, my_gen);
    ANativeWindow *win = NULL;
    int remote_target = 0;
    /* 两条呈现路径的身份规则不同，必须显式区分，不能让远程的补丁影响本地。 */
    enum { TARGET_LOCAL = 0, TARGET_ENCODER = 1 };
    int target_kind = TARGET_LOCAL;
    int newgen_host_present = 0;

    pthread_mutex_lock(&g_lock);
    if (s->remote_active && s->remote_window) {
        win = s->remote_window;
        remote_target = 1;
    } else if (s->window) {
        win = s->window;
        newgen_host_present = s->newgen_host_present;
    }
    if (win)
        ANativeWindow_acquire(win);
    pthread_mutex_unlock(&g_lock);
    if (!win) {
        LOGE("present 启动时没有 Surface");
        return NULL;
    }
    target_kind = remote_target ? TARGET_ENCODER : TARGET_LOCAL;
    LOGI("呈现目标=%s（认槽规则=%s，新驱动宿主环=%d）",
         remote_target ? "远程编码器 Surface" : "本地 SurfaceView",
         target_kind == TARGET_ENCODER ? "dev+ino 唯一命中" : "fd/对象指针",
         newgen_host_present);

    /* The Surface size is authoritative. This is also what removes the startup
     * portrait/landscape race: the producer is not told a size until the real
     * SurfaceView BufferQueue exists. */
    int screen_w = ANativeWindow_getWidth(win);
    int screen_h = ANativeWindow_getHeight(win);
    if (screen_w <= 0 || screen_h <= 0) {
        LOGE("Surface 尺寸非法 %dx%d", screen_w, screen_h);
        ANativeWindow_release(win);
        return NULL;
    }
    LOGI("Surface 已稳定为 %dx%d（桌面请求 %ux%u）",
         screen_w, screen_h, s->width, s->height);
    /* 正规分辨率：本地路径保留设置算出的桌面尺寸（native 会话启动时传的
     * 就是视图尺寸，因此行为不变）。只有编码器目标仍以编码 Surface 尺寸为准。
     * SurfaceView 的显示尺寸由 Compose 按等比视口摆放（黑边在 View 外），
     * direct 路径的 BufferQueue 缓冲按桌面尺寸配置，SurfaceFlinger 负责把
     * 缓冲缩放到 SurfaceView 的显示矩形；不再让 Surface 尺寸覆盖桌面分辨率。 */
    if (target_kind == TARGET_ENCODER) {
        s->width = (uint32_t)screen_w;
        s->height = (uint32_t)screen_h;
    } else if (s->width == 0 || s->height == 0) {
        /* 没有显式桌面尺寸时才退回 Surface 尺寸（兼容旧的 nativeStart 调用）。 */
        s->width = (uint32_t)screen_w;
        s->height = (uint32_t)screen_h;
    } else {
        LOGI("WD 本地显示：桌面缓冲 %ux%u，Surface %dx%d（%s）",
             s->width, s->height, screen_w, screen_h,
             newgen_host_present ? "宿主 AHB 视口等比显示" : "BufferQueue 等比缩放");
    }

    /* 新驱动本地 SurfaceView 和远程编码器都走宿主自有线性 AHB 环：
     * AHardwareBuffer_lock 同步 gralloc cache，eglSwapBuffers 产生显示 fence。 */
    if (target_kind == TARGET_ENCODER || (target_kind == TARGET_LOCAL && newgen_host_present)) {
        void *rc = remote_present_main(s, win, target_kind == TARGET_ENCODER);
        ANativeWindow_release(win);
        return rc;
    }

    /* dequeueBuffer requires an API connection. */
    anw_api_disconnect(win, ANW_API_CPU);
    if (anw_api_connect(win, ANW_API_CPU) != 0) {
        LOGE("api_connect(CPU) failed");
        ANativeWindow_release(win);
        return NULL;
    }
    int min_undequeued = 0;
    if (s->anw.query(win, ANATIVEWINDOW_QUERY_MIN_UNDEQUEUED_BUFFERS,
                    &min_undequeued) != 0) {
        LOGE("query min_undequeued failed");
        min_undequeued = 1;
    }

    if (target_kind == TARGET_ENCODER) {
        /* 编码器 Surface 的池子归 MediaCodec 管，不能跟它抢 bufferCount。
         * geometry 会让 codec 重建一次 graphic block 池，必须等它稳定后再枚举，
         * 否则交给 guest 的 fd 会失效（unknown slot 刷屏、永不出帧）。
         * 协议容量留到 20 个槽；这台高通编码器实际给 17 个，不能再用 16 槽硬压。 */
        /* 编码器不是显示 Surface：高通 C2 只接受可转换的 RGBA，不接受
         * RGBX(XRGB)。WD 协议向 guest 声明的也一直是 ABGR8888，三者必须一致。
         * 旧代码在这里写 RGBX，C2 日志会持续报 unsupported color format ?(2)，
         * guest 帧虽然 queueBuffer 成功，MediaCodec 却永远不产出编码帧。 */
        LOGI("编码器 Surface：设 geometry=%dx%d RGBA（before=%d），然后等池子稳定再枚举",
             screen_w, screen_h, ANativeWindow_getFormat(win));
        int geom_ret = ANativeWindow_setBuffersGeometry(
            win, screen_w, screen_h, AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM);
        LOGI("编码器 Surface：geometry_ret=%d after=%d", geom_ret,
             ANativeWindow_getFormat(win));
        warm_encoder_pool(s, win);
        usleep(150 * 1000);
        if (collect_encoder_dmabufs(s, win) != 0) {
            ANativeWindow_release(win);
            return NULL;
        }
        /* 探测帧按 60 Hz 被编码器消费；给它们一个完整排空窗口，之后呈现
         * 线程才开始 dequeue，避免恰好在 acquiredCount 打满时误判无槽。 */
        usleep(350 * 1000);
    } else {
        /* direct 路径：缓冲按桌面分辨率出图，SurfaceView 的显示矩形由 Compose
         * 按同一比例摆好，SurfaceFlinger 将缓冲缩放到该矩形，黑边在 View 外。 */
        ANativeWindow_setBuffersGeometry(win, (int32_t)s->width, (int32_t)s->height,
                                         AHARDWAREBUFFER_FORMAT_R8G8B8X8_UNORM);
        /* BLASTBufferQueue owns the real slot count; setBufferCount(1) only returns
         * another wrapper/fd from its existing pool. Keep at least the dequeued
         * minimum plus two, and map every slot by its underlying dma-buf fd. */
        int total = min_undequeued + 2;
        if (total > MAX_COLLECT_BUFS)
            total = MAX_COLLECT_BUFS;
        if (total < 1)
            total = 1;
        LOGI("SurfaceView ring target=%d (min_undequeued=%d)", total, min_undequeued);
        if (s->anw.setBufferCount(win, (size_t)total) != 0)
            LOGW("ANativeWindow_setBufferCount(%d) failed; continuing", total);
        s->buf_count = total;
        if (collect_dmabufs(s, win) != 0) {
            ANativeWindow_release(win);
            return NULL;
        }
    }

    display_ctx *ctx = NULL;
    for (int i = 0; i < 240 && s->running && s->present_running && s->present_gen == my_gen; i++) {
        if (connect_to_deamon(&ctx, s->socket_path) == 0 && ctx)
            break;
        ctx = NULL;
        usleep(250 * 1000);
    }
    if (!ctx) {
        LOGE("连不上 WD daemon: %s", s->socket_path);
        cleanup_dmabufs(s);
        ANativeWindow_release(win);
        return NULL;
    }
    pthread_mutex_lock(&g_lock);
    s->consumer = ctx;
    s->connected = 1;
    start_event_thread_locked(s);
    pthread_mutex_unlock(&g_lock);
    LOGI("consumer 已连接 %s (%dx%d@%u)", s->socket_path, s->width, s->height, s->refresh);

    if (set_screen_info(ctx, s->width, s->height, PIXEL_FORMAT_ABGR8888,
                        s->refresh * 1000u) != 0) {
        LOGE("set_screen_info 失败");
        goto out;
    }
    if (push_dmabufs(ctx, s->fds, s->infos, s->buf_count) != 0) {
        LOGE("push_dmabufs 失败");
        goto out;
    }
    LOGI("已交付 %d 个 dmabuf 给 producer", s->buf_count);

    /* 音频线程与呈现线程同寿：consumer 什么时候在，音频就接到什么时候。 */
    s->audio_running = 1;
    if (pthread_create(&s->audio_thread, NULL, audio_main, s) != 0) {
        LOGW("audio: 线程起不来");
    } else {
        s->audio_thread_up = 1;
    }

    /* 诊断心跳：每秒打一行，能区分"guest 不出帧"和"出了帧我们没上屏"。 */
    unsigned long long hb_frames = 0, hb_stall = 0, hb_drop = 0;
    unsigned long long hb_guest_ns = 0;  /* guest 从"给槽"到"帧完成"的耗时合计 */
    unsigned long long diag_dequeue_miss = 0, diag_select_fail = 0;
    unsigned long long diag_selected = 0, diag_refresh_wait = 0;
    unsigned long long diag_refresh_miss = 0, diag_queue_fail = 0;
    int diag_logged_slot = -1;
    long hb_last = 0;
    while (s->running && s->present_running && s->present_gen == my_gen) {
        long hb_now = (long)(monotonic_ns() / 1000000000ULL);
        if (hb_now != hb_last) {
            if (hb_last != 0)
            {
                LOGI("present hb: frames=%llu stall=%llu drop=%llu guest=%.1fms",
                     hb_frames, hb_stall, hb_drop,
                     hb_frames ? (double)hb_guest_ns / (double)hb_frames / 1e6 : 0.0);
                hb_guest_ns = 0;
                /* 这是"这一秒"的计数，必须复位；不复位每行都打印生命周期累计值，
                 * 会把"3 帧之后再没出过帧"看成一帧都没丢。 */
                hb_frames = hb_stall = hb_drop = 0;
            }
            hb_last = hb_now;
        }
        ANativeWindowBuffer *anb = NULL;
        int acquire_fence = -1;
        int dret = s->anw.dequeueBuffer(win, &anb, &acquire_fence);
        if (dret != 0 || !anb) {
            if (diag_dequeue_miss++ == 0 || (diag_dequeue_miss % 300) == 0) {
                int saved_errno = errno;
                LOGW("DIAG dequeue miss ret=%d anb=%p fence=%d errno=%d",
                     dret, (void *)anb, acquire_fence, saved_errno);
            }
            if (acquire_fence >= 0)
                close(acquire_fence);
            usleep(16 * 1000);
            continue;
        }

        /* Match the same blocking semantics as ANativeWindow_lock: the producer
         * must not write until SurfaceFlinger has released the slot. */
        if (acquire_fence >= 0) {
            struct pollfd pfd = { .fd = acquire_fence, .events = POLLIN };
            (void) poll(&pfd, 1, 1000);
            close(acquire_fence);
        }

        int dequeued_fd = pick_pixel_fd(anb->handle);
        int idx = -1;
        struct stat stq;
        int have_st = (dequeued_fd >= 0 && fstat(dequeued_fd, &stq) == 0);

        /* 认槽的顺序必须严格，错一步就是黑屏：
         *   1. 像素 dmabuf 的 fd 号与原槽一致（老路径，dup 之外基本成立）。
         *   2. 像素 dmabuf 的 (dev,ino)，且**必须唯一命中**。BLAST / gralloc 常把
         *      几块 buffer 放在同一段 heap 上，ino 可能相同；一旦拿"任意命中"当
         *      相等，就会永远选到第一个槽，guest 一直往那一块画，而我们 dequeue
         *      的是别的块——上屏的就是没写过的内存，也就是黑屏、动一下偶尔对上
         *      就是闪。
         *   3. 最后才是 ANativeWindowBuffer 指针兜底。 */
        for (int i = 0; i < s->buf_count; i++) {
            if (s->raw_fds[i] == dequeued_fd) {
                idx = i;
                break;
            }
        }
        /* 只有编码器目标才按 (dev,ino) 认：MediaCodec 的 GraphicBufferSource 会
         * 重新包装 handle、换 fd 号。本地 SurfaceView 的 BLAST 队列对象和 fd 都
         * 稳定，绝不能走这条——几块 buffer 同在一段 heap 上时 ino 相同，猜错就是
         * 往别的槽画、屏幕黑屏。两条路各走各的，互不影响。 */
        if (idx < 0 && have_st && target_kind == TARGET_ENCODER) {
            int hits = 0, only = -1;
            for (int i = 0; i < s->buf_count; i++) {
                if (s->raw_dev[i] == stq.st_dev && s->raw_ino[i] == stq.st_ino) {
                    hits++;
                    only = i;
                }
            }
            if (hits == 1)
                idx = only;
            else if (hits > 1)
                LOGW("slot id ambiguous (%d hits for ino=%llu), refusing to guess",
                     hits, (unsigned long long)stq.st_ino);
        }
        if (idx < 0) {
            /* 最后兜底：同一个队列里槽对象一般是稳定的。 */
            for (int i = 0; i < s->buf_count; i++) {
                if ((void *)s->anbs[i] == (void *)anb) {
                    idx = i;
                    break;
                }
            }
        }
        if (idx >= 0) {
            /* 认到之后把 fd/ino 刷成当前值：MediaCodec 的 GraphicBufferSource 会
             * 重新包装 handle，fd 号会变，但底层内存不变。 */
            s->raw_fds[idx] = dequeued_fd;
            if (have_st) {
                s->raw_dev[idx] = stq.st_dev;
                s->raw_ino[idx] = stq.st_ino;
            }
        }
        if (idx < 0) {
            /* 限流：这条以前是 60 行/秒，几秒就把 512KB 的 logcat 冲干净，
             * 连池子表和首帧行都留不下。第一次 + 每 300 次各打一行。 */
            s->unknown_slots++;
            if (s->unknown_slots == 1) {
                dump_slot_table(s, dequeued_fd,
                                have_st ? stq.st_dev : 0,
                                have_st ? stq.st_ino : 0);
            } else if ((s->unknown_slots % 300) == 0) {
                LOGW("认槽仍失败 %llu 次（%d 个已知槽，dequeue fd=%d）",
                     s->unknown_slots, s->buf_count, dequeued_fd);
            }
            /* 编码器偶尔会给出协议 MAX_BUFS 之外的槽。不能 queue（未渲染内存变绿屏），
             * 也不能长期扣住：同一时刻只允许一块 dequeued，继续 dequeue 会触发
             * "exceed the max dequeued buffer count"。立即 cancel 让它回到轮转，
             * 下一轮通常会拿到可识别槽；短暂退让防止异常池状态把线程打满。 */
            s->anw.cancelBuffer(win, anb, -1);
            if ((s->unknown_slots % 300) == 0) {
                LOGW("拒绝协议外的未知槽（ino=%llu），已 cancel，给 codec 换下一块",
                     have_st ? (unsigned long long)stq.st_ino : 0ULL);
            }
            usleep(2 * 1000);
            continue;
        }

        int sret = -1;
        int selected = 0;
        int64_t t_select = monotonic_ns();
        while (s->running && s->present_running && s->present_gen == my_gen && !selected) {
            sret = select_dmabuf(ctx, idx);
            if (sret != 0) {
                if (diag_select_fail++ == 0 || (diag_select_fail % 120) == 0) {
                    int saved_errno = errno;
                    LOGW("DIAG select fail idx=%d ret=%d fallback=%d errno=%d missed=%llu",
                         idx, sret, display_is_fallback(ctx), saved_errno, diag_select_fail);
                }
                break;
            }
            /* The consumer starts in fallback until the guest producer connects
             * and the daemon returns FDS_READY. select_dmabuf() drives that
             * transition; only a non-fallback return means the slot was actually
             * published through shm + buf_ready. */
            selected = !display_is_fallback(ctx);
            if (!selected)
                usleep(100 * 1000);
        }
        if (!selected) {
            s->anw.cancelBuffer(win, anb, -1);
            if (!s->running || !s->present_running || s->present_gen != my_gen)
                break;
            /* 一直停在 fallback = guest 那边没回 FDS_READY（producer 没接上）。
             * 限流打一行，别把 buffer 冲掉。 */
            if ((++s->select_misses % 120) == 1) {
                LOGW("select 仍在 fallback：guest 没回 FDS_READY（第 %llu 次）",
                     s->select_misses);
            }
            usleep(16 * 1000);
            continue;
        }

        int got_frame = 0;
        int got_slot = -1;
        (void)t_select;
        int render_fence = -1;
        int transport_lost = 0;
        if (diag_selected++ == 0 || (diag_selected % 300) == 0) {
            LOGI("DIAG selected idx=%d select_ret=%d fallback=%d attempts=%llu",
                 idx, sret, display_is_fallback(ctx), diag_selected);
        }
        while (s->running && s->present_running && s->present_gen == my_gen && !got_frame) {
            if (diag_refresh_wait++ == 0 || (diag_refresh_wait % 300) == 0) {
                LOGI("DIAG refresh wait idx=%d fallback=%d call=%llu",
                     idx, display_is_fallback(ctx), diag_refresh_wait);
            }
            render_fence = refresh_done_ex2(ctx, &got_frame, &got_slot);
            if (got_frame)
                break;
            if (diag_refresh_miss++ == 0 || (diag_refresh_miss % 120) == 0) {
                LOGW("DIAG refresh miss idx=%d fence=%d got_slot=%d fallback=%d missed=%llu",
                     idx, render_fence, got_slot, display_is_fallback(ctx),
                     diag_refresh_miss);
            }
            if (display_is_fallback(ctx)) {
                transport_lost = 1;
                break;
            }
            /* Guest GNOME can take much longer than the producer's first render
             * deadline. Keep the selected slot pending and wait for that producer
             * instead of returning the buffer and killing the present thread. */
        }
        if (!got_frame) {
            hb_stall++;
            /* Session shutdown or a real producer/transport failure. Never publish
             * an unrendered buffer (that is the black-frame flash). */
            if (render_fence >= 0)
                close(render_fence);
            s->anw.cancelBuffer(win, anb, -1);
            if (!s->running || !s->present_running || s->present_gen != my_gen)
                break;
            /* 以前这里直接 break：present 线程一退出就再没人拉起，桌面从此永远
             * 黑屏（"不动就黑"）。改成回退到 select 重连，等 producer 回来。 */
            if (transport_lost) {
                if ((hb_stall % 300) == 1)
                    LOGW("WD producer/render channel lost, waiting for reconnect");
                usleep(100 * 1000);
            } else {
                usleep(4 * 1000);
            }
            continue;
        }

        /* HUSK-WD: the frame-done message names the slot the producer actually
         * rendered into. If it is not the slot we just selected, this slot still
         * holds an older frame; presenting it is what produced the stale
         * dock/panel block and the alternating flash. Drop it and re-select. */
        if (got_slot >= 0 && got_slot != idx) {
            if (render_fence >= 0)
                close(render_fence);
            s->anw.cancelBuffer(win, anb, -1);
            s->stale_drops++;
            hb_drop++;
            if (s->stale_drops == 1 || (s->stale_drops % 120) == 0)
                LOGW("dropped stale slot %d (rendered slot %d) drops=%u",
                     idx, got_slot, s->stale_drops);
            usleep(1000);
            continue;
        }

        if (diag_logged_slot != idx) {
            LOGI("DIAG frame ready dequeue_slot=%d rendered_slot=%d fence=%d",
                 idx, got_slot, render_fence);
            diag_logged_slot = idx;
        }
        s->frames++;
        hb_frames++;
        hb_guest_ns += (unsigned long long)(monotonic_ns() - t_select);
        if (s->frames == 1) {
            LOGI("首帧已到达 fence=%d，%s queueBuffer", render_fence,
                 remote_target ? "远程编码器" : "SurfaceView 上屏");
        }
        if (remote_target) {
            pfn_set_buffers_timestamp stamp = load_timestamp_fn();
            if (stamp)
                stamp(win, monotonic_ns());
        }
        int qret = s->anw.queueBuffer(win, anb, render_fence);
        if (qret != 0) {
            int saved_errno = errno;
            if (diag_queue_fail++ == 0 || (diag_queue_fail % 120) == 0) {
                LOGE("DIAG queue fail slot=%d ret=%d fence=%d errno=%d count=%llu",
                     idx, qret, render_fence, saved_errno, diag_queue_fail);
            }
            if (render_fence >= 0)
                close(render_fence);
        } else if (diag_queue_fail == 0 && s->frames <= 2) {
            LOGI("DIAG queue ok slot=%d fence=%d frame=%lu", idx, render_fence, s->frames);
        }
    }

out:
    /* 先停音频再断开 consumer：audio_main 还在用 consumer 的 audio fd。 */
    stop_audio_thread(s);
    pthread_mutex_lock(&g_lock);
    if (s->consumer == ctx)
        s->consumer = NULL;
    s->connected = 0;
    pthread_mutex_unlock(&g_lock);
    disconnect(ctx);
    cleanup_dmabufs(s);
    ANativeWindow_release(win);
    return NULL;
}

static void stop_present_thread(struct session *s)
{
    if (!s)
        return;
    pthread_mutex_lock(&g_lock);
    s->present_running = 0;
    pthread_mutex_unlock(&g_lock);

    if (s->present_thread_up) {
        int jr = pthread_join(s->present_thread, NULL);
        if (jr == 0) {
            s->present_thread_up = 0;
        } else {
            LOGW("present join 返回 %d（多半已被并发 join），保留标志避免重复创建", jr);
        }
    }
    pthread_mutex_lock(&g_lock);
    cleanup_dmabufs(s);
    s->connected = 0;
    pthread_mutex_unlock(&g_lock);
}

/*
 * 事件线程：读 producer 的 OUTPUT_EVENT（剪贴板 / 资源请求）。
 * 上游 anland-termux `native_consumer.c` 的 event_thread_func() 同一套循环；
 * 我们之前根本没人读 data_fd，所以桌面复制的东西全被丢掉。
 */
static void *event_main(void *arg)
{
    struct session *s = arg;
    pthread_setname_np(pthread_self(), "HuskWDEvent");

    JNIEnv *env = NULL;
    if (!g_jvm || (*g_jvm)->AttachCurrentThread(g_jvm, &env, NULL) != 0) {
        LOGE("事件线程 attach JVM 失败");
        return NULL;
    }

    while (s->event_running) {
        display_ctx *ctx = s->consumer;
        if (!ctx) {
            usleep(50 * 1000);
            continue;
        }
        struct OutputEvent ev;
        int ret = poll_output_event(ctx, &ev, 500);
        if (ret <= 0)
            continue;

        if (ev.type == OUTPUT_TYPE_CLIPBOARD && ev.clipboard.size > 0) {
            uint32_t size = ev.clipboard.size;
            char *buf = (char *) malloc(size + 1);
            if (!buf)
                continue;
            if (poll_output_event_extend_data(ctx, buf, size, 5000) == 1) {
                buf[size] = '\0';
                pthread_mutex_lock(&s->clip_lock);
                jobject target = s->clip_target;
                jmethodID mid = s->clip_set;
                if (target && mid) {
                    jstring jstr = (*env)->NewStringUTF(env, buf);
                    if (jstr) {
                        (*env)->CallVoidMethod(env, target, mid, jstr);
                        (*env)->DeleteLocalRef(env, jstr);
                    }
                }
                pthread_mutex_unlock(&s->clip_lock);
                LOGI("剪贴板：桌面 → 安卓 %u 字节", size);
            }
            free(buf);
        } else if (ev.type == OUTPUT_TYPE_RESOURCES_REQUEST) {
            handle_resource_request(ctx, &ev);
        }
    }

    (*g_jvm)->DetachCurrentThread(g_jvm);
    LOGI("事件线程已退出");
    return NULL;
}

static void start_event_thread_locked(struct session *s)
{
    if (!s || s->event_thread_up)
        return;
    s->event_running = 1;
    if (pthread_create(&s->event_thread, NULL, event_main, s) != 0) {
        s->event_running = 0;
        LOGE("事件线程创建失败");
        return;
    }
    s->event_thread_up = 1;
    LOGI("事件线程已启动（剪贴板 / 资源请求）session=%lld", (long long)s->session_id);
}

/* 只能从非事件线程调用。 */
static void stop_event_thread(struct session *s)
{
    if (!s || !s->event_thread_up)
        return;
    s->event_running = 0;
    pthread_join(s->event_thread, NULL);
    s->event_thread_up = 0;
}

static int start_present_thread_locked(struct session *s)
{
    if (!s)
        return -1;
    if (s->present_thread_up)
        return 0;
    s->present_running = 1;
    /* 先 +1 再 create：任何旧代下一次检查就知道自己过期了，自己退。 */
    s->present_gen++;
    int err = pthread_create(&s->present_thread, NULL, present_main, s);
    if (err != 0) {
        s->present_running = 0;
        LOGE("呈现线程启动失败: %s", strerror(err));
        return -1;
    }
    s->present_spawned++;
    s->present_thread_up = 1;
    return 0;
}

static void session_teardown(struct session *s)
{
    if (!s)
        return;
    s->running = 0;
    stop_event_thread(s);
    stop_present_thread(s);
    if (s->daemon) {
        daemon_stop(s->daemon);
        if (s->daemon_thread_up) {
            pthread_join(s->daemon_thread, NULL);
            s->daemon_thread_up = 0;
        }
        daemon_destroy(s->daemon);
        s->daemon = NULL;
    }
    pthread_mutex_lock(&g_lock);
    if (s->window) {
        ANativeWindow_release(s->window);
        s->window = NULL;
    }
    if (s->remote_window) {
        ANativeWindow_release(s->remote_window);
        s->remote_window = NULL;
    }
    s->remote_active = 0;
    cleanup_dmabufs(s);
    pthread_mutex_unlock(&g_lock);
    if (s->socket_path[0])
        unlink(s->socket_path);
    s->session_id = 0;
}

static void copy_socket_path(JNIEnv *env, jstring sock_path, struct session *s)
{
    const char *path = (*env)->GetStringUTFChars(env, sock_path, NULL);
    if (path) {
        snprintf(s->socket_path, sizeof(s->socket_path), "%s", path);
        (*env)->ReleaseStringUTFChars(env, sock_path, path);
    }
}

/* Stage 1: create only the broker and daemon thread. No Surface-dependent buffer
 * exists yet, so guest can connect before the UI has finished rotating/attaching. */
/* gbm_alloc.c：给 guest 的 Chromium 分配 gralloc 缓冲（gbm 语义）。 */
extern int husk_gbm_alloc_start(void);

static jboolean start_listening(JNIEnv *env, jstring sock_path, jint width,
                                jint height, jint refresh, jlong session_id)
{
    pthread_mutex_lock(&g_sessions_lock);
    struct session *s = session_alloc_for_id_locked(session_id);
    if (!s) {
        pthread_mutex_unlock(&g_sessions_lock);
        LOGE("nativeListen: 没有空闲的 WD 会话槽位");
        return JNI_FALSE;
    }
    if (s->running) {
        pthread_mutex_unlock(&g_sessions_lock);
        return JNI_TRUE;
    }
    pthread_mutex_unlock(&g_sessions_lock);
    memset(s, 0, sizeof(*s));
    s->session_id = session_id;
    pthread_mutex_init(&s->clip_lock, NULL);
    for (int i = 0; i < MAX_COLLECT_BUFS; i++) {
        s->fds[i] = -1;
        s->raw_fds[i] = -1;
    }
    s->width = width > 0 ? (uint32_t)width : 0;
    s->height = height > 0 ? (uint32_t)height : 0;
    s->refresh = refresh > 0 ? (uint32_t)refresh : 60;

    if (!sock_path) {
        LOGE("nativeListen 参数为空");
        return JNI_FALSE;
    }
    copy_socket_path(env, sock_path, s);
    if (!s->socket_path[0]) {
        LOGE("nativeListen socket 路径为空");
        return JNI_FALSE;
    }

    if (anw_api_load(&s->anw) != 0) {
        LOGE("ANativeWindow BufferQueue hidden API 缺失");
        return JNI_FALSE;
    }

    char dir[512];
    snprintf(dir, sizeof(dir), "%s", s->socket_path);
    char *slash = strrchr(dir, '/');
    if (slash) {
        *slash = '\0';
        mkdir(dir, 0775);
    }

    if (!husk_gbm_alloc_start())
        LOGW("HuskGbmAlloc 启动失败，Chromium 窗口将拿不到缓冲");

    if (daemon_create(&s->daemon, s->socket_path) != 0) {
        LOGE("daemon_create 失败: %s", s->socket_path);
        s->daemon = NULL;
        return JNI_FALSE;
    }
    s->running = 1;
    if (pthread_create(&s->daemon_thread, NULL, daemon_main, s->daemon) != 0) {
        LOGE("daemon 线程创建失败");
        s->running = 0;
        daemon_destroy(s->daemon);
        s->daemon = NULL;
        return JNI_FALSE;
    }
    s->daemon_thread_up = 1;
    LOGI("WD 监听已就绪 socket=%s 请求尺寸=%ux%u@%u session=%lld",
         s->socket_path, s->width, s->height, s->refresh, (long long)s->session_id);
    return JNI_TRUE;
}

static jboolean attach_surface(JNIEnv *env, jobject surface, jboolean host_present,
                               jint target_fps, jlong session_id)
{
    if (!surface) {
        LOGE("attach 参数为空");
        return JNI_FALSE;
    }
    struct session *s = session_get(session_id);
    if (!s) {
        LOGE("attach: session=%lld 不存在", (long long)session_id);
        return JNI_FALSE;
    }
    ANativeWindow *candidate = ANativeWindow_fromSurface(env, surface);
    if (!candidate) {
        LOGE("ANativeWindow_fromSurface 返回空");
        return JNI_FALSE;
    }
    int w = ANativeWindow_getWidth(candidate);
    int h = ANativeWindow_getHeight(candidate);
    if (w <= 0 || h <= 0) {
        LOGE("Surface 尺寸非法 %dx%d", w, h);
        ANativeWindow_release(candidate);
        return JNI_FALSE;
    }

    const int requested_host_present = host_present ? 1 : 0;
    const int requested_fps = target_fps > 0 ? (int)target_fps : 0;

    pthread_mutex_lock(&g_lock);
    if (!s->running) {
        pthread_mutex_unlock(&g_lock);
        ANativeWindow_release(candidate);
        return JNI_FALSE;
    }

    int remote_was_active = s->remote_active;
    if (remote_was_active) {
        s->remote_active = 0;
        ANativeWindow *old_remote = s->remote_window;
        s->remote_window = NULL;
        pthread_mutex_unlock(&g_lock);
        if (old_remote)
            ANativeWindow_release(old_remote);
        LOGI("本地桌面接管：摘掉远程编码器目标");
        pthread_mutex_lock(&present_ctl_lock);
        stop_present_thread(s);
        pthread_mutex_unlock(&present_ctl_lock);
        pthread_mutex_lock(&g_lock);
    }

    const int mode_changed = s->newgen_host_present != requested_host_present ||
                             s->local_target_fps != requested_fps;
    s->newgen_host_present = requested_host_present;
    s->local_target_fps = requested_fps;

    if (s->window == candidate && !remote_was_active) {
        ANativeWindow_release(candidate);
        const int geometry_changed = s->window_w != (uint32_t)w || s->window_h != (uint32_t)h;
        if (!geometry_changed && !mode_changed) {
            LOGI("WD Surface 未变化 %dx%d，后端=%s session=%lld", w, h,
                 s->newgen_host_present ? "host-ahb" : "direct", (long long)s->session_id);
            pthread_mutex_unlock(&g_lock);
            return JNI_TRUE;
        }
        pthread_mutex_unlock(&g_lock);
        pthread_mutex_lock(&present_ctl_lock);
        stop_present_thread(s);
        pthread_mutex_lock(&g_lock);
        s->window_w = (uint32_t)w;
        s->window_h = (uint32_t)h;
        if (s->width == 0 || s->height == 0) {
            s->width = (uint32_t)w;
            s->height = (uint32_t)h;
        }
        int size_err = start_present_thread_locked(s);
        pthread_mutex_unlock(&g_lock);
        pthread_mutex_unlock(&present_ctl_lock);
        if (size_err != 0)
            return JNI_FALSE;
        LOGI("WD Surface 尺寸更新并重建 BufferQueue 环 %dx%d", w, h);
        return JNI_TRUE;
    }

    if (s->window) {
        pthread_mutex_unlock(&g_lock);
        pthread_mutex_lock(&present_ctl_lock);
        stop_present_thread(s);
        pthread_mutex_unlock(&present_ctl_lock);
        pthread_mutex_lock(&g_lock);
        if (s->window) {
            ANativeWindow_release(s->window);
            s->window = NULL;
        }
    }
    s->window = candidate;
    s->window_w = (uint32_t)w;
    s->window_h = (uint32_t)h;
    if (s->width == 0 || s->height == 0) {
        s->width = (uint32_t)w;
        s->height = (uint32_t)h;
    }
    pthread_mutex_unlock(&g_lock);
    pthread_mutex_lock(&present_ctl_lock);
    pthread_mutex_lock(&g_lock);
    int win_err = start_present_thread_locked(s);
    if (win_err != 0) {
        ANativeWindow_release(s->window);
        s->window = NULL;
    }
    pthread_mutex_unlock(&g_lock);
    pthread_mutex_unlock(&present_ctl_lock);
    if (win_err != 0)
        return JNI_FALSE;
    LOGI("WD 已挂上 SurfaceView %dx%d，后端=%s，桌面=%ux%u@%d session=%lld",
         w, h, s->newgen_host_present ? "host-ahb" : "direct", s->width, s->height,
         s->local_target_fps, (long long)s->session_id);
    return JNI_TRUE;
}

/* 远程呈现：把 MediaCodec 的 input Surface 当成 guest 的渲染目标。
 *
 * 和 SurfaceView 是同一条路：dequeue 消费者的 buffer → 把它的 dma-buf fd 交给
 * guest → guest 直接渲染进去 → 帧完成带 fence queue 回来。区别只在队列换成了
 * 编码器的，所以编码器读到的就是 guest 刚画完的那块内存：零拷贝，没有第二遍
 * GPU，也没有第二块 1080p 内存。
 *
 * 代价是同一时刻只有一个环：挂上远程之后本地 SurfaceView 不再出图（guest 只
 * 渲染一份）。换目标必须重建呈现线程，因为 guest 手里的 fd 属于旧队列。 */
static jboolean attach_remote_surface(JNIEnv *env, jobject surface, jint width,
                                     jint height, jint buffer_count, jlong session_id)
{
    if (!surface) {
        LOGE("attachRemote 参数为空");
        return JNI_FALSE;
    }
    struct session *s = session_get(session_id);
    if (!s) {
        LOGE("attachRemote: session=%lld 不存在", (long long)session_id);
        return JNI_FALSE;
    }
    ANativeWindow *candidate = ANativeWindow_fromSurface(env, surface);
    if (!candidate) {
        LOGE("attachRemote: ANativeWindow_fromSurface 返回空");
        return JNI_FALSE;
    }
    int w = ANativeWindow_getWidth(candidate);
    int h = ANativeWindow_getHeight(candidate);
    LOGI("远程 Surface %dx%d", w, h);

    pthread_mutex_lock(&g_lock);
    if (!s->running) {
        pthread_mutex_unlock(&g_lock);
        ANativeWindow_release(candidate);
        return JNI_FALSE;
    }
    (void)buffer_count;
    if (s->remote_window)
        ANativeWindow_release(s->remote_window);
    s->remote_window = candidate;
    s->remote_active = 1;
    int was_running = s->present_thread_up;
    pthread_mutex_unlock(&g_lock);

    pthread_mutex_lock(&present_ctl_lock);
    if (was_running)
        stop_present_thread(s);
    pthread_mutex_lock(&g_lock);
    int err = start_present_thread_locked(s);
    pthread_mutex_unlock(&g_lock);
    pthread_mutex_unlock(&present_ctl_lock);
    if (err != 0) {
        LOGE("远程呈现线程启动失败");
        return JNI_FALSE;
    }
    LOGI("远程目标已接管：guest 直接渲染进编码器 buffer（零拷贝）");
    return JNI_TRUE;
}

static jboolean detach_remote_surface(jlong session_id)
{
    struct session *s = session_get(session_id);
    if (!s)
        return JNI_FALSE;
    pthread_mutex_lock(&g_lock);
    int was_active = s->remote_active;
    s->remote_active = 0;
    ANativeWindow *old = s->remote_window;
    s->remote_window = NULL;
    int was_running = s->present_thread_up;
    pthread_mutex_unlock(&g_lock);

    if (old)
        ANativeWindow_release(old);
    if (!was_active)
        return JNI_TRUE;
    if (was_running) {
        pthread_mutex_lock(&present_ctl_lock);
        stop_present_thread(s);
        pthread_mutex_lock(&g_lock);
        int err = start_present_thread_locked(s);
        pthread_mutex_unlock(&g_lock);
        pthread_mutex_unlock(&present_ctl_lock);
        if (err != 0) {
            LOGE("恢复本地呈现线程失败");
            return JNI_FALSE;
        }
    }
    LOGI("远程目标已释放，回到本地 SurfaceView");
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_com_doro_terminal_shell_wd_WdBridge_nativeAttachRemote(JNIEnv *env, jclass clazz,
                                                            jobject surface, jint width,
                                                            jint height, jint buffer_count,
                                                            jlong session_id)
{
    (void)clazz;
    return attach_remote_surface(env, surface, width, height, buffer_count, session_id);
}

static void read_small(const char *path, char *out, size_t cap)
{
    out[0] = 0;
    int fd = open(path, O_RDONLY | O_CLOEXEC);
    if (fd < 0)
        return;
    ssize_t n = read(fd, out, cap - 1);
    close(fd);
    if (n <= 0) {
        out[0] = 0;
        return;
    }
    out[n] = 0;
    for (char *q = out; *q; q++)
        if (*q == '\n')
            *q = ' ';
}

/*
 * 呈现线程现场：每个 HuskWDPresent 的状态、卡在哪个系统调用、内核等待点。
 * 只有进程自己能读 /proc/self/task/<tid>/syscall（宿主侧 adb 读不到，SELinux 拒），
 * 所以必须由这里导出，否则每次都得猜。
 */
JNIEXPORT jstring JNICALL
Java_com_doro_terminal_shell_wd_WdBridge_nativePresentDiag(JNIEnv *env, jclass clazz,
                                                           jlong session_id)
{
    (void)clazz;
    struct session *s = session_get(session_id);
    char out[4096];
    int off = 0;
    display_ctx *cc = NULL;
    if (s) {
        pthread_mutex_lock(&g_lock);
        cc = s->consumer;
        pthread_mutex_unlock(&g_lock);
    }
    off += snprintf(out + off, sizeof(out) - off,
                    "session=%lld alive=%d spawned=%d gen=%lu up=%d | "
                    "input{sent=%u fail=%u noconsumer=%u fallback=%u q=%d consumer=%d fb=%d} | ",
                    (long long)session_id,
                    s ? s->present_alive : 0,
                    s ? s->present_spawned : 0,
                    s ? s->present_gen : 0UL,
                    s ? s->present_thread_up : 0,
                    s ? s->inq_sent : 0U,
                    s ? s->inq_failed : 0U,
                    s ? s->inq_noconsumer : 0U,
                    s ? s->inq_fallback : 0U,
                    s ? s->inq_count : 0,
                    cc ? 1 : 0, cc ? display_is_fallback(cc) : -1);

    DIR *d = opendir("/proc/self/task");
    if (d) {
        struct dirent *e;
        while ((e = readdir(d)) != NULL) {
            if (off >= (int)sizeof(out) - 220)
                break;
            if (e->d_name[0] == '.')
                continue;
            char path[128], comm[64];
            snprintf(path, sizeof path, "/proc/self/task/%s/comm", e->d_name);
            read_small(path, comm, sizeof comm);
            if (strncmp(comm, "HuskWDPresent", 13) != 0)
                continue;
            char st[300], sc[96], wc[96];
            snprintf(path, sizeof path, "/proc/self/task/%s/stat", e->d_name);
            read_small(path, st, sizeof st);
            snprintf(path, sizeof path, "/proc/self/task/%s/syscall", e->d_name);
            read_small(path, sc, sizeof sc);
            snprintf(path, sizeof path, "/proc/self/task/%s/wchan", e->d_name);
            read_small(path, wc, sizeof wc);
            char state = '?';
            char *rp = strrchr(st, ')');
            if (rp && rp[1] == ' ')
                state = rp[2];
            char sysno[24] = "-";
            if (sc[0]) {
                int k = 0;
                while (sc[k] && sc[k] != ' ' && k < 23) {
                    sysno[k] = sc[k];
                    k++;
                }
                sysno[k] = 0;
            }
            off += snprintf(out + off, sizeof(out) - off, "tid=%s st=%c sys=%s wchan=%s ; ",
                            e->d_name, state, sysno, wc[0] ? wc : "-");
        }
        closedir(d);
    }
    return (*env)->NewStringUTF(env, out);
}

/* 取帧端帧率闸门（由 Kotlin 在 attach 前按编码器 profile 设置）。 */
JNIEXPORT void JNICALL
Java_com_doro_terminal_shell_wd_WdBridge_nativeSetTargetFps(JNIEnv *env, jclass clazz,
                                                             jint fps, jlong session_id)
{
    (void)env; (void)clazz;
    struct session *s = session_get(session_id);
    if (s && fps > 0 && fps <= 240)
        s->target_fps = fps;
    LOGI("取帧帧率上限 -> %d fps session=%lld", s ? s->target_fps : 0, (long long)session_id);
}

JNIEXPORT jboolean JNICALL
Java_com_doro_terminal_shell_wd_WdBridge_nativeDetachRemote(JNIEnv *env, jclass clazz,
                                                             jlong session_id)
{
    (void)env;
    (void)clazz;
    return detach_remote_surface(session_id);
}

JNIEXPORT jboolean JNICALL
Java_com_doro_terminal_shell_wd_WdBridge_nativeListen(JNIEnv *env, jclass clazz,
                                                      jstring sock_path, jint width,
                                                      jint height, jint refresh,
                                                      jlong session_id)
{
    (void)clazz;
    return start_listening(env, sock_path, width, height, refresh, session_id);
}

JNIEXPORT jboolean JNICALL
Java_com_doro_terminal_shell_wd_WdBridge_nativeAttach(JNIEnv *env, jclass clazz,
                                                      jobject surface,
                                                      jboolean host_present,
                                                      jint target_fps,
                                                      jlong session_id)
{
    (void)clazz;
    return attach_surface(env, surface, host_present, target_fps, session_id);
}

JNIEXPORT jboolean JNICALL
Java_com_doro_terminal_shell_wd_WdBridge_nativeDetach(JNIEnv *env, jclass clazz,
                                                       jlong session_id)
{
    (void)env;
    (void)clazz;
    struct session *s = session_get(session_id);
    if (!s)
        return JNI_FALSE;
    stop_present_thread(s);
    pthread_mutex_lock(&g_lock);
    if (s->window) {
        ANativeWindow_release(s->window);
        s->window = NULL;
    }
    pthread_mutex_unlock(&g_lock);
    LOGI("WD 已摘下 SurfaceView（daemon 继续监听）session=%lld", (long long)session_id);
    return JNI_TRUE;
}

/* 桌面缓冲分辨率：与 SurfaceView 的显示尺寸解耦（exact/custom/scaled 时
 * 由 Compose 把 SurfaceView 摆成等比视口，SurfaceFlinger 缩放到该矩形）。 */
JNIEXPORT void JNICALL
Java_com_doro_terminal_shell_wd_WdBridge_nativeSetDesktopSize(JNIEnv *env, jclass clazz,
                                                              jint width, jint height,
                                                              jlong session_id)
{
    (void)env;
    (void)clazz;
    struct session *s = session_get(session_id);
    if (!s || width <= 0 || height <= 0)
        return;
    pthread_mutex_lock(&g_lock);
    s->width = (uint32_t)width;
    s->height = (uint32_t)height;
    pthread_mutex_unlock(&g_lock);
    LOGI("WD 桌面缓冲尺寸设为 %dx%d session=%lld", width, height, (long long)session_id);
}

/* Anland/WD 正规分辨率：guest 缓冲按设置分辨率出图，宿主在 Surface 上按
 * 这个视口等比显示（其余填黑）。BufferQueue 不再负责缩放铺满。 */
JNIEXPORT jboolean JNICALL
Java_com_doro_terminal_shell_wd_WdBridge_nativeSetViewport(JNIEnv *env, jclass clazz,
                                                           jint left, jint top,
                                                           jint right, jint bottom,
                                                           jlong session_id)
{
    (void)env;
    (void)clazz;
    struct session *s = session_get(session_id);
    if (!s)
        return JNI_FALSE;
    int vw = right - left;
    int vh = bottom - top;
    pthread_mutex_lock(&g_lock);
    if (vw > 0 && vh > 0) {
        s->viewport_left = left;
        s->viewport_top = top;
        s->viewport_width = vw;
        s->viewport_height = vh;
    } else {
        s->viewport_left = s->viewport_top = 0;
        s->viewport_width = s->viewport_height = 0;
    }
    pthread_mutex_unlock(&g_lock);
    LOGI("WD 视口 [%d,%d %dx%d]（等比显示，余区填黑）session=%lld", left, top, vw, vh,
         (long long)session_id);
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_com_doro_terminal_shell_wd_WdBridge_nativeStart(JNIEnv *env, jclass clazz,
                                                     jobject surface, jstring sock_path,
                                                     jint width, jint height, jint refresh,
                                                     jlong session_id)
{
    (void)clazz;
    if (!start_listening(env, sock_path, width, height, refresh, session_id))
        return JNI_FALSE;
    return attach_surface(env, surface, JNI_FALSE, refresh, session_id);
}

JNIEXPORT void JNICALL
Java_com_doro_terminal_shell_wd_WdBridge_nativeStop(JNIEnv *env, jclass clazz,
                                                    jlong session_id)
{
    (void)env;
    (void)clazz;
    struct session *s = session_get(session_id);
    if (!s)
        return;
    pthread_mutex_lock(&g_lock);
    s->running = 0;
    pthread_mutex_unlock(&g_lock);
    session_teardown(s);
    LOGI("WD 显示链已停止 session=%lld", (long long)session_id);
}

JNIEXPORT jboolean JNICALL
Java_com_doro_terminal_shell_wd_WdBridge_nativeIsRunning(JNIEnv *env, jclass clazz,
                                                         jlong session_id)
{
    (void)env;
    (void)clazz;
    struct session *s = session_get(session_id);
    return (s && s->running) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_doro_terminal_shell_wd_WdBridge_nativeIsConnected(JNIEnv *env, jclass clazz,
                                                           jlong session_id)
{
    (void)env;
    (void)clazz;
    struct session *s = session_get(session_id);
    return (s && s->connected) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jlong JNICALL
Java_com_doro_terminal_shell_wd_WdBridge_nativeFrameCount(JNIEnv *env, jclass clazz,
                                                          jlong session_id)
{
    (void)env;
    (void)clazz;
    struct session *s = session_get(session_id);
    return s ? (jlong)s->frames : 0LL;
}

JNIEXPORT jint JNICALL
Java_com_doro_terminal_shell_wd_WdBridge_nativeBufferCount(JNIEnv *env, jclass clazz,
                                                           jlong session_id)
{
    (void)env;
    (void)clazz;
    struct session *s = session_get(session_id);
    return s ? s->buf_count : 0;
}

/* ---------------- 输入 ----------------
 *
 * guest 里既没有 /dev/uinput 也没有 /dev/input/*，应用域不可能造字符设备，
 * 所以 Wayland 桌面不能走 libinput。anland 协议自带输入通道：
 *   app(consumer) push_input_event() → daemon → producer → mutter 的
 *   MetaVirtualInputDevice（pointer / keyboard / touchscreen）。
 * 坐标按 **缓冲像素** 传，mutter 侧 map_input_coordinates() 再换成设备坐标。
 * 按键值用 Linux input 码（BTN_LEFT=0x110=272）。
 */
/* ---- 输入发送与网页线程解耦 ----
 *
 * 以前 JNI 就在网页 WebSocket 线程上直接 push_input_event()，而那条路是对 guest
 * 的**阻塞** send：guest 的 producer 有一瞬间没取事件（合成器忙、正在换 buffer），
 * 这个 send 就挂着，网页线程跟着挂 —— 现场就是"鼠标突然断了，画面还在动"，
 * 而且之后再也不恢复（网页线程卡在那一行，后面的输入全排在它后面）。
 *
 * 现在：JNI 只把事件丢进一个有界队列立刻返回；一个专门的写线程按 FIFO 去投。
 * 队列满了丢最旧的（丢一条移动没人看得出来），永远不阻塞调用方。 */
#define INPUT_QUEUE_CAP 512
struct queued_input {
    jlong session_id;
    struct InputEvent ev;
};
static struct queued_input g_inq[INPUT_QUEUE_CAP];
static pthread_mutex_t g_inq_lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t g_inq_cond = PTHREAD_COND_INITIALIZER;
static int g_inq_started;
static int g_inq_head, g_inq_tail, g_inq_count;
static unsigned g_inq_dropped;

static void *input_writer_main(void *arg)
{
    (void)arg;
    for (;;) {
        struct queued_input qi;
        pthread_mutex_lock(&g_inq_lock);
        while (g_inq_count == 0) {
            struct timespec ts;
            clock_gettime(CLOCK_REALTIME, &ts);
            ts.tv_sec += 1;
            pthread_cond_timedwait(&g_inq_cond, &g_inq_lock, &ts);
        }
        qi = g_inq[g_inq_head];
        g_inq_head = (g_inq_head + 1) % INPUT_QUEUE_CAP;
        g_inq_count--;
        pthread_mutex_unlock(&g_inq_lock);

        struct session *s = session_get(qi.session_id);
        display_ctx *ctx = NULL;
        int running = 0;
        if (s) {
            pthread_mutex_lock(&g_lock);
            ctx = s->consumer;
            running = s->running;
            pthread_mutex_unlock(&g_lock);
        }
        if (!s || !ctx || !running) {
            if (s)
                __sync_add_and_fetch(&s->inq_noconsumer, 1);
            continue;
        }
        if (display_is_fallback(ctx)) {
            __sync_add_and_fetch(&s->inq_fallback, 1);
            continue;
        }

        int rc = push_input_event(ctx, &qi.ev);
        unsigned sent = __sync_add_and_fetch(&s->inq_sent, 1);
        if (rc < 0) {
            unsigned failed = __sync_add_and_fetch(&s->inq_failed, 1);
            if ((failed % 120) == 0)
                LOGE("输入发送失败 session=%lld（guest 未取走），累计 %u",
                     (long long)s->session_id, failed);
        } else if (sent % 120 == 0) {
            if (qi.ev.type == INPUT_TYPE_POINTER_MOTION)
                LOGI("输入 session=%lld type=%u xy=%.1f,%.1f", (long long)s->session_id,
                     qi.ev.type, (double)qi.ev.pointer_motion.x, (double)qi.ev.pointer_motion.y);
            else
                LOGI("输入 session=%lld type=%u", (long long)s->session_id, qi.ev.type);
        }
    }
    return NULL;
}

static void ensure_input_writer(void)
{
    pthread_mutex_lock(&g_inq_lock);
    if (!g_inq_started) {
        pthread_t thread;
        if (pthread_create(&thread, NULL, input_writer_main, NULL) == 0) {
            pthread_detach(thread);
            g_inq_started = 1;
        }
    }
    pthread_mutex_unlock(&g_inq_lock);
}

static int push_ev(struct InputEvent *ev, jlong session_id)
{
    ensure_input_writer();
    pthread_mutex_lock(&g_inq_lock);
    if (g_inq_count == INPUT_QUEUE_CAP) {
        g_inq_head = (g_inq_head + 1) % INPUT_QUEUE_CAP;
        g_inq_count--;
        if (g_inq_dropped++ % 120 == 0)
            LOGE("输入队列满，丢最旧事件（累计 %u）", g_inq_dropped);
    }
    g_inq[g_inq_tail].session_id = session_id;
    g_inq[g_inq_tail].ev = *ev;
    g_inq_tail = (g_inq_tail + 1) % INPUT_QUEUE_CAP;
    g_inq_count++;
    pthread_cond_signal(&g_inq_cond);
    pthread_mutex_unlock(&g_inq_lock);
    return 0;
}

JNIEXPORT jint JNICALL
Java_com_doro_terminal_shell_wd_WdBridge_nativePointerMotion(JNIEnv *env, jclass clazz,
                                                             jfloat x, jfloat y,
                                                             jfloat dx, jfloat dy,
                                                             jlong session_id)
{
    (void)env; (void)clazz;
    struct InputEvent ev;
    memset(&ev, 0, sizeof(ev));
    ev.type = INPUT_TYPE_POINTER_MOTION;
    ev.pointer_motion.x = x;
    ev.pointer_motion.y = y;
    ev.pointer_motion.dx = dx;
    ev.pointer_motion.dy = dy;
    return push_ev(&ev, session_id);
}

JNIEXPORT jint JNICALL
Java_com_doro_terminal_shell_wd_WdBridge_nativePointerButton(JNIEnv *env, jclass clazz,
                                                             jint button, jboolean pressed,
                                                             jlong session_id)
{
    (void)env; (void)clazz;
    struct InputEvent ev;
    memset(&ev, 0, sizeof(ev));
    ev.type = INPUT_TYPE_POINTER_BUTTON;
    ev.pointer_button.button = (uint32_t)button;
    ev.pointer_button.pressed = pressed ? 1 : 0;
    return push_ev(&ev, session_id);
}

JNIEXPORT jint JNICALL
Java_com_doro_terminal_shell_wd_WdBridge_nativePointerAxis(JNIEnv *env, jclass clazz,
                                                           jint axis, jfloat value,
                                                           jint discrete, jlong session_id)
{
    (void)env; (void)clazz;
    struct InputEvent ev;
    memset(&ev, 0, sizeof(ev));
    ev.type = INPUT_TYPE_POINTER_AXIS;
    ev.pointer_axis.axis = (uint32_t)axis;
    ev.pointer_axis.value = value;
    ev.pointer_axis.discrete = (int32_t)discrete;
    return push_ev(&ev, session_id);
}

JNIEXPORT jint JNICALL
Java_com_doro_terminal_shell_wd_WdBridge_nativeTouch(JNIEnv *env, jclass clazz,
                                                     jint action, jfloat x, jfloat y,
                                                     jint pointer_id, jlong session_id)
{
    (void)env; (void)clazz;
    struct InputEvent ev;
    memset(&ev, 0, sizeof(ev));
    ev.type = INPUT_TYPE_TOUCH;
    ev.touch.action = action;
    ev.touch.x = x;
    ev.touch.y = y;
    ev.touch.pointer_id = pointer_id;
    return push_ev(&ev, session_id);
}

JNIEXPORT jint JNICALL
Java_com_doro_terminal_shell_wd_WdBridge_nativeTouchFrame(JNIEnv *env, jclass clazz,
                                                          jlong session_id)
{
    (void)env; (void)clazz;
    struct InputEvent ev;
    memset(&ev, 0, sizeof(ev));
    ev.type = INPUT_TYPE_TOUCH_FRAME;
    return push_ev(&ev, session_id);
}

JNIEXPORT jint JNICALL
Java_com_doro_terminal_shell_wd_WdBridge_nativeKey(JNIEnv *env, jclass clazz,
                                                   jint action, jint keycode,
                                                   jlong session_id)
{
    (void)env; (void)clazz;
    struct InputEvent ev;
    memset(&ev, 0, sizeof(ev));
    ev.type = INPUT_TYPE_KEY;
    ev.key.action = action;
    ev.key.keycode = keycode;
    return push_ev(&ev, session_id);
}

JNIEXPORT void JNICALL
Java_com_doro_terminal_shell_wd_WdBridge_nativeSetClipboardTarget(JNIEnv *env, jclass clazz,
                                                                 jobject target,
                                                                 jlong session_id)
{
    (void)clazz;
    if (g_jvm == NULL)
        (*env)->GetJavaVM(env, &g_jvm);
    struct session *s = session_get(session_id);
    if (!s)
        return;

    pthread_mutex_lock(&s->clip_lock);
    if (s->clip_target) {
        (*env)->DeleteGlobalRef(env, s->clip_target);
        s->clip_target = NULL;
    }
    s->clip_set = NULL;
    if (target) {
        jclass cls = (*env)->GetObjectClass(env, target);
        jmethodID mid = (*env)->GetMethodID(env, cls, "nativeSetClipboardText", "(Ljava/lang/String;)V");
        if (mid) {
            s->clip_target = (*env)->NewGlobalRef(env, target);
            s->clip_set = mid;
            LOGI("剪贴板回调目标已注册 session=%lld", (long long)session_id);
        } else {
            LOGE("nativeSetClipboardText 方法未找到");
        }
        (*env)->DeleteLocalRef(env, cls);
    }
    pthread_mutex_unlock(&s->clip_lock);
}

static display_ctx *session_consumer_snapshot(struct session *s)
{
    if (!s)
        return NULL;
    display_ctx *ctx;
    pthread_mutex_lock(&g_lock);
    ctx = s->consumer;
    pthread_mutex_unlock(&g_lock);
    return ctx;
}

JNIEXPORT jint JNICALL
Java_com_doro_terminal_shell_wd_WdBridge_nativeSendClipboard(JNIEnv *env, jclass clazz,
                                                            jbyteArray data,
                                                            jlong session_id)
{
    (void)clazz;
    struct session *s = session_get(session_id);
    display_ctx *ctx = session_consumer_snapshot(s);
    if (!ctx || !data)
        return -1;

    jsize len = (*env)->GetArrayLength(env, data);
    if (len <= 0)
        return -1;

    char *buf = (char *) malloc((size_t) len);
    if (!buf)
        return -1;
    (*env)->GetByteArrayRegion(env, data, 0, len, (jbyte *) buf);

    struct InputEvent ev = {
        .type = INPUT_TYPE_CLIPBOARD,
        .clipboard = { .size = (uint32_t) len },
    };
    int r = push_input_event_with_length(ctx, &ev, buf, (size_t) len);
    free(buf);
    LOGI("剪贴板：安卓 → 桌面 %d 字节 ret=%d session=%lld", (int) len, r,
         (long long)session_id);
    return r == 0 ? 0 : -1;
}

JNIEXPORT jint JNICALL
Java_com_doro_terminal_shell_wd_WdBridge_nativeTextInput(JNIEnv *env, jclass clazz,
                                                         jbyteArray data,
                                                         jlong session_id)
{
    (void)clazz;
    struct session *s = session_get(session_id);
    display_ctx *ctx = session_consumer_snapshot(s);
    if (!ctx || !data)
        return -1;

    jsize len = (*env)->GetArrayLength(env, data);
    if (len <= 0)
        return -1;

    char *buf = (char *) malloc((size_t) len);
    if (!buf)
        return -1;
    (*env)->GetByteArrayRegion(env, data, 0, len, (jbyte *) buf);

    struct InputEvent ev = {
        .type = INPUT_TYPE_TEXT_INPUT,
        .text_input = { .size = (uint32_t) len },
    };
    int r = push_input_event_with_length(ctx, &ev, buf, (size_t) len);
    free(buf);
    return r == 0 ? 0 : -1;
}
