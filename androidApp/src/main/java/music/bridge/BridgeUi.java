package music.bridge;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.res.ColorStateList;
import android.content.res.Resources;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.util.Locale;

public final class BridgeUi {
    public static int surfaceContainerHigh, onSurface, primaryContainer, onPrimaryContainer, surfaceContainerHighest, onSurfaceVariant;
    private static volatile String playbackFailure;
    private static final String YANDEX_OAUTH_URL =
            "https://oauth.yandex.ru/authorize?response_type=token&client_id=23cabbbdc6cd418abb4b39c32c41195d";

    public static void showImport(Context context) { new Panel(context).showImportDialog(); }
    public static double speedKbps() throws IOException { return Panel.measureSpeed(); }
    public static String lastFailure() { return playbackFailure; }

    public static void recordPlaybackFailure(Throwable failure) {
        String summary = tr("Playback error", "Ошибка воспроизведения");
        for (int depth = 0; failure != null && depth < 12; depth++, failure = failure.getCause()) {
            try {
                int status;
                try {
                    status = failure.getClass().getField("responseCode").getInt(failure);
                } catch (NoSuchFieldException ex) {
                    status = (Integer) failure.getClass().getMethod("getPlaybackHttpStatusCode").invoke(failure);
                }
                if (status >= 400 && status <= 599) {
                    playbackFailure = "HTTP " + status;
                    return;
                }
            } catch (ReflectiveOperationException ignored) {}
            if (failure instanceof SocketTimeoutException) {
                playbackFailure = tr("Request timed out", "Истекло время ожидания запроса");
                return;
            }
            if (failure instanceof IOException) summary = failure.getClass().getSimpleName();
        }
        playbackFailure = summary;
    }

    static String tr(String english, String russian) {
        return "ru".equals(Resources.getSystem().getConfiguration().getLocales().get(0).getLanguage())
                ? russian : english;
    }

    private static Activity resolveActivity(Context ctx) {
        Context cur = ctx;
        while (cur instanceof ContextWrapper) {
            if (cur instanceof Activity) return (Activity) cur;
            cur = ((ContextWrapper) cur).getBaseContext();
        }
        return null;
    }

    private static int bgColor() {
        return surfaceContainerHigh != 0 ? surfaceContainerHigh : 0xFF1E1F24;
    }

    private static int textColor() {
        return onSurface != 0 ? onSurface : 0xFFECEEF4;
    }

    private static int subtleTextColor() {
        return onSurfaceVariant != 0 ? onSurfaceVariant : 0xFFB0B4C0;
    }

    private static int accentBgColor() {
        return primaryContainer != 0 ? primaryContainer : 0xFF3A497A;
    }

    private static int accentTextColor() {
        return onPrimaryContainer != 0 ? onPrimaryContainer : 0xFFDCE4FF;
    }

    private static int cardBgColor() {
        return surfaceContainerHighest != 0 ? surfaceContainerHighest : 0xFF2B2D35;
    }

    private static final class Panel {
        private static final String SPEED_SAMPLE = "https://www.gstatic.com/webp/gallery/4.jpg";
        private final Context context;
        Panel(Context context) { this.context = context; }
        private void showImportDialog() {
            Context host = resolveActivity(context);
            if (host == null) host = context;
            final Context dialogHost = host;

            LinearLayout root = new LinearLayout(dialogHost);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setPadding(dp(20), dp(16), dp(20), dp(16));

            root.addView(dialogHeading(dialogHost, tr("Import music", "Импорт музыки")));

            LinearLayout tabs = new LinearLayout(dialogHost);
            tabs.setOrientation(LinearLayout.HORIZONTAL);
            Button tYandex = dialogTabButton(dialogHost, tabs, tr("Yandex", "Яндекс"), false);
            Button tSpotify = dialogTabButton(dialogHost, tabs, "Spotify", true);
            Button tApple = dialogTabButton(dialogHost, tabs, "Apple", true);
            Button tText = dialogTabButton(dialogHost, tabs, tr("Text", "Текст"), true);
            root.addView(tabs);

            TextView guideBox = dialogGuideBox(dialogHost, "");
            root.addView(guideBox);

            Button copyYandexOAuth = makeButton(root, tr(
                    "Copy Yandex OAuth link (for Likes)",
                    "Скопировать ссылку входа Яндекс (для Лайков)"), false, () -> {
                copyClipboard(dialogHost, YANDEX_OAUTH_URL);
                Toast.makeText(dialogHost, tr(
                        "OAuth link copied! Open it in browser, allow access, copy the #access_token URL and paste below.",
                        "Ссылка скопирована! Открой в браузере, разреши доступ, скопируй ссылку с #access_token и вставь ниже."),
                        Toast.LENGTH_LONG).show();
            });

            final String[] guides = {
                    tr("Yandex Music:\n"
                            + "1. Playlist, album, track or artist: tap Share -> Copy link (music.yandex.ru/playlists/... or /album/...) and paste below.\n"
                            + "2. Liked tracks ('Мне нравится'): copy the playlist share link (/playlists/lk....) OR tap 'Copy Yandex OAuth link' below, authorize in browser, copy the resulting URL (#access_token=...) and paste below.",
                            "Яндекс Музыка:\n"
                            + "1. Плейлист, альбом, трек или артист: в приложении нажми Поделиться -> Скопировать ссылку (music.yandex.ru/playlists/... или /album/...) и вставь в поле ниже.\n"
                            + "2. «Мне нравится»: поделись списком лайков (ссылка вида /playlists/lk...) ЛИБО нажми кнопку ниже «Скопировать ссылку входа Яндекс», открой её в браузере, скопируй адрес после входа (#access_token=...) и вставь ниже."),
                    tr("Spotify:\n"
                            + "1. Open a playlist or album -> Share -> Copy link (open.spotify.com/playlist/... or /album/...).\n"
                            + "2. For Liked Songs: add them into a public playlist or export CSV via Exportify and use the Text tab.",
                            "Spotify:\n"
                            + "1. Открой любой публичный плейлист или альбом -> Поделиться -> Скопировать ссылку (open.spotify.com/playlist/... или /album/...).\n"
                            + "2. Для «Любимых треков»: скопируй треки в обычный публичный плейлист, или выгрузи CSV через Exportify и вставь во вкладке «Текст»."),
                    tr("Apple Music:\n"
                            + "1. Make the playlist public (or open any album/playlist) -> Share -> Copy link (music.apple.com/...).\n"
                            + "2. Paste the link below and start import.",
                            "Apple Music:\n"
                            + "1. Открой публичный плейлист или альбом в Apple Music -> Поделиться -> Скопировать ссылку (music.apple.com/...).\n"
                            + "2. Вставь ссылку в поле ниже и запусти импорт."),
                    tr("Text / CSV / M3U:\n"
                            + "1. Paste one track per line: 'Artist - Title'\n"
                            + "2. CSV (with Title/Artist columns) and M3U text are also supported.",
                            "Текст / CSV / M3U:\n"
                            + "1. Вставь треки построчно: «Исполнитель - Название»\n"
                            + "2. Поддерживаются также текст CSV (с колонками Track/Artist) и M3U.")
            };

            final int[] activeTab = { 0 };
            Runnable selectTab = () -> {
                styleChip(tYandex, activeTab[0] == 0);
                styleChip(tSpotify, activeTab[0] == 1);
                styleChip(tApple, activeTab[0] == 2);
                styleChip(tText, activeTab[0] == 3);
                guideBox.setText(guides[activeTab[0]]);
                copyYandexOAuth.setVisibility(activeTab[0] == 0 ? View.VISIBLE : View.GONE);
            };
            tYandex.setOnClickListener(v -> { activeTab[0] = 0; selectTab.run(); });
            tSpotify.setOnClickListener(v -> { activeTab[0] = 1; selectTab.run(); });
            tApple.setOnClickListener(v -> { activeTab[0] = 2; selectTab.run(); });
            tText.setOnClickListener(v -> { activeTab[0] = 3; selectTab.run(); });
            selectTab.run();

            EditText input = dialogInput(dialogHost, tr(
                    "Paste URL, #access_token, or 'Artist - Track' list…",
                    "Вставь ссылку, токен Яндекс или список «Исполнитель - Трек»…"), "", true);
            input.setMinLines(3);
            input.setMaxLines(6);
            input.setGravity(Gravity.TOP | Gravity.START);

            LinearLayout inputActions = new LinearLayout(dialogHost);
            inputActions.setOrientation(LinearLayout.HORIZONTAL);
            inputActions.setPadding(0, dp(6), 0, dp(2));
            Button pasteBtn = miniButton(dialogHost, tr("Paste", "Вставить"));
            pasteBtn.setOnClickListener(v -> {
                String clip = readClipboard(dialogHost);
                if (!clip.isEmpty()) input.setText(clip);
            });
            Button clearBtn = miniButton(dialogHost, tr("Clear", "Очистить"));
            clearBtn.setOnClickListener(v -> input.setText(""));
            LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(dp(8), 1);
            inputActions.addView(pasteBtn);
            inputActions.addView(new View(dialogHost), sp);
            inputActions.addView(clearBtn);
            root.addView(inputActions);
            root.addView(input);

            TextView destLbl = dialogHint(dialogHost, tr("Save imported tracks to:", "Куда сохранить треки:"));
            root.addView(destLbl);

            LinearLayout destRow = new LinearLayout(dialogHost);
            destRow.setOrientation(LinearLayout.HORIZONTAL);
            Button destFav = dialogTabButton(dialogHost, destRow, tr("Favorites ♥", "Любимые треки ♥"), false);
            Button destPl = dialogTabButton(dialogHost, destRow, tr("New playlist", "Новый плейлист"), true);
            root.addView(destRow);

            EditText customTitle = dialogInput(dialogHost, tr("Playlist name (optional)", "Название плейлиста (необязательно)"), "", false);
            root.addView(customTitle);

            final boolean[] toFavorites = { true };
            Runnable refreshDest = () -> {
                styleChip(destFav, toFavorites[0]);
                styleChip(destPl, !toFavorites[0]);
                customTitle.setVisibility(toFavorites[0] ? View.GONE : View.VISIBLE);
            };
            destFav.setOnClickListener(v -> { toFavorites[0] = true; refreshDest.run(); });
            destPl.setOnClickListener(v -> { toFavorites[0] = false; refreshDest.run(); });
            refreshDest.run();

            TextView importStatus = new TextView(dialogHost);
            importStatus.setTextColor(accentTextColor());
            importStatus.setTextSize(13);
            importStatus.setPadding(dp(2), dp(8), dp(2), dp(2));
            importStatus.setText(tr(
                    "Note: Imported tracks will automatically feed your Wave!",
                    "Совет: добавленные в «Любимые» треки сразу попадут в основу «Моей волны»."));
            root.addView(importStatus);

            ScrollView scroller = new ScrollView(dialogHost);
            scroller.addView(root);

            AlertDialog dialog = new AlertDialog.Builder(dialogHost)
                    .setView(scroller)
                    .setNegativeButton(tr("Close", "Закрыть"), null)
                    .setPositiveButton(tr("Start import", "Начать импорт"), null)
                    .create();
            applyDialogSurface(dialog);
            dialog.show();

            Button startBtn = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            if (startBtn != null) {
                startBtn.setEnabled(!MusicImporter.isRunning());
                startBtn.setOnClickListener(v -> {
                    startBtn.setEnabled(false);
                    importStatus.setTextColor(accentTextColor());
                    importStatus.setText(tr("Starting import…", "Запускаем импорт…"));
                    MusicImporter.startImport(
                            dialogHost,
                            input.getText().toString(),
                            toFavorites[0],
                            customTitle.getText().toString(),
                            importStatus::setText,
                            finalMsg -> {
                                importStatus.setText(finalMsg);
                                startBtn.setEnabled(true);
                            });
                });
            }
        }

        private static final class SpeedTestException extends IOException {
            SpeedTestException(String message) { super(message); }
        }

        private static double measureSpeed() throws IOException {
            HttpURLConnection connection = (HttpURLConnection) new URL(SPEED_SAMPLE).openConnection(Route.activeProxyOrDirect());
            connection.setConnectTimeout(10000);
            connection.setReadTimeout(10000);
            connection.setInstanceFollowRedirects(false);
            long start = SystemClock.elapsedRealtime();
            int size = 0;
            try {
                int code = connection.getResponseCode();
                if (code != 200) throw new SpeedTestException("HTTP " + code);
                try (InputStream stream = connection.getInputStream()) {
                    byte[] buffer = new byte[8192];
                    int count;
                    while (SystemClock.elapsedRealtime() - start < 20000 && (count = stream.read(buffer)) != -1) size += count;
                }
                if (size < 16384) throw new SpeedTestException(tr("Incomplete sample", "Неполный тестовый файл"));
                return size * 8.0 / Math.max(1, SystemClock.elapsedRealtime() - start);
            } catch (SocketTimeoutException e) {
                throw new SpeedTestException(tr("Request timed out", "Истекло время ожидания запроса"));
            } finally {
                connection.disconnect();
            }
        }

        private Button makeButton(LinearLayout parent, String text, boolean primary, Runnable action) {
            Button button = new Button(parent.getContext());
            button.setText(text);
            button.setAllCaps(false);
            button.setTextSize(14);
            button.setOnClickListener(view -> { action.run(); });
            GradientDrawable shape = new GradientDrawable();
            shape.setColor(primary ? accentBgColor() : cardBgColor());
            shape.setCornerRadius(dp(primary ? 24 : 14));
            button.setBackground(new RippleDrawable(ColorStateList.valueOf((textColor() & 0xffffff) | 0x22000000), shape, null));
            button.setTextColor(primary ? accentTextColor() : textColor());
            button.setStateListAnimator(null);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = dp(6);
            button.setMinHeight(dp(46));
            parent.addView(button, lp);
            return button;
        }

        private Button dialogTabButton(Context host, LinearLayout row, String text, boolean marginLeft) {
            Button b = new Button(host);
            b.setText(text);
            b.setAllCaps(false);
            b.setTextSize(13);
            b.setStateListAnimator(null);
            b.setPadding(dp(8), dp(6), dp(8), dp(6));
            b.setMinHeight(dp(40));
            b.setMinimumHeight(dp(40));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
            if (marginLeft) lp.leftMargin = dp(6);
            lp.topMargin = dp(4);
            row.addView(b, lp);
            return b;
        }

        private Button miniButton(Context host, String text) {
            Button b = new Button(host);
            b.setText(text);
            b.setAllCaps(false);
            b.setTextSize(12);
            b.setStateListAnimator(null);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(cardBgColor());
            bg.setCornerRadius(dp(10));
            b.setBackground(bg);
            b.setTextColor(textColor());
            b.setMinHeight(dp(34));
            b.setMinimumHeight(dp(34));
            b.setPadding(dp(12), dp(4), dp(12), dp(4));
            return b;
        }

        private void styleChip(Button button, boolean selected) {
            GradientDrawable shape = new GradientDrawable();
            shape.setColor(selected ? accentBgColor() : cardBgColor());
            shape.setCornerRadius(dp(12));
            button.setBackground(new RippleDrawable(ColorStateList.valueOf((textColor() & 0xffffff) | 0x22000000), shape, null));
            button.setTextColor(selected ? accentTextColor() : subtleTextColor());
            button.setTypeface(null, selected ? Typeface.BOLD : Typeface.NORMAL);
        }

        private TextView dialogHeading(Context host, String text) {
            TextView tv = new TextView(host);
            tv.setText(text);
            tv.setTextColor(textColor());
            tv.setTextSize(20);
            tv.setTypeface(null, Typeface.BOLD);
            tv.setPadding(0, 0, 0, dp(8));
            return tv;
        }

        private TextView dialogHint(Context host, String text) {
            TextView tv = new TextView(host);
            tv.setText(text);
            tv.setTextColor(subtleTextColor());
            tv.setTextSize(13);
            tv.setPadding(0, dp(8), 0, dp(2));
            return tv;
        }

        private TextView dialogGuideBox(Context host, String text) {
            TextView tv = new TextView(host);
            tv.setText(text);
            tv.setTextColor(textColor());
            tv.setTextSize(12.5f);
            tv.setLineSpacing(dp(2), 1.05f);
            tv.setTextIsSelectable(true);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(cardBgColor());
            bg.setCornerRadius(dp(12));
            tv.setBackground(bg);
            tv.setPadding(dp(12), dp(10), dp(12), dp(10));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = dp(8);
            tv.setLayoutParams(lp);
            return tv;
        }

        private EditText dialogInput(Context host, String hint, String initial, boolean multiLine) {
            EditText et = new EditText(host);
            et.setHint(hint);
            et.setText(initial == null ? "" : initial);
            et.setTextColor(textColor());
            et.setHintTextColor(subtleTextColor());
            et.setTextSize(14);
            if (!multiLine) et.setSingleLine(true);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(cardBgColor());
            bg.setCornerRadius(dp(10));
            et.setBackground(bg);
            et.setPadding(dp(12), dp(10), dp(12), dp(10));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = dp(6);
            et.setLayoutParams(lp);
            return et;
        }

        private void applyDialogSurface(AlertDialog dialog) {
            if (dialog.getWindow() != null) {
                GradientDrawable bg = new GradientDrawable();
                bg.setColor(bgColor());
                bg.setCornerRadius(dp(20));
                dialog.getWindow().setBackgroundDrawable(bg);
            }
        }

        private String readClipboard(Context host) {
            ClipboardManager cm = (ClipboardManager) host.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null || !cm.hasPrimaryClip()) return "";
            ClipData clip = cm.getPrimaryClip();
            if (clip == null || clip.getItemCount() == 0) return "";
            CharSequence txt = clip.getItemAt(0).coerceToText(host);
            return txt == null ? "" : txt.toString();
        }

        private void copyClipboard(Context host, String value) {
            ClipboardManager cm = (ClipboardManager) host.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("url", value));
        }

        private int dp(int value) {
            return Math.round(value * context.getResources().getDisplayMetrics().density);
        }
    }
}
