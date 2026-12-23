# Installing ForgeMind / Установка

[Feature guide](FEATURES.md) · [Возможности](FEATURES.ru.md) · [Build timeline](VERSION_HISTORY.md)

## Direct Demo APK

Android 10+. Download the owner-signed optimized [0.2.72-alpha-demo APK](https://github.com/DIIIUA/ForgeMind/releases/download/v0.2.72-alpha-demo/ForgeMind-0.2.72-alpha-demo.apk) from [Releases](https://github.com/DIIIUA/ForgeMind/releases/tag/v0.2.72-alpha-demo). Allow installation from your browser when Android requests it. Configure your own provider/model in the setup guide. No private model keys or API credits are included.

The Demo package is `com.forgemind.app.demo`, separate from Full/Play `com.forgemind.app`. Updating the same package with the same signing key preserves Android app data; uninstalling removes app data. Export a backup before uninstalling, moving editions or downgrading. A lower versionCode may be rejected by Android.

Activate a direct SF1 key in Demo Settings → License. It unlocks capacity in the same app; no second APK or data migration is required. The distribution can retain its Demo launcher label after activation; License status confirms Full access. Play purchase/redeem codes are separate and do not activate this APK.

Termux is optional and keeps its own UID/signature. Follow [Termux setup](TERMUX_SETUP.md); do not reinstall or re-sign an existing Termux environment just to install Demo. Demo and Full helpers have separate namespaces. Existing native Termux servers are outside the managed tab lifecycle.

## Google Play Closed Test

The Play channel uses the Full app ID and its own purchase/testing access. Google review and staged rollout determine when an updated build becomes available to each tester. Direct Demo 0.2.72-alpha-demo (76) is distributed separately.

1. Join the [tester group](https://groups.google.com/g/forgemind-testers).
2. [Opt into testing](https://play.google.com/apps/testing/com.forgemind.app).
3. Open the [Play Store page](https://play.google.com/store/apps/details?id=com.forgemind.app). Purchase or redeem a valid Play code there.

## Русский

Прямое демо — [подписанный APK 0.2.72-alpha-demo](https://github.com/DIIIUA/ForgeMind/releases/download/v0.2.72-alpha-demo/ForgeMind-0.2.72-alpha-demo.apk), Android 10+. Разреши установку из браузера, когда Android попросит, затем подключи свою модель через мастер настройки. Личные ключи провайдера и оплаченные API-запросы в сборку не входят.

Пакет демо `com.forgemind.app.demo` отличается от Full/Play `com.forgemind.app`. Прямой SF1-ключ вводится в Настройки → Лицензия и снимает лимиты в той же установке. После активации название ярлыка может оставаться Demo; полный доступ подтверждает статус лицензии. Промокод или покупка Google Play этот APK не активируют.

Обновление совместимой подписью ставится поверх; удаление приложения удаляет его данные. Перед удалением, переносом между пакетами или откатом сделай экспорт. Android может не разрешить меньший versionCode. Существующий Termux не нужно переустанавливать или переподписывать; настройка помощника — в [отдельном руководстве](TERMUX_SETUP.md).

Для Google Play вступи в группу, подтверди участие в тесте и открой магазин по ссылкам выше. Доступность обновления зависит от проверки Google и этапа распространения. Прямое демо 0.2.72-alpha-demo (76) распространяется отдельно.
