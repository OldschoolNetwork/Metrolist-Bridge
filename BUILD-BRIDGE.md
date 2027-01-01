# Metrolist Bridge 14.1.0-bridge.23

Основа [Metrolist 14.1.0](https://github.com/MetrolistGroup/Metrolist/releases/tag/v14.1.0), снимок 411fe60, GPL-3.0. Сборка для Android, пакет com.metrolist.music.bridge, код версии 177. Примечания пользователя находятся в androidApp/src/main/assets/musicbridge/changes-ru.md.

## Сборка на Windows

Клонируйте форк с --recurse-submodules в короткий путь. Нужны Android SDK с платформой 37 и Build Tools 37.0.0, JDK для запуска Gradle и доступ к репозиториям. В исходной среде использовались JDK 24 для запуска wrapper и Temurin 25 для Gradle. Задайте ANDROID_HOME и JAVA_HOME для своего ПК и откройте PowerShell в каталоге с gradlew.bat.

~~~powershell
.\gradlew.bat :androidApp:assembleIzzy -x lintVitalAnalyzeIzzy -x lintVitalReportIzzy -x lintVitalIzzy --no-configuration-cache --console=plain "-Dorg.gradle.jvmargs=-Xmx6500m -XX:MaxMetaspaceSize=1200m -XX:+UseParallelGC -Dfile.encoding=UTF-8" --max-workers=3
~~~

Результат в androidApp/build/outputs/apk/izzy/androidApp-izzy.apk. Сборка Izzy использует локальную подпись Android debug и проверяет обновления Bridge в GitHub Releases. Ваш собственный ключ будет другим. Не удаляйте приложение с данными ради смены ключа, заранее сделайте резервную копию в настройках. В архиве нет ключей подписи, cookie, профиля прокси, API-ключей и модели Gemma.

## Зависимости

- Подмодули проекта — [metroproto](https://github.com/MetrolistGroup/metroproto/tree/c65557e90e90c23e62101e69bbdc98af9f6c7ce5) и [opus](https://github.com/xiph/opus/tree/a8b2545eec71e0f53ecead2d583e7b6baa42684d).
- Готовые ARM-библиотеки Opus взяты из официального APK Izzy 14.1.0 с SHA-256 9887e8ec4f02d26ed65a4ee72ce205bb3558862d657f49152e44140b9704e7b3. Собственная сборка JNI отключена.
- [Tor Android 0.4.9.17](https://repo.maven.apache.org/maven2/info/guardianproject/tor-android/0.4.9.17/tor-android-0.4.9.17.aar) и базы GeoIP перенесены из Bridge.13.
- [Beat This!](https://github.com/CPJKU/beat_this) в [формате ONNX](https://huggingface.co/poysama/tempo-beat-this-small) распространяется с лицензией в assets/musicbridge/LICENSE-Beat-This.txt. SHA-256 файла small.onnx 4dc27440b2226f5dd0bee4838b5e2a591ccd1caa86b02cb952435a870b5d89db. Модель обрабатывает фрагменты локальных записей, без отправки звука на сервер.
- ONNX Runtime Android 1.23.2, LiteRT-LM 0.20.1 и Jump3r 1.0.5 подключены через Maven.
- Для перевода текстов выберите Gemma · LiteRT и прочитайте справку под выбором поставщика. Модель загружается пользователем отдельно на условиях Gemma.

## Bridge 17

Для Android TV на 32-битном ARM добавьте к команде флаг -PbridgeTvArm32=true. Для сборки Windows выполните отдельно gradlew.bat :desktopApp:createDistributable. Ключи поставщиков не входят в сборку. Установка с телефона проверяет идентификатор приложения, код версии и совпадение подписи с приложением на телефоне. Если вы используете собственный ключ, измените BRIDGE_REPOSITORY на свой форк и опубликуйте оба APK с одинаковой подписью.

- [libadb-android](https://github.com/MuntashirAkon/libadb-android) 3.1.1 для установки с телефона и [Conscrypt](https://github.com/google/conscrypt) 2.5.3.
- Лицензии и источники компонентов Xray перечислены в файлах NOTICE-Xray.txt в ресурсах каждого приложения.

## Windows x64

Установщик собирается из дистрибутива Compose. Для упаковки нужны Python 3.10+ и NSIS 3. Добавьте `makensis.exe` в PATH или задайте переменную MAKENSIS с полным путём к файлу.

```powershell
.\gradlew.bat :desktopApp:createDistributable :desktopApp:jvmTest --tests "*DesktopAdbTest"
python scripts/package_bridge_windows.py
```

Установщик появится в `desktopApp/build/installers`. Для проверки подписей локальных APK задайте перед запуском тестов переменную BRIDGE_TEST_APKS с путём к каталогу с файлами `Metrolist.apk` и `Metrolist-Bridge-TV-arm32.apk`. При сборке собственного форка замените также отпечаток SIGNER в `DesktopAdb.kt` на SHA-256 своего сертификата подписи. Android SDK Platform-Tools устанавливаются отдельно.
