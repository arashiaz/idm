# idm — دانلودمنیجر تطبیقی (هستهٔ مرجع + اپ اندروید)

[![android](https://github.com/arashiaz/idm/actions/workflows/android-build.yml/badge.svg?branch=arena/adf17a2a-idm)](https://github.com/arashiaz/idm/actions/workflows/android-build.yml)
[![ci](https://github.com/arashiaz/idm/actions/workflows/ci.yml/badge.svg?branch=arena/adf17a2a-idm)](https://github.com/arashiaz/idm/actions/workflows/ci.yml)
[![release](https://img.shields.io/github/v/release/arashiaz/idm?include_prereleases&label=APK)](https://github.com/arashiaz/idm/releases)

هدف این پروژه ساختن دانلودمنیجری است که در **سرعت** از نمونه‌های موجود (مثل ADM اندروید) جلو بزند،
بدون این‌که در شبکهٔ سالم یا روی باتری بدتر باشد. ایدهٔ اصلی ساده است:

> تعداد اتصال بهینه یک عدد ثابت نیست؛ تابعی از سرور (throttle هر اتصال؟ Range دارد؟) و شبکه
> (تأخیر، loss، وضعیت رادیو) است. پس اپ باید **اندازه‌گیری کند و خودش را تنظیم کند**.

## چه چیزی اینجا هست

| مسیر | توضیح |
|---|---|
| `core/` | هستهٔ دانلود مرجع: قطعه‌بندی، کارگرها، کنترل تطبیقی، ژورنال، fallback |
| `android/core/` | پورت Kotlin منطق خالص (کنترلر، Chunk، ChunkPlan) — کامپایل و تست‌شده |
| `android/app/` | اسکلت اپ: OkHttp، موتور، ForegroundService، Room، Compose |
| `android/README.md` | وضعیت بیلد، نقشهٔ کد، کارهای باقی‌مانده |
| `scripts/` | نصب تولچین بدون root + اجرای تست‌های Kotlin |
| `tests/` | ۱۱ تست رفتاری (سرعت، resume، ETag، ۴۲۹، Range ناموجود، طول نامشخص) |
| `tools/throttle_server.py` | سرور تست با throttle هر اتصال، Range، ۴۲۹، chunked |
| `tools/benchmark.py` | بنچمارک تک‌اتصال / ثابت / تطبیقی + تولید گزارش |
| `docs/download-speed-guide.md` | راهنمای کامل سرعت: چه چیزی روی سرعت اثر دارد، چه ابزاری لازم است |
| `docs/benchmark-results.md` | اعداد اندازه‌گیری‌شده و قابل بازتولید |
| `ROADMAP.md` | نقشه راه فازها، معماری اندروید، نقشهٔ پورت به Kotlin، معیار پذیرش |

## وضعیت

* **فاز ۰ (آماده):** هستهٔ مرجع با ۱۱ تست و بنچمارک بازتولیدپذیر.
* **فاز ۱ (در جریان):** اسکلت اندروید ساخته و **در GitHub Actions کامپایل می‌شود**؛
  `:core:test` با Gradle سبز است و APK دیباگ به‌عنوان artifact تولید می‌شود.
  منطق خالص همین‌جا (سندباکس) هم با Kotlin 2.5 در ۳۷ چک تأیید شده است.
  اجرا روی دستگاه واقعی هنوز انجام نشده.

APK در مخزن کامیت نمی‌شود؛ در CI ساخته می‌شود. آخرین APK قابل نصب:
[Releases](https://github.com/arashiaz/idm/releases) (پیش‌انتشار `debug-*`) یا Actions → workflow
`android` → artifact `idm-debug-apk`. در سندباکس این محیط، `dl.google.com`/Maven/Gradle بسته‌اند، بنابراین JDK را از
PyPI و کامپایلر Kotlin را از npm نصب کردم و منطق خالص را همان‌جا تست می‌کنم؛ بیلد کامل اندروید
کار GitHub Actions است. اجرای اپ روی گوشی هنوز تست نشده و ادعایش را نمی‌کنم.

## شروع سریع

```bash
# دانلود با هستهٔ مرجع
python3 -m core https://example.com/file.bin -o file.bin --max-conn 8

# تست‌ها
python3 -m unittest discover -s tests -v

# بنچمارک (سرور throttle‌شده + سرور سریع)
python3 tools/benchmark.py --reps 2 --write docs/benchmark-results.md

# Kotlin: نصب تولچین (JDK از PyPI، کامپایلر از npm) + تست منطق + تایپ‌چک موتور
./scripts/verify-core.sh
./scripts/typecheck-engine.sh
```

## نتیجهٔ اندازه‌گیری (۴MB، سرور با سقف ۵۱۲KB/s برای هر اتصال)

| استراتژی | زمان | سرعت | پیک اتصال |
|---|---|---|---|
| تک‌اتصال | ۸٫۰۴s | ۰٫۵MB/s | ۱ |
| چهار اتصال ثابت | ۲٫۰۲s | ۲٫۰MB/s | ۴ |
| هشت اتصال ثابت | ۱٫۰۱s | ۳٫۹MB/s | ۸ |
| **تطبیقی** | **۲٫۰۳s** | **۲٫۰MB/s** | ۸ |

و روی localhost بدون throttle: تطبیقی ۰٫۱۱s با ۲ اتصال (هم‌سرعت تک‌اتصال)، در حالی که هشت اتصال
ثابت دادهٔ بیشتری می‌کشد. جزئیات در `docs/benchmark-results.md`.

## چطور کار می‌کند

1. **probe:** یک درخواست `Range: bytes=0-0` برای گرفتن طول، پشتیبانی Range و ETag. اگر جواب ۲۰۰
   باشد یعنی سرور Range را نادیده گرفته و همان‌جا به حالت تک‌جریان سقوط می‌کنیم.
2. **قطعه‌بندی:** فایل به قطعه‌های بزرگ تقسیم می‌شود؛ هر کارگر یک اتصال keep-alive می‌گیرد.
3. **work stealing:** اگر کارگری تمام کند و کار نمانده باشد، قطعهٔ در حال دانلودِ دیگری از وسط
   نصف می‌شود تا هیچ اتصالی بیکار نماند.
4. **کنترل تطبیقی:** هر ۰٫۳ ثانیه سرعت با پنجرهٔ قبل مقایسه می‌شود؛ رشد واضح → اتصال بیشتر،
   اشباع → بازگشت به بهترین عرض و توقف کاوش برای چند پنجره.
5. **ژورنال:** هر ۰٫۵ ثانیه وضعیت بایت‌به‌بایت (به‌صورت اتمی) ذخیره می‌شود؛ بعد از kill یا cancel،
   دانلود دقیقاً از همان آفست‌ها ادامه می‌یابد. اگر ETag/طول عوض شود، از صفر شروع می‌کنیم.
6. **fallback:** ۴۲۹/۴۰۳ در حالت موازی → توقف، بازگشت به تک‌اتصال و ادامه از ژورنال.

## مستندات

* [راهنمای سرعت و پیش‌نیازها](docs/download-speed-guide.md)
* [نتیجهٔ بنچمارک](docs/benchmark-results.md)
* [نقشه راه و معماری اندروید](ROADMAP.md)
