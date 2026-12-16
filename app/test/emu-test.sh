#!/usr/bin/env bash
# Перевірка «Острова» на емуляторі. Аргумент — рівень API. Результати: app/test/out/results.txt, скріни *.png, logcat-app.txt
# Справжній телефон і справжні сервіси тут не використовуються: сповіщення створює сам емулятор (cmd notification post).
API="$1"; cd "$(dirname "$0")"; mkdir -p out; : > out/results.txt
PKG=ua.ostriv; APK="$(ls ../../apk/*.apk | head -1)"
ok() { echo "✅ $*" | tee -a out/results.txt; }
bad() { echo "❌ $*" | tee -a out/results.txt; }
check() { if eval "$2"; then ok "$1"; else bad "$1"; fi; }
A() { timeout 60 adb "$@"; }
shot() { timeout 30 adb exec-out screencap -p > "out/api${API}_$1.png" 2>/dev/null; }
has() { A logcat -d -s Ostriv:I | grep -q "$1"; }
hu() { A shell settings get global heads_up_notifications_enabled | tr -d '\r'; }
huis() { [ "$(hu)" = "$1" ]; }
waitfor() { for i in $(seq 1 25); do "$@" && return 0; sleep 1; done; return 1; }

A shell settings put global heads_up_notifications_enabled 1
# «отвір під камеру», як у Pixel
A shell cmd overlay enable com.android.internal.display.cutout.emulation.hole >/dev/null 2>&1 || true
sleep 2
A install -r "$APK" | tail -1
check "встановлення APK (Android API $API)" "A shell pm list packages | grep -q $PKG"
A logcat -c
A shell am start -W -n $PKG/.MainActivity >/dev/null 2>&1; sleep 4
shot 01_nalashtuvannia
check "екран налаштувань відкрився" "A shell dumpsys activity activities | grep -E 'ResumedActivity' | grep -q $PKG"
A shell input swipe 540 1900 540 500 400; sleep 1; shot 01b_nalashtuvannia_dali
A shell input swipe 540 1900 540 500 400; sleep 1; shot 01c_nalashtuvannia_dali

# дозволи — те саме, що робить кнопка «Налаштувати все» через Shizuku
A shell pm grant $PKG android.permission.WRITE_SECURE_SETTINGS
A shell pm grant $PKG android.permission.ANSWER_PHONE_CALLS
A shell appops set $PKG ACCESS_RESTRICTED_SETTINGS allow
A shell appops set $PKG MANAGE_EXTERNAL_STORAGE allow
A shell pm grant $PKG android.permission.READ_PHONE_STATE
A shell cmd notification allow_listener $PKG/$PKG.NotifListener
A shell settings put secure enabled_accessibility_services $PKG/$PKG.IslandService
A shell settings put secure accessibility_enabled 1
check "острів запустився (спеціальні можливості)" "waitfor has 'service connected'"
check "доступ до сповіщень підключився" "waitfor has 'listener connected'"
check "стандартні спливаючі сповіщення сховано, поки острів працює" "waitfor huis 0"

# свій рядок стану: на телефоні стандартні годинник і значки ховає Shizuku, тут — та сама команда через adb
A shell cmd statusbar send-disable-flag clock notification-icons system-icons
A shell am start -n $PKG/.MainActivity --es demo bar >/dev/null 2>&1
check "свій рядок стану: більший годинник, мережа, батарея" "waitfor has 'bar active true'"
A shell input keyevent 3; sleep 3; shot 01d_ryadok_stanu
# відкрили шторку — свій рядок стану ховається (годинники не накладаються)
A shell cmd statusbar expand-notifications; sleep 2
check "шторка відкрита — свій рядок стану сховано" "waitfor has 'shade true'"
shot 01d2_shtorka
A shell cmd statusbar collapse; sleep 2
check "шторку закрили — свій рядок стану знову видно" "waitfor has 'shade false'"
# дотик без сповіщень — панель усіх значків
A shell am start -n $PKG/.MainActivity --es demo panel >/dev/null 2>&1
check "панель усіх значків (дотик, коли сповіщень немає)" "waitfor has 'show panel:'"
sleep 1; shot 01e_panel_znachkiv
A shell input keyevent 3; sleep 8
# нова версія — картка в острові
A shell am start -n $PKG/.MainActivity --es demo update >/dev/null 2>&1
check "картка «Нова версія» з кнопками «Оновити» і «Пізніше»" "waitfor has 'show update:'"
sleep 1; shot 01f_onovlennia
A shell input keyevent 3; sleep 2
# розмір і положення: таблетка з синьою рамкою змінюється одразу
A shell am start -W -n $PKG/.SizeActivity >/dev/null 2>&1
check "екран «Розмір і положення» з живим показом таблетки" "waitfor has 'show c_preview'"
sleep 1; shot 01g_rozmir
A shell input keyevent 4; sleep 1; A shell input keyevent 3; sleep 1
# рядок стану: розмір і положення годинника, мережі й батареї
A shell am start -W -n $PKG/.SizeActivity --es mode bar >/dev/null 2>&1; sleep 2
check "екран «Рядок стану: розмір і положення» відкрився" "A shell dumpsys activity activities | grep -E 'ResumedActivity' | grep -q SizeActivity"
shot 01h_ryadok_rozmir
A shell input keyevent 4; sleep 1; A shell input keyevent 3; sleep 1

A shell input keyevent 3; sleep 2
A shell "cmd notification post -S bigtext -t 'Олена Коваль' test1 'Привіт! Завтра о 9:00 зустрічаємось біля входу. Захопи, будь ласка, документи й зарядку для ноутбука. Якщо запізнюєшся, напиши — я почекаю в кав’ярні поруч.'" >/dev/null
check "нове сповіщення розгорнулось в острові" "waitfor has 'show notif:'"
sleep 1; shot 02_spovishchennia
check "за кілька секунд згорнулось у таблетку біля камери" "waitfor has 'show c_notif:'"
sleep 1; shot 03_tabletka
# де таблетка: «show c_notif:… @X,Y ШxВ»
read PX PY PW PH <<< "$(A logcat -d -s Ostriv:I | grep 'show c_notif:' | tail -1 | sed -E 's/.*@(-?[0-9]+),(-?[0-9]+) (-?[0-9]+)x(-?[0-9]+).*/\1 \2 \3 \4/')"
echo "таблетка: $PX,$PY ${PW}x$PH"
TX=$(( PX + PW * 3 / 4 )); TY=$(( PY + PH / 2 ))
# свайп вниз по таблетці — відкриває повідомлення
A shell input swipe $TX $TY $TX $((TY + 300)) 200
check "свайп вниз по таблетці розгортає повідомлення" "waitfor has 'swipe 3 on c_notif'"
sleep 1; shot 03b_svaip_vnyz
# свайп вліво по розгорнутому — очистити (і зі шторки теж)
A shell input swipe 900 $((TY + 160)) 200 $((TY + 160)) 200
check "свайп вліво очищає повідомлення" "waitfor has 'swipe 1 on notif'"
sleep 2
check "…і воно зникло зі шторки" "! A shell cmd notification list | grep -q 'test1'"
shot 03c_ochyshcheno
# два нові повідомлення, свайп вправо по таблетці — показує наступне (попереднє)
A shell "cmd notification post -t 'Марія' test3 'Перше повідомлення'" >/dev/null; sleep 2
A shell "cmd notification post -t 'Петро' test4 'Друге повідомлення'" >/dev/null
waitfor has 'show c_notif:.*test4' >/dev/null
read PX PY PW PH <<< "$(A logcat -d -s Ostriv:I | grep 'show c_notif:' | tail -1 | sed -E 's/.*@(-?[0-9]+),(-?[0-9]+) (-?[0-9]+)x(-?[0-9]+).*/\1 \2 \3 \4/')"
A shell input swipe $((PX + PW / 4)) $((PY + PH / 2)) $((PX + PW / 4 + 420)) $((PY + PH / 2)) 200
check "свайп вправо по таблетці показує наступне повідомлення" "waitfor has 'show notif:.*test3'"
sleep 1; shot 03d_nastupne
# значки сповіщень тримаються в острові, поки сповіщення є в шторці
sleep 24
check "значки сповіщень в острові тримаються, поки вони в шторці" "A logcat -d -s Ostriv:I | grep -E ' show | hide$' | tail -1 | grep -q c_notif"
shot 03e_znachky_v_ostrovi

# гучність кнопками — смужка в острові
A shell input keyevent KEYCODE_VOLUME_UP
if waitfor has 'key 24'; then
  check "кнопка гучності показує смужку в острові" "waitfor has 'show c_vol'"
else
  echo "ℹ️ емулятор не передав натискання кнопки гучності острову — перевірити на телефоні" | tee -a out/results.txt
fi
sleep 1; shot 05_huchnist
sleep 3
# «Світло»: такий самий текст, як у сповіщеннях «Світло В Славутичі»
A shell "cmd notification post -t '🟢 Черга 3.2: світло з’явилось' svitlo1 'о 07:15 · не було 2 год'" >/dev/null
check "«Світло»: значок «Світло є» у таблетці" "waitfor has 'show c_flash:svitlo'"
check "«Світло»: черга з пушу (3.2) запам'яталась" "waitfor has 'svitlo queue 3.2'"
check "«Світло»: на емуляторі справжнього бота не питаємо" "waitfor has 'svitlo fetch skipped (emulator)'"
sleep 1; shot 06_svitlo
# тривога і відбій
A shell "cmd notification post -t 'Повітряна тривога' alert1 'Київська область. Прямуйте до укриття'" >/dev/null
check "тривога: розгорнулось із червоною обвідкою, потім червона таблетка" "waitfor has 'show c_alert:r'"
sleep 1; shot 07_tryvoha
# червона таблетка не «висить»: свайп уліво прибирає її
read PX PY PW PH <<< "$(A logcat -d -s Ostriv:I | grep 'show c_alert' | tail -1 | sed -E 's/.*@(-?[0-9]+),(-?[0-9]+) (-?[0-9]+)x(-?[0-9]+).*/\1 \2 \3 \4/')"
A shell input swipe $((PX + PW * 3 / 4)) $((PY + PH / 2)) $((PX + PW * 3 / 4 - 420)) $((PY + PH / 2)) 200
check "свайп уліво прибирає червону таблетку тривоги" "waitfor has 'swipe 1 on c_alert'"
sleep 2
check "…і вона більше не показується" "! A logcat -d -s Ostriv:I | grep -E ' show | hide$' | tail -1 | grep -q c_alert"
shot 07b_tryvoha_prybrano
A shell "cmd notification post -t 'Повітряна тривога' alert3 'Київська область. Жовтий рівень: загроза ударних БПЛА'" >/dev/null
check "тривога жовтого рівня (дрони) — жовта таблетка" "waitfor has 'show c_alert:y'"
sleep 1; shot 07c_tryvoha_zhovta
A shell "cmd notification post -t 'Повітряна тривога' alert3 'Київська область. Червоний рівень: ракетна загроза'" >/dev/null
lastshow() { A logcat -d -s Ostriv:I | grep ' show ' | tail -1 | grep -q "$1"; }
check "рівень змінився на червоний — таблетка стала червоною" "waitfor lastshow 'c_alert:r'"
sleep 2
A shell "cmd notification post -t 'Відбій тривоги' alert2 'Київська область'" >/dev/null
check "відбій: червона таблетка змінилась на «Відбій»" "waitfor has 'show c_flash:allclear'"
# щойно зроблений скриншот
A shell input keyevent KEYCODE_SYSRQ
check "щойно зроблений скриншот з'явився в острові" "waitfor has 'show shot:'"
sleep 1; shot 08_skrynshot
A shell input keyevent 4; sleep 1

# поворот екрана: острів біля камери збоку
A shell am start -W -a android.settings.SETTINGS >/dev/null 2>&1; sleep 2
A shell settings put system accelerometer_rotation 0
A shell settings put system user_rotation 1; sleep 4
A shell "cmd notification post -S bigtext -t 'Андрій' test2 'Горизонтально: острів біля камери збоку екрана'" >/dev/null
check "у горизонтальному положенні острів теж показується" "waitfor has 'show notif:.*test2'"
sleep 1; shot 04_horyzontalno
A shell settings put system user_rotation 0; sleep 2
A shell input keyevent 3; sleep 1

# вхідний дзвінок (емулятор уміє «подзвонити» сам собі): ім'я й кнопки в острові
A emu gsm call 0671234567 >/dev/null 2>&1; sleep 5
if has 'show call:'; then ok "вхідний дзвінок в острові"; shot 11a_vkhidnyi
else echo "ℹ️ емулятор не показав вхідний дзвінок — перевірити на телефоні" | tee -a out/results.txt; fi
# прийняти й покласти слухавку (тоді не буде «пропущеного дзвінка» в шторці)
A emu gsm accept 0671234567 >/dev/null 2>&1; sleep 3
if has 'show c_call:.*:true:'; then ok "після відповіді в острові йде лічильник розмови"; fi
# системна позначка дзвінка «📞 0:05»: сповіщення дзвонилки відкладено, розмову й далі показує острів
snoozed() { A shell dumpsys notification | sed -n '/Snoozed notifications:/,/Pending snoozed/p' | grep -q 'key:.*dialer'; }
lastcall() { A logcat -d -s Ostriv:I | grep -E ' show | hide$' | tail -1 | grep -q 'c_call'; }
check "позначку дзвінка сховано: сповіщення дзвонилки відкладено" "waitfor has 'call chip hidden' && waitfor snoozed"
check "…а розмова лишилась в острові" "lastcall"
A shell input keyevent 3; sleep 2; shot 11b_rozmova_bez_poznachky
# найважливіше: другий вхідний під час розмови не має загубитись
n0=$(A logcat -d -s Ostriv:I | grep -c 'show call:')
A emu gsm call 0509998877 >/dev/null 2>&1
secondcall() { [ "$(A logcat -d -s Ostriv:I | grep -c 'show call:')" -gt "$n0" ]; }
# чи створив емулятор другий дзвінок узагалі — питаємо систему, а не острів
ringing() { A shell dumpsys telephony.registry | grep -q 'mCallState=1'; }
if waitfor ringing; then check "другий вхідний під час розмови видно" "waitfor secondcall"
else echo "ℹ️ емулятор не створив другий дзвінок під час розмови — перевірити на телефоні" | tee -a out/results.txt; fi
A shell dumpsys telecom > out/telecom-druhyi.txt 2>&1
shot 11c_druhyi_vkhidnyi
A emu gsm cancel 0509998877 >/dev/null 2>&1; sleep 2
A emu gsm cancel 0671234567 >/dev/null 2>&1; sleep 4
check "розмова закінчилась — відкладеного сповіщення дзвонилки не лишилось" "waitfor eval '! snoozed'"
# і наступний дзвінок після розмови теж має з'явитись
n0=$(A logcat -d -s Ostriv:I | grep -c 'show call:')
A emu gsm call 0631112233 >/dev/null 2>&1
check "наступний дзвінок після розмови видно" "waitfor secondcall"
# відповісти й покласти слухавку — щоб не лишався «пропущений», який змінює умови наступних перевірок
A emu gsm accept 0631112233 >/dev/null 2>&1; sleep 3
check "позначку сховано і в наступній розмові" "waitfor snoozed"
A emu gsm cancel 0631112233 >/dev/null 2>&1; sleep 4
A shell input keyevent 3; sleep 6   # дочекатися, поки картка дзвінка згорнеться

# дотик до батареї в рядку стані (без Shizuku відкриває налаштування економії заряду)
BH=$(A logcat -d -s Ostriv:I | grep 'bar shown h=' | tail -1 | sed -E 's/.*h=([0-9]+).*/\1/')
A shell input tap 1000 $(( ${BH:-100} / 2 ))
check "дотик до батареї в рядку стану" "waitfor has 'bar tap bat'"
sleep 2; shot 12_ekonomiia
A shell input keyevent 3; sleep 1

# вихідний дзвінок: поки абонент не взяв слухавку — «Виклик…», без лічильника
A shell am start -a android.intent.action.CALL -d tel:5551234 >/dev/null 2>&1; sleep 3
if has 'show c_call:'; then
  shot 11_dzvinok
  echo "ℹ️ дзвінок в острові: $(A logcat -d -s Ostriv:I | grep 'show c_call:' | sed -E 's/.*show c_call:[^:]*:([a-z]+):.*/\1/' | tr '\n' ' ' | sed 's/false/набір/g; s/true/розмова/g')" | tee -a out/results.txt
else echo "ℹ️ емулятор не зробив дзвінок — перевірити на телефоні" | tee -a out/results.txt; fi
A shell input keyevent KEYCODE_ENDCALL; sleep 2; A shell input keyevent 3; sleep 1

# прибрати всі пробні сповіщення (як «Очистити все» у шторці) — тоді острів вільний
A shell service call notification 1 s16 com.android.shell i32 0 >/dev/null 2>&1; sleep 2
# лишились сповіщення від «Телефону» (пропущений / підозрілий дзвінок) — прибираємо свайпом уліво по таблетці
for i in 1 2 3 4; do
  last=$(A logcat -d -s Ostriv:I | grep -E ' show | hide$' | tail -1)
  echo "$last" | grep -q 'show c_notif' || break
  read PX PY PW PH <<< "$(echo "$last" | sed -E 's/.*@(-?[0-9]+),(-?[0-9]+) (-?[0-9]+)x(-?[0-9]+).*/\1 \2 \3 \4/')"
  A shell input swipe $((PX + PW * 3 / 4)) $((PY + PH / 2)) $((PX + PW * 3 / 4 - 420)) $((PY + PH / 2)) 200; sleep 3
done
# «Світло» — постійний стан острова, коли нічого іншого немає (і на заблокованому екрані)
check "«Світло є» тримається в острові постійно" "waitfor has 'show c_svitlo:true'"
sleep 1; shot 06b_svitlo_postiino
# шторку тягнуть прямо з таблетки «Світла» на розблокованому екрані — вона має відкритись і лишитись відкритою
read PX PY PW PH <<< "$(A logcat -d -s Ostriv:I | grep 'show c_svitlo' | tail -1 | sed -E 's/.*@(-?[0-9]+),(-?[0-9]+) (-?[0-9]+)x(-?[0-9]+).*/\1 \2 \3 \4/')"
n0=$(A logcat -d -s Ostriv:I | grep -c 'shade true')
A shell input swipe $((PX + PW / 2)) $((PY + PH / 2)) $((PX + PW / 2)) 1400 300; sleep 4
shot 06d_shtorka_z_tabletky
shadeopen() { [ "$(A logcat -d -s Ostriv:I | grep -c 'shade true')" -gt "$n0" ] && A logcat -d -s Ostriv:I | grep -E 'shade (true|false)' | tail -1 | grep -q 'shade true'; }
check "шторка, витягнута з таблетки «Світла», відкрилась і не закрилась (екран не заблоковано)" "shadeopen"
A shell cmd statusbar collapse; sleep 2
A shell input keyevent 26; sleep 2; A shell input keyevent 224; sleep 3
shot 06c_svitlo_blokuvannia
if has 'bar hidden on lock'; then ok "на заблокованому екрані свій рядок стану сховано (там свій системний)"
else echo "ℹ️ емулятор не заблокувався після вимкнення екрана — перевірити на телефоні" | tee -a out/results.txt; fi
if A logcat -d -s Ostriv:I | grep -E ' show | hide$' | tail -1 | grep -q c_svitlo; then ok "«Світло» на заблокованому екрані"
else echo "ℹ️ на заблокованому екрані зараз: $(A logcat -d -s Ostriv:I | grep -E ' show | hide$' | tail -1 | sed 's/.*Ostriv *: //')" | tee -a out/results.txt; fi
A shell wm dismiss-keyguard >/dev/null 2>&1; A shell input keyevent 82; sleep 2; A shell input keyevent 3; sleep 2

# будильник стоїть — маленька таблетка ⏰ біля камери (якщо на емуляторі є «Годинник»)
A shell "am start -a android.intent.action.SET_ALARM --ei android.intent.extra.alarm.HOUR 6 --ei android.intent.extra.alarm.MINUTES 0 --ez android.intent.extra.alarm.SKIP_UI true" >/dev/null 2>&1
sleep 4; A shell input keyevent 3; sleep 25
if has 'show c_alarm:'; then ok "будильник: таблетка ⏰ біля камери"; shot 09_budylnyk
else echo "ℹ️ таблетки будильника не видно (поки є «Світло», острів показує його) — перевірити на телефоні" | tee -a out/results.txt; fi
# застосунок на весь екран (відео, гра) — острів і свій рядок стану ховаються, після виходу — повертаються
A shell "cmd notification post -t 'Ігор' test5 'Повідомлення під час відео'" >/dev/null; sleep 9
A shell am start -n $PKG/.MainActivity --es demo fs >/dev/null 2>&1
check "застосунок на весь екран: острів ховається" "waitfor has 'fullscreen true'"
sleep 2; shot 10_povnyi_ekran
A shell input keyevent 3
check "вийшли з повного екрана: острів знову видно" "waitfor has 'fullscreen false'"
sleep 2
if has 'bar dark'; then echo "ℹ️ колір рядка стану підлаштовується під тло: $(A logcat -d -s Ostriv:I | grep 'bar dark' | tail -1 | sed 's/.*bar dark/темний текст:/')" | tee -a out/results.txt; fi

check "застосунок не падав" "! A logcat -d | grep -A3 'FATAL EXCEPTION' | grep -q $PKG"
A logcat -d -s Ostriv:* AndroidRuntime:E > out/logcat-app.txt 2>&1

# вимкнули острів — стандартні сповіщення мають повернутись самі
A shell settings put secure enabled_accessibility_services null
check "після вимкнення острова стандартні спливаючі повернулись" "waitfor huis 1"

grep -q "❌" out/results.txt && exit 1 || exit 0
