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
| `core` (کنترل تطبیقی، Chunk، ChunkPlan) | ✅ kotlinc داخل سندباکس + `gradle :core:test` در CI |
| `app/net` و `app/engine` | ✅ تایپ‌چک با استاب + کامپایل کامل در CI |
| `app/service`, `app/data`, `app/ui` | ✅ در CI با Android SDK واقعی کامپایل شدند (Room/KSP و Compose هم) |
| APK دیباگ | ✅ در GitHub Actions ساخته می‌شود (artifact: `idm-debug-apk`) |
| اجرا روی دستگاه واقعی | ⛔ هنوز انجام نشده — اولین نصب با شما |

## گرفتن APK بدون بیلد محلی

از صفحهٔ Actions همین ریپو → workflow **android** → آخرین اجرای موفق → پایین صفحه،
بخش **Artifacts** → `idm-debug-apk`. (APK امضای debug دارد و روی هر گوشی نصب می‌شود.)

برای ساخت یک pre-release با APK قابل دانلود، پیام کامیت را با `[release]` تمام کنید؛
workflow خودش release می‌سازد.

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
| `app/.../data/*` | Room (صف + جدول قطعه‌ها به‌عنوان ژورنال)، `MediaPublisher`، `FileNames` |
| `app/.../service/DownloadService.kt` | Foreground Service نوع `dataSync` + WakeLock/WifiLock |
| `app/.../ui/*` | Compose: لیست دانلودها، افزودن لینک، لغو/حذف |

## ارتقا از نسخهٔ قبلی

نسخهٔ اسکیمای Room به ۲ رسیده (`uri`, `mimeType`). تا پیش از ۱.۰ از
`fallbackToDestructiveMigration()` استفاده می‌شود، یعنی با نصب APK جدید جدول دانلودها خالی
می‌شود و باید لینک را دوباره اضافه کنید — فایل‌های قبلی در حافظهٔ خصوصی اپ می‌مانند.

## پایان دانلود: فایل کجا می‌رود؟

موتور در `filesDir/downloads` (خصوصی، برای resume) می‌نویسد و در پایان:

* **Android 10+**: فایل به `MediaStore.Downloads` منتقل می‌شود (`Downloads/` عمومی، با
  `IS_PENDING` تا نیمه‌کاره دیده نشود) → در فایل‌منیجر و پخش‌کننده‌ها دیده و باز می‌شود.
* **Android 8/9**: به `getExternalFilesDir(DIRECTORY_DOWNLOADS)` منتقل و با `FileProvider`
  باز می‌شود.

دکمهٔ **Open** در لیست، با `ACTION_VIEW` و همان `content://` باز می‌کند.

نام فایل هم URL-decode می‌شود (`Garsha%20Rezai.mp3` → `Garsha Rezai.mp3`) و کاراکترهای
غیرمجاز حذف می‌شوند.

## اندازه‌گیری سرعت در خود اپ

هر ردیف پس از پایان دانلود این‌ها را نگه می‌دارد و نشان می‌دهد:

* `averageBps` — میانگین سرعت واقعی همان دانلود
* `peakConnections` — بیشترین اتصال هم‌زمان
* `fallbackReason` — اگر سرور موازی‌کاری را رد کرده باشد (۴۲۹/۴۰۳) یا Range نداشته باشد
* `elapsedMillis` — کرنومتر: مدت واقعیِ همان دانلود (حین دانلود زنده می‌شمارد، بعد از پایان ثابت می‌ماند)

پس مقایسه با ADM دیگر «حس» نیست: عدد میانگین، تعداد اتصال و زمان صرف‌شده را می‌شود
ردیف‌به‌ردیف دید و دقیقاً مثل کرنومتر ADM (`00:07`) با آن مقایسه کرد.

روی ۴۲۹/۴۰۳ هم دیگر به یک اتصال سقوط نمی‌کنیم: نردبان `۸ → ۴ → ۲ → ۱` با احترام به
`Retry-After` (حداکثر ۱۰ ثانیه انتظار).

## تست‌ها

```bash
cd android && gradle :app:testDebugUnitTest   # ۱۵ تست روی JVM، بدون گوشی
```

`src/test` یک `RangeServer` دارد که مثل سرورهای واقعی رفتار می‌کند: ۲۰۶ با Range، ۲۰۰ بدون
Range، سروری که به Range دروغ می‌گوید، throttle هر اتصال، قطع وسط بدنه، ۴۲۹ با `Retry-After`،
و پاسخ chunked بدون طول. سناریوهایی که پوشش می‌دهند: دانلود کامل، سرور بدون Range، دروغ‌گو،
طول نامشخص، ادامه بعد از مرگ سوکت، عوض‌شدن ETag، نردبان ۴۲۹، اتمام نردبان، و نبود فضا.

موتور از `android.util.Log` جدا شده (`EngineLog`) تا در JVM تست‌پذیر باشد؛ در تولید همان
`adb logcat -s IDM` را می‌دهد.

## کارهای بعدی

فهرست شماره‌دار در [`../docs/BACKLOG.md`](../docs/BACKLOG.md).

## نوار پیشرفتِ تکه‌تکه

هنگام دانلود، ژورنالِ تکه‌ها (که برای ادامه‌دادن لازم است) هم‌زمان برای رسم استفاده می‌شود:
هر تکه یک بلوک است، پهنای بلوک به اندازه‌ی بایت‌هایش و پُرش به اندازه‌ی پیشرفتش. این همان چیزی
است که در ADM به شکل بلوک‌های سبز دیده می‌شود و حالا ثابت می‌کند چند اتصال واقعاً هم‌زمان کار می‌کنند.
نوشتن ژورنال در یک تراکنش انجام می‌شود، وگرنه نوار دو بار در ثانیه چشمک می‌زد.

## مهاجرت دیتابیس

نسخه ۳ → ۴ (کرنومتر و سرعت لحظه‌ای) با `Migration` واقعی و `ALTER TABLE ADD COLUMN` انجام می‌شود،
پس تاریخچه پاک نمی‌شود. فقط برای جهش‌های ناشناخته‌ی نسخه‌ها `fallbackToDestructiveMigration` فعال است.

## کارهای باقی‌مانده در فاز ۱ و ۲

1. **تست موتور با MockWebServer** (وابستگی‌اش در `libs.versions.toml` هست): ۲۰۶/۲۰۰/۴۲۹، ETag، قطع اتصال.
2. **ذخیره در MediaStore** به‌جای `filesDir/downloads` (فاز ۳) + SAF برای پوشهٔ دلخواه.
3. **share intent** برای گرفتن لینک از مرورگر (فاز ۳).
4. **pause/resume پایدار**: الان cancel یعنی توقف؛ افزودن pause که سرویس را نگه دارد.
5. **سیاست شبکه**: توقف روی دادهٔ همراه برای فایل‌های بزرگ (`NetworkPolicy` آماده است).
6. **UI سرعت/ETA زنده**: `DownloadProgress` سرعت دارد؛ جدول Room آن را ذخیره نمی‌کند.

> نکته: بیلد CI سبز است، اما «کامپایل می‌شود» با «روی دستگاه درست کار می‌کند» یکی نیست.
> اولین نقاطی که باید روی گوشی بررسی شوند: مجوز نوتیفیکیشن (Android 13+)، رفتار سرویس
> `dataSync` روی Android 14، و اینکه فایل نهایی پس از rename در `filesDir/downloads` دیده شود.
