[Русский](#перенос-на-новый-телефон) · [English](#move-to-a-new-phone)

## Перенос на новый телефон

На обоих телефонах нужен Bridge 24. На старом открой **Устройства → Перенос данных → Отправить с этого телефона**. На новом выбери **Получить на этот телефон** или **Перенос со старого телефона** на последнем шаге настройки. Оставь оба приложения открытыми до завершения.

Выбери способ и отметь на старом телефоне нужные разделы. Медиатека заменит базу на новом телефоне, включая историю и плейлисты. Если она важна, сначала сделай резервную копию. Настройки, аккаунты с ключами API, подписки Bridge и скачанные треки можно выбрать отдельно. Для добавления музыки без замены базы отметь только скачанные треки. Повторные загрузки с тем же ID пропускаются.

**По Wi-Fi** подключи оба телефона к одной локальной сети, нажми «Показать QR-код» на старом и отсканируй его с нового. Проверь состав копии на новом телефоне и подтверди перенос. Для Bridge 23 есть отдельная кнопка получения полного профиля без треков. В этом режиме QR-код показывает новый телефон.

**По USB** включи отладку и разреши доступ только доверенному ПК. Подключи оба телефона кабелями для передачи данных. Выбери USB на каждом, получи коды и запусти [команды ниже](#управление-по-adb-с-пк). Для выгрузки треков в новую папку достаточно старого телефона. Для загрузки с ПК нужен только новый. Сохраняй index.json рядом с треками, имена файлов менять нельзя. Храни эту папку в закрытом месте. После работы можно отключить отладку.

## Move to a new phone

Use Bridge 24 on both phones. Open **Devices → Move between phones** and select **Send** on the old phone, **Receive** on the new one. Setup also offers **Transfer from old phone**. Keep both apps open. Select the same method on both devices and choose categories on the sender. Review the selection on the receiver before confirming.

Back up the receiving phone first. Selecting Library replaces its database including playlists and history. Settings, accounts and API keys, Bridge subscriptions and downloads are separate options. Tracks-only imports skip existing download IDs. For Wi-Fi, join the same private network, show the code on the sender and scan it from the receiver. The separate Bridge 23 full-profile flow uses a code on the receiver and does not include downloads.

## Управление по ADB с ПК

### ADB control from a PC

Установи Python 3.9+ и Android Platform Tools, добавь adb в PATH. Скачай bridge_transfer.py из релиза. Команда devices покажет серийные номера подключённых телефонов. Подставь их вместо OLD_SERIAL и NEW_SERIAL. Коды можно ввести по запросу, если убрать параметры --code, --source-code и --target-code. Они действуют пять минут или до закрытия окна переноса.

Команда copy передаёт данные с одного телефона на другой через ПК без сохранения профиля на диск. Команда pull сохраняет треки в новую папку, а push отправляет их из этой папки на новый телефон. Проверяй запрос на принимающем устройстве и дождись перезапуска после переноса профиля.

Install Python 3.9+ and Android platform-tools with adb on PATH. Download [bridge_transfer.py](https://github.com/OldschoolNetwork/Metrolist-Bridge/releases/download/v14.1.0-bridge.24/bridge_transfer.py) from the release. Authorize the trusted PC, connect by USB and open the USB transfer screen on each participating device. Use the serials from devices and the eight-digit codes shown by Bridge. Omit code arguments for private prompts. A code expires after five minutes or when you close the screen. Never save codes in scripts or logs.

```sh
python bridge_transfer.py devices
python bridge_transfer.py copy --source OLD_SERIAL --target NEW_SERIAL --source-code OLD_CODE --target-code NEW_CODE
python bridge_transfer.py pull --source OLD_SERIAL --code OLD_CODE --out BridgeSongs
python bridge_transfer.py push --target NEW_SERIAL --code NEW_CODE --from BridgeSongs
```

- **copy** relays the selected categories in memory, including sensitive data if selected. Only use a trusted PC. Both phones must remain connected.
- **pull** requires **Downloaded tracks only**. Creates a new folder of audio files and index.json. Keep this private. An interrupted export may leave partial files. Retry with a fresh folder.
- **push** reads the unchanged folder, verifies file hashes and adds tracks after approval on the phone. It does not import other audio files.
- Only completed downloads in the app’s internal downloads directory or Music/Metrolist/Downloads are supported. Streaming cache, custom document providers and legacy split-cache files are excluded. An inaccessible file stops the transfer. Limits are 50,000 tracks, 2 GiB per track and 1 GiB per profile archive. Ensure there is space for staging and the restored database.
- Exit code zero and a final JSON status of ok confirm receipt. Profile installation completes when Bridge restarts. Check the new library before retiring the old phone. A nonzero exit may also mean the final acknowledgement was lost. Check the receiver before retrying.
