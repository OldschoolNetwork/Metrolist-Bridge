package music.bridge;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

public final class MusicImporter {
    private static final String YANDEX_API = "https://api.music.yandex.net";
    private static final String YANDEX_UA = "Yandex-Music-API";
    private static final int MAX_BODY_BYTES = 16 * 1024 * 1024;

    private static final Pattern URL_PATTERN = Pattern.compile("(https?://\\S+)");
    private static final Pattern YANDEX_HOST = Pattern.compile("music\\.yandex\\.(ru|com|by|kz|uz|ua)", Pattern.CASE_INSENSITIVE);
    private static final Pattern SHORT_YANDEX_URL = Pattern.compile("https?://(ya\\.cc|clck\\.ru)/\\S+", Pattern.CASE_INSENSITIVE);
    private static final Pattern PLAYLIST_UUID = Pattern.compile("music\\.yandex\\.[a-z]{2,3}/playlists/([^/?#\\s]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern USER_PLAYLIST = Pattern.compile("music\\.yandex\\.[a-z]{2,3}/users/([^/?#\\s]+)/playlists/(\\d+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern ALBUM_TRACK = Pattern.compile("music\\.yandex\\.[a-z]{2,3}/album/(\\d+)/track/(\\d+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern ALBUM_ONLY = Pattern.compile("music\\.yandex\\.[a-z]{2,3}/album/(\\d+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern TRACK_ONLY = Pattern.compile("music\\.yandex\\.[a-z]{2,3}/track/(\\d+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern ARTIST_URL = Pattern.compile("music\\.yandex\\.[a-z]{2,3}/artist/(\\d+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern ACCESS_TOKEN_PARAM = Pattern.compile("access_token=([^&\\s#]+)");
    private static final Pattern OAUTH_TOKEN_LINE = Pattern.compile("^(?:OAuth\\s+)?((?:y0_|AQAAAA)[A-Za-z0-9_.-]{16,})$");

    private static final AtomicBoolean ACTIVE_IMPORT = new AtomicBoolean(false);

    private MusicImporter() {}

    static boolean isRunning() {
        return ACTIVE_IMPORT.get();
    }

    /** Called by patched UnifiedPlaylistImporter.fallbackTextImport when standard importers didn't match. */
    public static Object tryParseYandex(String rawInput) {
        if (rawInput == null) return null;
        String trimmed = rawInput.trim();
        if (trimmed.isEmpty()) return null;

        String oauthToken = extractYandexToken(trimmed);
        boolean isYandex = oauthToken != null || looksLikeYandexInput(trimmed);
        if (!isYandex) return null;

        try {
            if (oauthToken != null && !trimmed.contains("/playlists/") && !trimmed.contains("/album/")
                    && !trimmed.contains("/track/") && !trimmed.contains("/artist/")) {
                return loadYandexLikes(oauthToken);
            }

            String target = extractFirstUrl(trimmed);
            if (target.isEmpty()) target = trimmed;
            if (SHORT_YANDEX_URL.matcher(target).matches()) {
                target = resolveRedirect(target);
            }

            Matcher userPl = USER_PLAYLIST.matcher(target);
            if (userPl.find()) {
                String owner = userPl.group(1);
                String kind = userPl.group(2);
                JSONObject json = yandexGet("/users/" + enc(owner) + "/playlists/" + enc(kind), oauthToken);
                return parseYandexPlaylist(json.optJSONObject("result"), oauthToken, "Yandex Playlist");
            }

            Matcher uuidPl = PLAYLIST_UUID.matcher(target);
            if (uuidPl.find()) {
                String uuid = uuidPl.group(1);
                JSONObject json = yandexGet("/playlist/" + enc(uuid), oauthToken);
                return parseYandexPlaylist(json.optJSONObject("result"), oauthToken, "Yandex Playlist");
            }

            Matcher albumTrack = ALBUM_TRACK.matcher(target);
            if (albumTrack.find()) {
                String trackId = albumTrack.group(2);
                JSONObject json = yandexGet("/tracks/" + enc(trackId), oauthToken);
                return parseYandexTrackList(json.optJSONArray("result"), null, "Yandex Track");
            }

            Matcher album = ALBUM_ONLY.matcher(target);
            if (album.find()) {
                String albumId = album.group(1);
                JSONObject json = yandexGet("/albums/" + enc(albumId) + "/with-tracks", oauthToken);
                return parseYandexAlbum(json.optJSONObject("result"));
            }

            Matcher track = TRACK_ONLY.matcher(target);
            if (track.find()) {
                String trackId = track.group(1);
                JSONObject json = yandexGet("/tracks/" + enc(trackId), oauthToken);
                return parseYandexTrackList(json.optJSONArray("result"), null, "Yandex Track");
            }

            Matcher artist = ARTIST_URL.matcher(target);
            if (artist.find()) {
                String artistId = artist.group(1);
                JSONObject json = yandexGet("/artists/" + enc(artistId) + "/tracks?page=0&page-size=50", oauthToken);
                JSONObject res = json.optJSONObject("result");
                JSONArray tracks = res == null ? null : res.optJSONArray("tracks");
                return parseYandexTrackList(tracks, null, "Yandex Artist Top");
            }

            if (oauthToken != null) {
                return loadYandexLikes(oauthToken);
            }

            throw new IllegalArgumentException(BridgeUi.tr(
                    "Unsupported Yandex Music link. Share a playlist, album, track, artist, or 'Liked' share link.",
                    "Не удалось распознать ссылку Яндекс Музыки. Нужна ссылка на плейлист, альбом, трек, артиста или «Мои лайки»."
            ));
        } catch (IOException | JSONException | ReflectiveOperationException e) {
            Log.w("MusicBridge", "Yandex import parse error", e);
            throw new IllegalStateException("Яндекс Музыка: " + e.getMessage(), e);
        }
    }

    private static boolean looksLikeYandexInput(String text) {
        if (YANDEX_HOST.matcher(text).find()) return true;
        return SHORT_YANDEX_URL.matcher(text).find() && text.toLowerCase(Locale.ROOT).contains("music");
    }

    private static String extractYandexToken(String text) {
        Matcher param = ACCESS_TOKEN_PARAM.matcher(text);
        if (param.find()) return param.group(1);
        for (String line : text.split("\\r?\\n")) {
            Matcher m = OAUTH_TOKEN_LINE.matcher(line.trim());
            if (m.matches()) return m.group(1);
        }
        return null;
    }

    private static String extractFirstUrl(String text) {
        if (text.contains("\n")) return "";
        Matcher m = URL_PATTERN.matcher(text);
        if (!m.find()) return "";
        String found = m.group(1);
        while (found.endsWith(")") || found.endsWith(",") || found.endsWith(".")) {
            found = found.substring(0, found.length() - 1);
        }
        return found;
    }

    private static Object loadYandexLikes(String oauthToken)
            throws IOException, JSONException, ReflectiveOperationException {
        JSONObject status = yandexGet("/account/status", oauthToken);
        JSONObject account = status.optJSONObject("result") == null ? null : status.optJSONObject("result").optJSONObject("account");
        String uid = account == null ? "" : String.valueOf(account.opt("uid"));
        if (uid.isEmpty() || "null".equals(uid)) {
            throw new IllegalStateException(BridgeUi.tr(
                    "Yandex OAuth token rejected (account status missing)",
                    "Токен Яндекс Музыки не принят (проверь правильность токена)"
            ));
        }
        JSONObject likesResp = yandexGet("/users/" + enc(uid) + "/likes/tracks", oauthToken);
        JSONObject res = likesResp.optJSONObject("result");
        JSONObject lib = res == null ? null : res.optJSONObject("library");
        JSONArray liked = lib == null ? null : lib.optJSONArray("tracks");
        if (liked == null || liked.length() == 0) {
            throw new IllegalStateException(BridgeUi.tr(
                    "No liked tracks found in Yandex Music account",
                    "В этом аккаунте Яндекс Музыки не найдено лайкнутых треков"
            ));
        }
        List<String> ids = new ArrayList<>(liked.length());
        for (int i = 0; i < liked.length(); i++) {
            JSONObject entry = liked.optJSONObject(i);
            if (entry == null) continue;
            String id = entry.optString("id");
            if (!id.isEmpty()) ids.add(id);
        }
        List<Object> csvTracks = hydrateTracksByIds(ids, oauthToken);
        if (csvTracks.isEmpty()) {
            throw new IllegalStateException(BridgeUi.tr(
                    "Failed to load track details from Yandex Music",
                    "Не удалось загрузить метаданные треков из Яндекс Музыки"
            ));
        }
        return buildImportedPlaylistData(
                BridgeUi.tr("Yandex Music Likes", "Мои лайки Яндекс Музыки"),
                csvTracks,
                null
        );
    }

    private static Object parseYandexPlaylist(JSONObject result, String oauthToken, String fallbackTitle)
            throws IOException, JSONException, ReflectiveOperationException {
        if (result == null) {
            throw new IllegalStateException(BridgeUi.tr(
                    "Playlist is private or unavailable",
                    "Плейлист скрыт настройками приватности или не найден"
            ));
        }
        String title = result.optString("title", fallbackTitle);
        if (title.isEmpty()) title = fallbackTitle;
        String cover = yandexCover(result.optJSONObject("cover"));
        JSONArray items = result.optJSONArray("tracks");
        if (items == null || items.length() == 0) {
            throw new IllegalStateException(BridgeUi.tr("Playlist contains no tracks", "В плейлисте нет треков"));
        }

        List<Object> csvTracks = new ArrayList<>();
        List<String> missingIds = new ArrayList<>();
        Map<Integer, String> missingIndex = new LinkedHashMap<>();
        for (int i = 0; i < items.length(); i++) {
            JSONObject wrapper = items.optJSONObject(i);
            if (wrapper == null) continue;
            JSONObject inner = wrapper.optJSONObject("track");
            if (inner == null && wrapper.has("title")) inner = wrapper;
            if (inner != null && !inner.optString("title").isEmpty()) {
                Object csv = toCsvTrack(inner);
                if (csv != null) csvTracks.add(csv);
            } else {
                String tid = wrapper.optString("id");
                if (!tid.isEmpty()) {
                    missingIndex.put(csvTracks.size() + missingIds.size(), tid);
                    missingIds.add(tid);
                }
            }
        }
        if (!missingIds.isEmpty()) {
            csvTracks.addAll(hydrateTracksByIds(missingIds, oauthToken));
        }
        if (csvTracks.isEmpty()) {
            throw new IllegalStateException(BridgeUi.tr("No playable tracks found", "Не найдено треков для импорта"));
        }
        return buildImportedPlaylistData(title, csvTracks, cover);
    }

    private static Object parseYandexAlbum(JSONObject result)
            throws JSONException, ReflectiveOperationException {
        if (result == null) {
            throw new IllegalStateException(BridgeUi.tr("Album not found", "Альбом не найден"));
        }
        String albumTitle = result.optString("title", "Yandex Album");
        String cover = coverUriToHttps(result.optString("coverUri"));
        JSONArray volumes = result.optJSONArray("volumes");
        List<Object> csvTracks = new ArrayList<>();
        if (volumes != null) {
            for (int v = 0; v < volumes.length(); v++) {
                JSONArray vol = volumes.optJSONArray(v);
                if (vol == null) continue;
                for (int i = 0; i < vol.length(); i++) {
                    Object csv = toCsvTrack(vol.optJSONObject(i));
                    if (csv != null) csvTracks.add(csv);
                }
            }
        }
        if (csvTracks.isEmpty()) {
            throw new IllegalStateException(BridgeUi.tr("Album has no tracks", "В альбоме нет треков"));
        }
        return buildImportedPlaylistData(albumTitle, csvTracks, cover);
    }

    private static Object parseYandexTrackList(JSONArray arr, String cover, String titleFallback)
            throws ReflectiveOperationException {
        List<Object> csvTracks = new ArrayList<>();
        String derivedTitle = titleFallback;
        String derivedCover = cover;
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject track = arr.optJSONObject(i);
                Object csv = toCsvTrack(track);
                if (csv != null) {
                    csvTracks.add(csv);
                    if (derivedCover == null && track != null) {
                        derivedCover = coverUriToHttps(track.optString("coverUri"));
                    }
                    if (i == 0 && arr.length() == 1 && track != null && !track.optString("title").isEmpty()) {
                        derivedTitle = track.optString("title");
                    }
                }
            }
        }
        if (csvTracks.isEmpty()) {
            throw new IllegalStateException(BridgeUi.tr("No tracks returned by Yandex Music", "Яндекс Музыка не вернула треки"));
        }
        return buildImportedPlaylistData(derivedTitle, csvTracks, derivedCover);
    }

    private static List<Object> hydrateTracksByIds(List<String> ids, String oauthToken)
            throws IOException, JSONException, ReflectiveOperationException {
        List<Object> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        List<String> clean = new ArrayList<>(ids.size());
        for (String id : ids) {
            if (id != null && !id.isEmpty() && seen.add(id)) clean.add(id);
        }
        for (int start = 0; start < clean.size(); start += 80) {
            int end = Math.min(clean.size(), start + 80);
            StringBuilder form = new StringBuilder("track-ids=");
            for (int i = start; i < end; i++) {
                if (i > start) form.append(',');
                form.append(URLEncoder.encode(clean.get(i), "UTF-8"));
            }
            JSONObject resp = yandexPostForm("/tracks", form.toString(), oauthToken);
            JSONArray tracks = resp.optJSONArray("result");
            if (tracks == null) continue;
            for (int i = 0; i < tracks.length(); i++) {
                Object csv = toCsvTrack(tracks.optJSONObject(i));
                if (csv != null) out.add(csv);
            }
        }
        return out;
    }

    private static Object toCsvTrack(JSONObject track) throws ReflectiveOperationException {
        if (track == null) return null;
        String title = track.optString("title").trim();
        if (title.isEmpty()) return null;
        String version = track.optString("version").trim();
        if (!version.isEmpty() && !title.toLowerCase(Locale.ROOT).contains(version.toLowerCase(Locale.ROOT))) {
            title = title + " (" + version + ")";
        }

        StringBuilder artistBuilder = new StringBuilder();
        JSONArray artists = track.optJSONArray("artists");
        if (artists != null) {
            for (int i = 0; i < artists.length() && i < 3; i++) {
                JSONObject a = artists.optJSONObject(i);
                if (a == null) continue;
                String name = a.optString("name").trim();
                if (name.isEmpty()) continue;
                if (artistBuilder.length() > 0) artistBuilder.append(", ");
                artistBuilder.append(name);
            }
        }
        String artist = artistBuilder.toString();

        String album = "";
        JSONArray albums = track.optJSONArray("albums");
        if (albums != null && albums.length() > 0 && albums.optJSONObject(0) != null) {
            String al = albums.optJSONObject(0).optString("title").trim();
            if (!al.isEmpty()) album = al;
        }

        long durationMs = track.optLong("durationMs", 0L);
        Long durationSec = durationMs > 0 ? durationMs / 1000L : null;
        return newCsvTrack(title, artist, album, durationSec);
    }

    private static Object newCsvTrack(String title, String artist, String album, Long durationSec)
            throws ReflectiveOperationException {
        return BridgeImport.track(title, artist, album, durationSec);
    }
    private static Object buildImportedPlaylistData(String title, List<Object> tracks, String coverUrl) {
        return BridgeImport.data(title, tracks, coverUrl);
    }

    private static String yandexCover(JSONObject cover) {
        if (cover == null) return null;
        String uri = cover.optString("uri");
        if (uri.isEmpty()) {
            JSONArray items = cover.optJSONArray("itemsUri");
            if (items != null && items.length() > 0) uri = items.optString(0);
        }
        return coverUriToHttps(uri);
    }

    private static String coverUriToHttps(String uri) {
        if (uri == null || uri.isEmpty()) return null;
        String filled = uri.replace("%%", "400x400");
        if (filled.startsWith("http://") || filled.startsWith("https://")) return filled;
        if (filled.startsWith("//")) return "https:" + filled;
        return "https://" + filled;
    }

    private static String resolveRedirect(String shortUrl) throws IOException {
        HttpURLConnection conn = openYandex(shortUrl, Proxy.NO_PROXY, "GET", null, null);
        try {
            conn.setInstanceFollowRedirects(true);
            conn.getResponseCode();
            return conn.getURL().toString();
        } finally {
            conn.disconnect();
        }
    }

    private static JSONObject yandexGet(String path, String oauthToken) throws IOException, JSONException {
        return yandexRequest(YANDEX_API + path, "GET", null, oauthToken);
    }

    private static JSONObject yandexPostForm(String path, String formBody, String oauthToken) throws IOException, JSONException {
        return yandexRequest(YANDEX_API + path, "POST", formBody.getBytes(StandardCharsets.UTF_8), oauthToken);
    }

    private static JSONObject yandexRequest(String url, String method, byte[] body, String oauthToken)
            throws IOException, JSONException {
        try {
            return executeYandexHttp(url, Proxy.NO_PROXY, method, body, oauthToken);
        } catch (IOException directErr) {
            if (!Route.isActive()) throw directErr;
            return executeYandexHttp(url, Route.tunnel(), method, body, oauthToken);
        }
    }

    private static JSONObject executeYandexHttp(String url, Proxy proxy, String method, byte[] body, String oauthToken)
            throws IOException, JSONException {
        HttpURLConnection conn = openYandex(url, proxy, method, body, oauthToken);
        try {
            if (body != null) {
                conn.setDoOutput(true);
                conn.setFixedLengthStreamingMode(body.length);
                try (OutputStream out = conn.getOutputStream()) {
                    out.write(body);
                }
            }
            int code = conn.getResponseCode();
            if (code == 401 || code == 403) {
                throw new IOException(BridgeUi.tr(
                        "HTTP " + code + " (private playlist or expired OAuth token)",
                        "HTTP " + code + " (плейлист приватный или неверный OAuth-токен)"));
            }
            if (code == 404) {
                throw new IOException(BridgeUi.tr("HTTP 404 (not found on Yandex Music)", "HTTP 404 (ссылка не найдена в Яндекс Музыке)"));
            }
            if (code != HttpURLConnection.HTTP_OK) {
                throw new IOException("HTTP " + code);
            }
            try (InputStream in = conn.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream(8192);
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) != -1) {
                    if (out.size() + n > MAX_BODY_BYTES) throw new IOException("Response too large");
                    out.write(buf, 0, n);
                }
                return new JSONObject(new String(out.toByteArray(), StandardCharsets.UTF_8));
            }
        } finally {
            conn.disconnect();
        }
    }

    private static HttpURLConnection openYandex(String urlStr, Proxy proxy, String method, byte[] body, String oauthToken)
            throws IOException {
        URL url = new URL(urlStr);
        HttpURLConnection conn = (HttpURLConnection) (proxy == null ? url.openConnection(Proxy.NO_PROXY) : url.openConnection(proxy));
        conn.setRequestMethod(method);
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(12000);
        conn.setUseCaches(false);
        conn.setRequestProperty("User-Agent", YANDEX_UA);
        conn.setRequestProperty("Accept", "application/json");
        conn.setRequestProperty("X-Yandex-Music-Client", "YandexMusicAndroid/24023621");
        if (body != null) {
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
        }
        if (oauthToken != null && !oauthToken.isEmpty()) {
            conn.setRequestProperty("Authorization", "OAuth " + oauthToken);
        }
        return conn;
    }

    private static String enc(String value) throws IOException {
        return URLEncoder.encode(value, "UTF-8");
    }

    // ==================== Full Import Runner ====================

    static void startImport(Context context, String rawInput, boolean toFavorites, String customTitle,
                            Consumer<String> onStatus, Consumer<String> onFinish) {
        if (ACTIVE_IMPORT.compareAndSet(false, true)) {
            BridgeImport.start(context, rawInput, toFavorites, customTitle, onStatus, result -> {
                ACTIVE_IMPORT.set(false);
                onFinish.accept(result);
            });
        } else onFinish.accept(BridgeUi.tr("Import in progress", "Импорт уже идёт"));
    }
}
