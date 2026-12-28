/*
 * guest 侧 gbm 的缓冲来源。
 *
 * guest 里没有 DRM 节点，Mali/kbase 又只接受 gralloc 分配的 dma-buf 做导入
 * （memfd 导入直接 ENOMEM），所以 Chromium 每个窗口要的缓冲只能由这里分配：
 * 用 AHardwareBuffer_allocate 拿一块 gralloc 缓冲，把像素 dma-buf 的 fd 通过
 * SCM_RIGHTS 交给 guest 的 libgbm-husk.so。像素全程不进 CPU。
 *
 * 协议（与 guest 的 gbm-husk.c 对应，一行请求一行回应，fd 随回应带回）：
 *   guest -> host : "ALLOC <width> <height> <ahb_format>\n"
 *   host -> guest : "OK <width> <height> <stride> <modifier>\n" + 1 个 fd
 *   失败          : "ERR <原因>\n"
 */
#define LOG_TAG "HuskGbmAlloc"

#include <android/hardware_buffer.h>
#include <android/log.h>
#include <errno.h>
#include <fcntl.h>
#include <pthread.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <dlfcn.h>
#include <sys/un.h>
#include <unistd.h>

/* NDK 头里没有 native_handle_t，这里按 bionic 的公开布局声明；只读 numFds/data。 */
typedef struct {
  int version;
  int numFds;
  int numInts;
  int data[];
} husk_native_handle_t;

extern const husk_native_handle_t *AHardwareBuffer_getNativeHandle(const AHardwareBuffer *buffer);

/* AHardwareBuffer_lockPlanes 是 API 29 才有，按 dlsym 取，取不到就按宽算 stride。 */
typedef struct {
  void *data;
  uint32_t pixelStride;
  uint32_t rowStride;
  uint32_t pad0;
  uint32_t pad1;
} husk_ahb_plane;

typedef struct {
  uint32_t planeCount;
  husk_ahb_plane planes[4];
} husk_ahb_planes;

typedef int (*lock_planes_fn)(AHardwareBuffer *, uint64_t, int32_t, const void *, husk_ahb_planes *,
                              int32_t *);
typedef int (*unlock_fn)(AHardwareBuffer *, int32_t *);

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

#define GBM_SOCK_NAME "linuxhub-gbm"
#define MAX_LIVE_BUFS 32

struct live_buf {
  AHardwareBuffer *ahb;
  uint32_t width, height;
};

static pthread_once_t g_once = PTHREAD_ONCE_INIT;
static int g_started;

/*
 * MTK gralloc 的 handle 里有多个 fd：data[0] 是 anon_inode:gralloc_extra
 * （size 0），像素 dma-buf 在 data[1]；高通只有一个，data[0] 就是像素。
 * 按 /proc/self/fd/N 的 readlink 认 /dmabuf 前缀，认不到再退到 data[1]、data[0]。
 */
static int pixel_fd_of(const husk_native_handle_t *h) {
  if (!h || h->numFds <= 0) return -1;
  int candidates[MAX_LIVE_BUFS] = {0};
  int n = 0;
  for (int i = 0; i < h->numFds && i < 4; i++) candidates[n++] = h->data[i];
  for (int i = 0; i < n; i++) {
    char path[64], link[256];
    snprintf(path, sizeof path, "/proc/self/fd/%d", candidates[i]);
    ssize_t len = readlink(path, link, sizeof link - 1);
    if (len <= 0) continue;
    link[len] = '\0';
    if (strncmp(link, "/dmabuf", 7) == 0) return candidates[i];
  }
  if (h->numFds > 1) return h->data[1];
  return h->data[0];
}

static lock_planes_fn g_lock_planes;
static unlock_fn g_unlock;
static pthread_once_t g_planes_once = PTHREAD_ONCE_INIT;

static void resolve_planes_fns(void) {
  g_lock_planes = (lock_planes_fn)dlsym(RTLD_DEFAULT, "AHardwareBuffer_lockPlanes");
  g_unlock = (unlock_fn)dlsym(RTLD_DEFAULT, "AHardwareBuffer_unlock");
}

static uint32_t stride_of(AHardwareBuffer *ahb, uint32_t width) {
  pthread_once(&g_planes_once, resolve_planes_fns);
  lock_planes_fn lock_planes = g_lock_planes;
  unlock_fn unlock = g_unlock;
  if (lock_planes && unlock) {
    husk_ahb_planes planes;
    memset(&planes, 0, sizeof planes);
    int32_t bytes_per_pixel = 0, bytes_per_stride = 0;
    if (lock_planes(ahb, AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN, -1, NULL, &planes,
                    &bytes_per_stride) == 0) {
      uint32_t stride = planes.planeCount > 0 ? planes.planes[0].rowStride : 0;
      unlock(ahb, NULL);
      (void)bytes_per_pixel;
      if (stride) return stride;
    }
  }
  return width * 4;
}

static int send_with_fd(int sock, const char *text, int fd) {
  struct iovec iov = {.iov_base = (void *)text, .iov_len = strlen(text)};
  char cbuf[CMSG_SPACE(sizeof(int))];
  struct msghdr msg;
  memset(&msg, 0, sizeof msg);
  msg.msg_iov = &iov;
  msg.msg_iovlen = 1;
  if (fd >= 0) {
    memset(cbuf, 0, sizeof cbuf);
    msg.msg_control = cbuf;
    msg.msg_controllen = sizeof cbuf;
    struct cmsghdr *c = CMSG_FIRSTHDR(&msg);
    c->cmsg_level = SOL_SOCKET;
    c->cmsg_type = SCM_RIGHTS;
    c->cmsg_len = CMSG_LEN(sizeof(int));
    memcpy(CMSG_DATA(c), &fd, sizeof(int));
  }
  return (int)sendmsg(sock, &msg, 0);
}

static void bufs_push(struct live_buf *bufs, int *count, AHardwareBuffer *ahb, uint32_t w, uint32_t h) {
  if (*count >= MAX_LIVE_BUFS) {
    /* 丢最老的一块，避免长跑把显存吃光 */
    AHardwareBuffer_release(bufs[0].ahb);
    memmove(bufs, bufs + 1, sizeof(struct live_buf) * (size_t)(MAX_LIVE_BUFS - 1));
    (*count)--;
  }
  bufs[*count].ahb = ahb;
  bufs[*count].width = w;
  bufs[*count].height = h;
  (*count)++;
}

static void serve_client(int sock) {
  struct live_buf bufs[MAX_LIVE_BUFS];
  int nbufs = 0;
  char line[256];
  size_t used = 0;

  for (;;) {
    ssize_t n = recv(sock, line + used, sizeof line - 1 - used, 0);
    if (n <= 0) break;
    used += (size_t)n;
    line[used] = '\0';
    char *nl;
    while ((nl = strchr(line, '\n')) != NULL) {
      *nl = '\0';
      unsigned w = 0, h = 0;
      int fmt = 2;
      if (sscanf(line, "ALLOC %u %u %d", &w, &h, &fmt) == 3 && w > 0 && h > 0) {
        AHardwareBuffer_Desc desc;
        memset(&desc, 0, sizeof desc);
        desc.width = w;
        desc.height = h;
        desc.layers = 1;
        desc.format = (uint32_t)fmt;
        desc.usage = AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE |
                     AHARDWAREBUFFER_USAGE_GPU_FRAMEBUFFER |
                     AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN |
                     AHARDWAREBUFFER_USAGE_CPU_WRITE_OFTEN;
        AHardwareBuffer *ahb = NULL;
        int rc = AHardwareBuffer_allocate(&desc, &ahb);
        if (rc != 0 || !ahb) {
          LOGE("allocate %ux%u fmt %d failed rc=%d", w, h, fmt, rc);
          send_with_fd(sock, "ERR allocate\n", -1);
        } else {
          const husk_native_handle_t *hnd = AHardwareBuffer_getNativeHandle(ahb);
          int raw = pixel_fd_of(hnd);
          int dupfd = raw >= 0 ? fcntl(raw, F_DUPFD_CLOEXEC, 0) : -1;
          if (dupfd < 0) {
            LOGE("no pixel fd for %ux%u (numFds=%d)", w, h, hnd ? hnd->numFds : -1);
            AHardwareBuffer_release(ahb);
            send_with_fd(sock, "ERR nofd\n", -1);
          } else {
            uint32_t stride = stride_of(ahb, w);
            char resp[192];
            snprintf(resp, sizeof resp, "OK %u %u %u %llu\n", w, h, stride, 0ULL);
            if (send_with_fd(sock, resp, dupfd) < 0) {
              LOGE("send fd failed: %s", strerror(errno));
              close(dupfd);
              AHardwareBuffer_release(ahb);
            } else {
              close(dupfd);
              bufs_push(bufs, &nbufs, ahb, w, h);
              LOGI("alloc %ux%u fmt %d stride %u ok (live=%d)", w, h, fmt, stride, nbufs);
            }
          }
        }
      } else {
        LOGW("bad request: %s", line);
        send_with_fd(sock, "ERR request\n", -1);
      }
      size_t rest = used - (size_t)(nl + 1 - line);
      memmove(line, nl + 1, rest);
      used = rest;
      line[used] = '\0';
    }
    if (used >= sizeof line - 1) used = 0;
  }

  for (int i = 0; i < nbufs; i++) AHardwareBuffer_release(bufs[i].ahb);
  close(sock);
  LOGI("client gone, released %d buffers", nbufs);
}

/* 每个连接一条独立线程：panvk 会同时持有多条到 @linuxhub-gbm 的连接，
 * 串行 serve_client 会让后来的连接一直排队，recvmsg 永久阻塞。 */
static void *client_thread(void *arg) {
  int sock = (int)(intptr_t)arg;
  serve_client(sock);
  return NULL;
}

static void *server_thread(void *arg) {
  (void)arg;
  int s = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
  if (s < 0) {
    LOGE("socket: %s", strerror(errno));
    return NULL;
  }
  struct sockaddr_un addr;
  memset(&addr, 0, sizeof addr);
  addr.sun_family = AF_UNIX;
  addr.sun_path[0] = '\0';
  memcpy(addr.sun_path + 1, GBM_SOCK_NAME, strlen(GBM_SOCK_NAME));
  socklen_t len = (socklen_t)(offsetof(struct sockaddr_un, sun_path) + 1 + strlen(GBM_SOCK_NAME));
  if (bind(s, (struct sockaddr *)&addr, len) != 0) {
    LOGE("bind @%s: %s", GBM_SOCK_NAME, strerror(errno));
    close(s);
    return NULL;
  }
  if (listen(s, 4) != 0) {
    LOGE("listen: %s", strerror(errno));
    close(s);
    return NULL;
  }
  LOGI("gbm allocator listening on @%s", GBM_SOCK_NAME);
  for (;;) {
    int c = accept4(s, NULL, NULL, SOCK_CLOEXEC);
    if (c < 0) {
      if (errno == EINTR) continue;
      LOGE("accept: %s", strerror(errno));
      break;
    }
    LOGI("guest connected");
    pthread_t ct;
    if (pthread_create(&ct, NULL, client_thread, (void *)(intptr_t)c) != 0) {
      LOGE("client thread failed: %s", strerror(errno));
      close(c);
      continue;
    }
    pthread_detach(ct);
  }
  close(s);
  return NULL;
}

static void start_once(void) {
  pthread_t t;
  if (pthread_create(&t, NULL, server_thread, NULL) != 0) {
    LOGE("pthread_create failed");
    return;
  }
  pthread_detach(t);
  g_started = 1;
}

int husk_gbm_alloc_start(void) { return pthread_once(&g_once, start_once) == 0 && g_started; }
