# OnlyWolfVpn 🐺

کلاینت فیلترشکن اندرویدی با **Kotlin + Jetpack Compose**، فقط برای معماری **arm64-v8a**.

## زنجیره اتصال

```
Android VpnService (TUN)
  -> tun2socks (hev-socks5-tunnel)
  -> Xray-core            (SOCKS5 لوکال 127.0.0.1:10808)
  -> Aether core          (SOCKS5 لوکال 127.0.0.1:1819، از طریق dialerProxy)
  -> سرور Xray شما
  -> اینترنت بین‌الملل
```

یعنی اتصال Xray به سرور شما **هرگز مستقیم نیست**؛ همیشه از داخل تونل Aether (WARP/MASQUE) رد می‌شود.

## ترتیب اتصال (اجباری)

1. اول هسته **Aether** اجرا می‌شود و روی `127.0.0.1:1819` پروکسی SOCKS5 می‌دهد.
2. تا وقتی Aether واقعاً وصل نشده و **تست ترافیک واقعی** از داخل پروکسی‌اش موفق نشده، مرحله بعد شروع نمی‌شود.
3. بعد **Xray-core** اجرا می‌شود؛ اتصالش به سرور شما با `dialerProxy` از داخل Aether رد می‌شود. قبل از ادامه، ترافیک واقعی از داخل Xray هم تست می‌شود.
4. در آخر **VpnService/TUN** فعال می‌شود و ترافیک گوشی وارد Xray می‌شود.

## قابلیت‌ها

- پیست و ذخیره کانفیگ‌های **VLESS / VMess / Trojan / Shadowsocks** (ذخیره فقط روی خود گوشی)
- دکمه اتصال/قطع با وضعیت جدا برای هر مرحله: «در حال اتصال Aether»، «در حال اتصال Xray»، «متصل»
- صفحه لاگ زنده هر دو هسته (Aether و Xray) با فیلتر جدا
- تست پینگ واقعی از داخل تونل
- **Kill switch**: اگر Aether یا Xray وسط کار قطع شود، TUN بسته نمی‌شود و ترافیک به اینترنت مستقیم برنمی‌گردد؛ ترافیک بلاک می‌شود تا خودت قطع یا دوباره وصل کنی.

## دانلود APK

با هر push به شاخه `main`، GitHub Actions به‌صورت خودکار APK می‌سازد و یک **Release** جدید منتشر می‌کند. آخرین APK را از بخش [Releases](../../releases) بگیر.

> ⚠️ APK با کلید **debug** امضا می‌شود (کلید انتشار خصوصی وجود ندارد). برای نصب شخصی کافی است، ولی برای انتشار عمومی باید کلید امضای واقعی اضافه شود.

## هسته‌های نیتیو

باینری هسته‌ها داخل ریپو کامیت نمی‌شوند؛ CI نسخه‌های پین‌شده را دانلود/بیلد می‌کند:

| هسته | منبع | نسخه پین‌شده |
|---|---|---|
| Aether | [CluvexStudio/Aether](https://github.com/CluvexStudio/Aether) | `v2.5.0` (`aether-android-arm64.tar.gz` + بررسی sha256) |
| Xray-core | [XTLS/Xray-core](https://github.com/XTLS/Xray-core) | `v26.11.9` (`Xray-android-arm64-v8a.zip`) |
| tun2socks | [heiher/hev-socks5-tunnel](https://github.com/heiher/hev-socks5-tunnel) | کامیت `b6a06542a08ab274074513228b8cb59bb03411eb` (بیلد با NDK در CI) |

جزئیات معماری، طراحی kill switch و محدودیت‌ها: [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)

## محدودیت‌های شناخته‌شده

- فقط **arm64-v8a** و اندروید ۸ (API 26) به بالا.
- مسیر IPv4 است؛ برای جلوگیری از نشت IPv6، مسیر `::/0` هم داخل TUN گرفته می‌شود ولی ترافیک IPv6 عملاً از تونل رد نمی‌شود (ممکن است بعضی اپ‌ها روی شبکه IPv6-only مشکل داشته باشند).
- روی دستگاه واقعی باید تست شود؛ رفتار Aether به شبکه و فیلترینگ اپراتور بستگی دارد.

## لایسنس

این پروژه تحت **AGPL-3.0-or-later** منتشر می‌شود (به‌خاطر هسته Aether). جزئیات لایسنس هسته‌ها در [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md#licenses) آمده است.

> نسخه‌های Release با کلید ثابت امضا می‌شوند تا آپدیت روی نسخه قبلی نصب شود.

<!-- build trigger 2026-12-28 signing secrets re-pasted -->
<!-- ci retrigger 1798442132 -->
