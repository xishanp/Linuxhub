/* bionic 的 memfd_create() 声明从 API 30 才公开，而本 APK 的 minSdk 更低。
 * 内核 4.6+ 都有这个系统调用，这里直接用 syscall 兜一层，避免改动 vendor 源码。 */
#pragma once
#include <sys/syscall.h>
#include <unistd.h>

#if defined(__ANDROID__) && (!defined(__ANDROID_API__) || __ANDROID_API__ < 30)
static inline int husk_memfd_create(const char *name, unsigned int flags)
{
    return (int) syscall(__NR_memfd_create, name, flags);
}
#define memfd_create husk_memfd_create
#endif
