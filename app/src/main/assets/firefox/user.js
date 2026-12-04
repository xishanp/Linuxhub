// LinuxHub 产品浏览器预置。只在 profile 首次生成时写入，用户改过的设置不覆盖。
user_pref("toolkit.legacyUserProfileCustomizations.stylesheets", true);
user_pref("termsofuse.bypassNotification", true);
user_pref("browser.aboutwelcome.enabled", false);
user_pref("trailhead.firstrun.didSeeAboutWelcome", true);
user_pref("browser.shell.checkDefaultBrowser", false);
user_pref("browser.tabs.warnOnClose", false);
user_pref("datareporting.policy.dataSubmissionEnabled", false);
user_pref("datareporting.healthreport.uploadEnabled", false);
user_pref("app.update.enabled", false);
user_pref("app.update.auto", false);
user_pref("app.update.background.enabled", false);
user_pref("browser.startup.homepage", "https://www.baidu.com");
user_pref("browser.newtabpage.activity-stream.showSponsored", false);
user_pref("browser.newtabpage.activity-stream.showSponsoredTopSites", false);
user_pref("intl.locale.requested", "zh-CN");
user_pref("intl.accept_languages", "zh-CN,zh,en-US,en");

// 容器里没有内核侧沙箱可用：Firefox 自己的 seccomp 策略会在 husk 的 syscall
// 转发上撞死子进程，表现为子进程 SIGSYS（signal 31）退出，播放器/解码器
// 直接建不起来。Guest 侧隔离由 husk 的 rootfs 边界承担，这里全关。
user_pref("security.sandbox.content.level", 0);
user_pref("security.sandbox.rdd.level", 0);
user_pref("security.sandbox.socket.level", 0);
user_pref("security.sandbox.gpu.level", 0);

// 媒体解码进程：Firefox 会把解码塞进 Utility 进程，这个进程在当前环境里
// 起来就被 SIGSYS 打死，报「Couldn't create decoder in Utility Generic process」。
// 关掉远程解码与 Utility 通道，音频允许在内容进程内解码，全部走 libmozavcodec。
user_pref("media.rdd-process.enabled", false);
user_pref("media.rdd-ffmpeg.enabled", false);
user_pref("media.utility-process.enabled", false);
user_pref("media.allow-audio-non-utility", true);
user_pref("media.cubeb.sandbox", false);

// 本机没有可用的硬件视频解码：Turnip 不带 VK 视频解码扩展、也没有 VAAPI 驱动
// （实测 `gfxtest vulkan -d /dev/dri/renderD128` → VULKAN_SUPPORTED FALSE，`gfxtest vaapi` 空）。
// 所有视频都是软解，而 AV1(dav1d) 是软解里最贵的一条，1080p 上会周期性漏帧 —— 现场表现
// 就是「画面/音频每隔几秒顿一下」。关掉 AV1 后站点回落到 H.264/VP9，软解成本大幅下降。
// 真机验证：H.264 视频可正常播放到底（0:10/0:10），无花屏。
user_pref("media.av1.enabled", false);
