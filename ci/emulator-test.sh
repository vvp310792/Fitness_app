#!/usr/bin/env bash
# Прогон SmokeScreensTest на эмуляторе CI: ставит оба APK, запускает тест и забирает
# снимки экранов, лог приложения и logcat в out/ — их выкладывает шаг upload-artifact.
# Вызывается из reactivecircus/android-emulator-runner, эмулятор к этому моменту уже загружен.
set -u

OUT=out
mkdir -p "$OUT"

APP_APK=app/build/outputs/apk/debug/fitness-summary-debug.apk
# Тестовый APK правило applicationVariants не переименовывает (это не вариант приложения),
# поэтому ищем по маске, а не по угаданному имени.
TEST_APK=$(ls app/build/outputs/apk/androidTest/debug/*.apk | head -n 1)

adb install -r -g "$APP_APK"
adb install -r -g "$TEST_APK"

adb logcat -c || true

# am instrument возвращает 0 и при упавшем тесте — итог читается по тексту вывода.
adb shell am instrument -w -r \
  com.fitnessapp.summary.test/androidx.test.runner.AndroidJUnitRunner \
  | tee "$OUT/instrument.txt"

adb pull /sdcard/Android/data/com.fitnessapp.summary/files/shots "$OUT/" || true
adb pull /sdcard/Android/data/com.fitnessapp.summary/files/trend-regression "$OUT/" || true
adb pull /sdcard/Android/data/com.fitnessapp.summary/files/nutrition-flow "$OUT/" || true

# Снимки прокрутки, побайтно равные базовому, значат «свайп ушёл мимо» (так было с жестом
# по onRoot — он попадал в нижнюю навигацию). Прогон не валим: экраны всё равно отрисованы,
# но предупреждение видно в журнале шага.
for base in "$OUT"/shots/*.png; do
  case "$base" in *_[0-9].png) continue ;; esac
  stem="${base%.png}"
  [ -e "${stem}_1.png" ] || continue
  same=0
  for s in "${stem}"_[0-9].png; do
    if cmp -s "$base" "$s"; then same=$((same + 1)); fi
  done
  if [ "$same" -gt 0 ]; then
    echo "ВНИМАНИЕ: $(basename "$stem") — $same снимков прокрутки совпадают с базовым, прокрутка не сработала" >&2
  fi
done
adb logcat -d > "$OUT/logcat.txt" || true
# Падения приложения — отдельным файлом, чтобы не искать их в многомегабайтном logcat.
adb logcat -d -b crash > "$OUT/crash.txt" || true

if grep -q "FAILURES!!!" "$OUT/instrument.txt" || ! grep -q "^OK (" "$OUT/instrument.txt"; then
  echo "Тест на эмуляторе не прошёл — см. out/instrument.txt и out/crash.txt" >&2
  exit 1
fi
echo "Тест на эмуляторе прошёл"

# Repeat the real screen walk, not just a single composable, with
# system night mode and a larger font. Each run has independent artifacts.
run_ui_variant() {
  local name="$1" night="$2" font="$3"
  mkdir -p "$OUT/$name"
  adb shell cmd uimode night "$night" >/dev/null || return 1
  adb shell settings put system font_scale "$font" || return 1
  adb shell am force-stop com.fitnessapp.summary || true
  adb shell am instrument -w -r -e class 'com.fitnessapp.summary.SmokeScreensTest#walkAllTabs' \
    com.fitnessapp.summary.test/androidx.test.runner.AndroidJUnitRunner \
    | tee "$OUT/$name/instrument.txt"
  adb pull /sdcard/Android/data/com.fitnessapp.summary/files/shots "$OUT/$name/" || return 1
  if grep -q "FAILURES!!!" "$OUT/$name/instrument.txt" || ! grep -q "^OK (" "$OUT/$name/instrument.txt"; then
    return 1
  fi
}
trap 'adb shell cmd uimode night no >/dev/null 2>&1; adb shell settings put system font_scale 1.0 >/dev/null 2>&1' EXIT
run_ui_variant dark yes 1.0 || exit 1
run_ui_variant large_font yes 1.3 || exit 1
adb logcat -d -b crash > "$OUT/crash.txt" || true
