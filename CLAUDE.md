# 🧠 Пам'ять для Claude — «🏝 Острів»

Репозиторій **публічний** — тут ніяких секретів, ідентифікаторів акаунтів і email.

## Правила власника (коротко)
- Українською, просто й покроково, без жаргону.
- Робити лише погоджене (пункти, які власник вибрав зі списку).
- Зміни вигляду — спершу показати макет (Claude Design «Острів біля камери — макет»), викладати після згоди.
- Тести — лише на емуляторі з підставними даними.
- Секрети не просити в чаті й не комітити — власник сам кладе їх у Secrets.
- Якщо щось незрозуміло — питати.

## Що це
Android-застосунок `ua.ostriv` (Java, без AndroidX UI, вигляд будується з коду) — острів навколо камери для Pixel 10a (Android 17).
- `IslandService` — AccessibilityService: вікно `TYPE_ACCESSIBILITY_OVERLAY` (видно й на заблокованому екрані), стани, дотики до камери.
- `IslandWindow` — розмір/положення навколо вирізу камери (`Display.getCutout`), поворот, анімація.
- `NotifListener` + `Item` — сповіщення, дзвінки (CallStyle), таймери; доступ до плеєрів (MediaSession).
- `Tweaks` + `Shell` — системні зміни: `heads_up_notifications_enabled` (WRITE_SECURE_SETTINGS або Shizuku),
  `cmd statusbar send-disable-flag` (шторка/значки/годинник — лише Shizuku), автоналаштування дозволів.
- `ScreenshotCleaner` + `CleanupReceiver` — старі скриншоти в кошик (MANAGE_EXTERNAL_STORAGE).
- `MainActivity` — екран налаштувань (як у макеті).

## Збірка й перевірка
- Push у `main` → Actions `build.yml`: збірка → тест на емуляторі API 35 (`app/test/emu-test.sh`) → випуск у Releases
  (лише з постійним ключем і після тесту). Посилання для встановлення: `releases/latest/download/ostriv.apk`.
- Результати кожної збірки (APK, `SUMMARY.txt`, лог збірки, скріни з емулятора) — у гілці `app-build`:
  `git fetch origin app-build` і читати файли — так видно помилки без доступу до сторінки Actions.
- Ключ підпису: `app/keystore.enc` (AES-256, пароль = секрет `ANDROID_KS_PASS`), створюється при першій збірці з секретом.
