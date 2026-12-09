# ماژول اندروید — اسکلت فاز ۱

این پوشه پروژهٔ اندروید است: Kotlin + Compose + OkHttp + Room + ForegroundService.
ساختار و منطق آن پورت مستقیم هستهٔ مرجع (`core/` در ریشهٔ ریپو) است.

```
android/
├── core/      ماژول Kotlin/JVM خالص (بدون اندروید) — منطق کنترل و قطعه‌بندی
├── app/       اپ اندروید: شبکه، موتور، سرویس، Room، UI
└── tooling/   استاب‌های فقط-کامپایل برای تایپ‌چک آفلاین (در بیلد اپ نیست)
```

## چه چیزی تأیید شده و چه چیزی نه

| بخش | وضعیت |
|---|---|
| `core` (کنترل تطبیقی، Chunk، ChunkPlan) | ✅ همین‌جا با kotlinc کامپایل و ۳۷ چک اجرا شد (`scripts/verify-core.sh`) |
| `app/net` و `app/engine` (موتور، صف، FileSink) | ✅ با استاب‌های OkHttp/coroutines تایپ‌چک شد (`scripts/typecheck-engine.sh`) |
| `app/service`, `app/data`, `app/ui` | ⚠️ فقط پارس شده؛ بیلد واقعی نیاز به Android SDK + Google Maven دارد که در این محیط بسته است |
| APK / اجرا روی دستگاه | ⛔ اینجا انجام نشده |

## بیلد کردن (روی سیستم خودتان)

پیش‌نیاز: Android Studio (Ladybug یا جدیدتر)، JDK 17+، SDK 35.

```bash
cd android
# اگر Gradle Wrapper ندارید (این ریپو در محیط بدون دسترسی به Gradle ساخته شد):
gradle wrapper --gradle-version 8.9

./gradlew :core:test        # تست‌های JUnit منطق خالص
./gradlew :app:assembleDebug
```

اگر Android Studio پروژه را باز کرد، خودش Gradle را هماهنگ می‌کند؛ `local.properties` با
`sdk.dir=...` لازم است.

## نقشهٔ کد

| فایل | کار |
|---|---|
| `core/.../AdaptiveConcurrencyController.kt` | تصمیم تعداد اتصال (hill-climb + AIMD)، بدون I/O و بدون ساعت |
| `core/.../Chunk.kt` | بازهٔ بایت + progress + تقسیم زندهٔ قطعه |
| `core/.../ChunkPlan.kt` | تقسیم فایل، حداقل اندازهٔ قطعه، محدودیت فایل‌های کوچک |
| `core/.../Models.kt` | `ProbeInfo`، `DownloadProgress`، `DownloadResult`، `Journal` |
| `app/.../net/HttpSource.kt` | probe و Range با OkHttp (pool و TLS مشترک) |
| `app/.../engine/ChunkScheduler.kt` | صف قطعه‌ها + work stealing |
| `app/.../engine/FileSink.kt` | نوشتن موقعیتی با `FileChannel` (بدون seek race) |
| `app/.../engine/DownloadEngine.kt` | ارکستراسیون: probe، resume، کارگرها، ژورنال، fallback ۴۲۹ |
| `app/.../data/*` | Room (صف + جدول قطعه‌ها به‌عنوان ژورنال) |
| `app/.../service/DownloadService.kt` | Foreground Service نوع `dataSync` + WakeLock/WifiLock |
| `app/.../ui/*` | Compose: لیست دانلودها، افزودن لینک، لغو/حذف |

## کارهای باقی‌مانده در فاز ۱ و ۲

1. **تست موتور با MockWebServer** (وابستگی‌اش در `libs.versions.toml` هست): ۲۰۶/۲۰۰/۴۲۹، ETag، قطع اتصال.
2. **ذخیره در MediaStore** به‌جای `filesDir/downloads` (فاز ۳) + SAF برای پوشهٔ دلخواه.
3. **share intent** برای گرفتن لینک از مرورگر (فاز ۳).
4. **pause/resume پایدار**: الان cancel یعنی توقف؛ افزودن pause که سرویس را نگه دارد.
5. **سیاست شبکه**: توقف روی دادهٔ همراه برای فایل‌های بزرگ (`NetworkPolicy` آماده است).
6. **UI سرعت/ETA زنده**: `DownloadProgress` سرعت دارد؛ جدول Room آن را ذخیره نمی‌کند.

> نکتهٔ مهم: هیچ‌کدام از کدهای `service/data/ui` در این محیط کامپایل نشده‌اند. اولین بیلد
> ممکن است چند خطای کوچک (import/نسخهٔ API) داشته باشد؛ لطفاً خروجی بیلد را بفرستید تا
> همان‌جا درستش کنم.
