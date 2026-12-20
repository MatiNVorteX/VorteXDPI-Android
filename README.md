# VorteX Android (v4.0.0)

Full Android companion & port of **VorteX (`vortex-rs` v4.0.0)** built with **Kotlin + Jetpack Compose + Material 3**, featuring a dark/orange **Bento** UI and full bilingual **English (LTR) + Persian / فارسی (RTL)** layout mirroring.

---

## English Overview

### Key Capabilities (v4.0.0 Parity)
1. **Connect (Home)**: Live power core with `Auto` / `Proxy` / `TUN (VpnService)` mode selector synced with config, real-time throughput sparkline, active local SOCKS5/HTTP addresses, session duration, active flows, Entry→Exit route topology, and quick **Exit with Psiphon** status pill.
2. **Subscriptions & Nodes**: Import HTTPS subscriptions or standalone URIs (`vless://`, `vmess://`, `trojan://`, `ss://`, `wg://`, `awg://`, `warp://`, `masque://`, `socks5://`, `http://`, Base64 feeds), search/filter by protocol, expand/collapse cards, live RTT ping, edit, copy, and delete.
3. **Scanner & Presets**: Concurrent Endpoint / SNI / TLS 1.3 / ECH & WARP scanner with curated presets, custom target/SNI overrides, Top-10 ranking highlights, RTT/verified/group filters, CSV/JSON export, and one-tap apply to active config.
4. **Exit Chain & Psiphon**: Master **Exit with Psiphon** switch, region selector (`AUTO`, `NL`, `DE`, `GB`, `SG`, `US`, `FI`, `SE`, `FR`, `CA`, `JP`), protocol profile selection, dynamic upstream proxy port sync (never hardcoded), last-known-good combo memory, and bounded **automatic handshake recovery loop** (region rotation, fresh local ports, protocol fallback, optional direct-upstream fallback, and cancellation).
5. **Traffic & Doctor**: Mode-aware multi-endpoint egress verification, real **RFC 5389 UDP STUN** prober (`reachable`, `server`, `mapped_addr`, `rtt_ms`, `nat_hint`, `message`), routing/DNS/split-tunnel/ABI diagnostics with one-tap fixes, and live secret-redacted console logs.
6. **Settings & WARP**: Instant EN/FA RTL switch, 4 Bento themes (`Vortex Dark`, `AMOLED Pitch`, `Slate Contrast`, `Daylight Bento`), per-app split-tunneling via `PackageManager`, DNS/DoH & LAN bypass, Cloudflare WARP X25519 account registration stored in hardware-backed **AndroidKeyStore AES-256-GCM** encrypted preferences, WireGuard export, and portable JSON backup/restore.

### Native Tunnel Cores (`arm64-v8a` / `x86_64`)
VorteX includes a pure-Kotlin local SOCKS5/HTTP proxy server, RFC 5389 STUN prober, TLS/SNI scanner, and Android `VpnService` (TUN + split-tunneling) out of the box. To enable kernel/packet-level `sing-box`, `WireGuard/AmneziaWG`, or native `Psiphon` engines:
- Place prebuilt `.so` libraries (`libbox.so`, `libwg-go.so`, `libpsiphon.so`, `libtun2socks.so`) under `app/src/main/jniLibs/arm64-v8a/` and `app/src/main/jniLibs/x86_64/`, or place `libbox.aar` / `ca.psiphon.aar` in `app/libs/`.
- `AbiCoreInspector` automatically detects device ABIs and bundled cores at launch and surfaces actionable guidance if any optional native core is absent.

### Building & GitHub Releases
- Run unit tests: `./gradlew :app:testDebugUnitTest`
- Build debug APK: `./gradlew :app:assembleDebug`
- Build release APK/AAB: `./gradlew :app:assembleRelease :app:bundleRelease`
- For signed CI releases in `.github/workflows/android-release.yml`, configure repository secrets:
  - `ANDROID_KEYSTORE_BASE64` (base64-encoded `.jks` keystore with alias `upload`)
  - `ANDROID_STORE_PASSWORD`
  - `ANDROID_KEY_PASSWORD`

---

## معرفی فارسی (نسخه ۴.۰.۰)

نسخه کامل اندروید **VorteX (`vortex-rs` v4.0.0)** با رابط کاربری **بنتو (Bento)** تاریک و نارنجی، پشتیبانی کامل از **فارسی با چیدمان راست‌به‌چپ (RTL)** و فونت **وزیرمتن**.

### امکانات کلیدی
- **صفحه اتصال**: کلید اتصال پویا، انتخاب مستقیم حالت **`Auto` / `Proxy` / `TUN (VpnService)`**، نمودار زنده سرعت دانلود/آپلود، آدرس پروکسی محلی SOCKS5/HTTP، تعداد جریان‌های فعال، مدت اتصال و نمایشگر سریع **خروج با سایفون**.
- **اشتراک‌ها و نودها**: افزودن لینک اشتراک HTTPS، تجزیه لینک‌های `vless`، `vmess`، `trojan`، `ss`، `wg`، `awg`، `warp`، `masque` و Base64، تست پینگ، جستجو، فیلتر پروتکل، ویرایش و کپی.
- **اسکنر و پیش‌تنظیم‌ها**: اسکن هم‌زمان آی‌پی تمیز / SNI / TLS 1.3 / ECH و WARP، نمایش ۱۰ نتیجه برتر، فیلتر پینگ و گروه، خروجی CSV/JSON و اعمال تک‌ضربه‌ای روی کانفیگ فعال.
- **زنجیره خروج و سایفون**: فعال‌سازی خروج زنجیره‌ای، انتخاب کشور و پروتکل، همگام‌سازی خودکار با پورت پویا بالادستی و **حلقه بازیابی خودکار هندشیک** (چرخش منطقه، پورت تازه، جایگزینی پروتکل و بازگشت ایمن به تونل اصلی).
- **ترافیک و دکتر شبکه**: تست خروج چندمقصدی، تست واقعی **STUN (RFC 5389)** با تشخیص نوع NAT، بررسی سلامت DNS و مسیریابی با اصلاح تک‌ضربه‌ای و کنسول زنده بدون نشت کلیدهای محرمانه.
- **تنظیمات و WARP**: تغییر آنی زبان فارسی/انگلیسی، ۴ تم بنتو، تفکیک برنامه‌ها (Split-Tunneling)، تنظیم DNS/DoH، ثبت حساب **Cloudflare WARP** با رمزنگاری سخت‌افزاری **AndroidKeyStore AES-256-GCM** و پشتیبان‌گیری JSON.
