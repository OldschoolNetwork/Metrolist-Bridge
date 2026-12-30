**Русский** | [English](README.md)

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/bridge/bridge-dark.svg">
  <img src="docs/bridge/bridge-light.svg" width="400" alt="Metrolist Bridge">
</picture>

Независимый форк [Metrolist](https://github.com/MetrolistGroup/Metrolist). Выбирайте музыку на телефоне, смотрите текст на телевизоре и управляйте очередью с ПК.

### Скачать стабильную версию

**[Android / TV · APK](https://github.com/OldschoolNetwork/Metrolist-Bridge/releases/latest/download/Metrolist.apk)** · **[TV · ARM 32-bit](https://github.com/OldschoolNetwork/Metrolist-Bridge/releases/latest/download/Metrolist-Bridge-TV-arm32.apk)** · **[Windows x64 · EXE](https://github.com/OldschoolNetwork/Metrolist-Bridge/releases/latest)** · [GitHub Releases](https://github.com/OldschoolNetwork/Metrolist-Bridge/releases)

**[Тестовая версия для Android и ТВ](https://github.com/OldschoolNetwork/Metrolist-Bridge/releases/tag/bridge-20-chain-preview)** · Новый логотип, плеер ТВ и управление с пульта. Скачайте APK и установите поверх Bridge 20 вручную. Код версии остался прежним.

У Bridge свой пакет Android и отдельный канал обновлений. Для Windows откройте релиз и выберите установщик с окончанием `.exe`. На телевизоре с 32-битным ARM используйте APK для ARM32.

## Возможности

| Функция | Телефон Android | Android TV | Windows |
| --- | --- | --- | --- |
| Моя волна | Есть | Есть | Есть |
| AutoMix | Есть | Зависит от устройства | Есть |
| Управление воспроизведением | Сенсорное | Пульт | Мышь и клавиатура |
| Связь устройств | Сканирует QR | Показывает QR | Показывает QR |
| Полноэкранный плеер со скрытием кнопок | На внешнем экране | Есть | Есть |
| Установка на ТВ по Wi-Fi | Отправляет APK | Принимает APK | — |

**Моя волна** собирает непрерывную подборку из знакомых песен и новых рекомендаций. **AutoMix** рассчитывает момент перехода и плавно сводит соседние треки. На слабом ТВ используйте кроссфейд, если AutoMix недоступен.

**Мост** в Android позволяет выбрать прокси или VPN для подключения. Запуск при старте приложения настраивается отдельно.

### Pure Black и Ambient Glow

В чисто чёрной теме на телефоне над обложкой и в меню появляется мягкое свечение. По умолчанию оттенки меняются вместе с музыкой и плавно уходят в чёрный. В разделе «Внешний вид» можно выбрать собственный цвет, включая белый, или выключить подсветку.

### Графическая трансляция

Выведите на телевизор обложку, название песни, синхронный текст и полосу воспроизведения в стиле Apple Music. Цвет фона меняется вслед за обложкой. При подключении через Miracast с поддержкой второго экрана телефон остаётся пультом. Для Chromecast выберите видеотрансляцию в Google Cast.

### Три способа слушать на телевизоре

![Способы трансляции](docs/bridge/cast-ru.svg)

- **Metrolist TV** подходит для управления очередью и синхронизации текста. Установите Bridge на оба устройства и разрешите входящие подключения на телевизоре.
- **Google Cast** работает с приёмником Chromecast. Для вывода плеера и текста включите видеопоток. У него возможна задержка в несколько секунд.
- **Miracast** выводит плеер отдельно, если телефон поддерживает внешний экран. При обычном дублировании изображение зависит от настроек телефона.

### Связь и перенос профиля

![Шаги подключения](docs/bridge/link-ru.svg)

1. Подключите оба устройства к одной сети. Откройте «Устройства» на ТВ или ПК.
2. В этом же разделе на телефоне отсканируйте QR-код и проверьте имя устройства.
3. Подтвердите связь. Если нужен профиль, выберите перенос и подтвердите приём на втором устройстве. Можно оставить только управление плеером.

Не публикуйте QR-код и резервную копию. Для установки с телефона откройте карточку **Android TV · Google TV** в «Устройствах». После установки отключите беспроводную отладку.

## Как выглядит Bridge

Телефон, Android TV и Windows в разных сборках Bridge. Ниже показаны условные анимации плеера и синхронизации.

<p>
  <img src="docs/bridge/phone.png" width="19%" alt="Android">
  <img src="docs/bridge/tv.png" width="75%" alt="Android TV">
</p>
<img src="docs/bridge/desktop.png" width="95%" alt="Windows">
<p>
  <img src="docs/bridge/player.gif" width="47%" alt="AutoMix">
  <img src="docs/bridge/sync.gif" width="47%" alt="Android → TV">
</p>

[Сборка](BUILD-BRIDGE.md) · [Изменения](androidApp/src/main/assets/musicbridge/changes-ru.md) · [Оригинальный Metrolist и его разработчики](README.upstream.md) · [GPL-3.0](LICENSE)

Автор мода **JustMax** (основатель [Oldschool Network](https://github.com/OldschoolNetwork)).
