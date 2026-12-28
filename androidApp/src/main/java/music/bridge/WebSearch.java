package music.bridge;

import android.os.Looper;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Constructor;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

public final class WebSearch {
    static final String MODEL = "com.metrolist.shared.model.";
    private static final String CLIENT_VERSION = "2.20261126.01.00";
    private static final int MAX_BODY_BYTES = 2 * 1024 * 1024;
    private static final int MAX_RESULTS = 12;

    private WebSearch() {}

    public static List<Object> radio(String skipSeedId) throws Exception {
        JSONObject request = new JSONObject().put("videoId", skipSeedId).put("playlistId", "RDAMVM" + skipSeedId);
        JSONObject response = request("next", request);
        JSONObject panel = child(response, "contents", "twoColumnWatchNextResults", "playlist", "playlist");
        JSONArray contents = panel.optJSONArray("contents");
        if (contents == null) return Collections.emptyList();
        Set<String> seen = new HashSet<>();
        List<Object> tracks = new ArrayList<>();
        for (int i = 0; i < contents.length() && tracks.size() < 25; i++) {
            JSONObject video = child(contents.optJSONObject(i), "playlistPanelVideoRenderer");
            String id = video.optString("videoId");
            if (id.equals(skipSeedId)) continue;
            String title = WebSearch.simpleText(child(video, "title"));
            if (!WebSearch.validVideo(id, title) || !seen.add(id) || !video.optBoolean("isPlayable", true)) continue;
            JSONObject byline = child(video, "shortBylineText");
            if (byline.length() == 0) byline = child(video, "longBylineText");
            JSONArray runs = byline.optJSONArray("runs");
            JSONObject first = runs == null ? null : runs.optJSONObject(0);
            String artistId = child(first, "navigationEndpoint", "browseEndpoint").optString("browseId");
            JSONObject watch = child(video, "navigationEndpoint", "watchEndpoint");
            String videoType = child(watch, "watchEndpointMusicSupportedConfigs", "watchEndpointMusicConfig")
                    .optString("musicVideoType", "MUSIC_VIDEO_TYPE_UNSPECIFIED_VIDEO");
            String lengthText = WebSearch.simpleText(child(video, "lengthText"));
            Long duration = parseLength(lengthText);
            String thumb = WebSearch.bestThumbnail(child(video, "thumbnail"));
            tracks.add(BridgeCatalog.song(id, title, artistId, WebSearch.simpleText(byline), duration, videoType, thumb));
        }
        return tracks;
    }

    private static Long parseLength(String value) {
        if (!value.matches("[0-9]{1,3}(:[0-9]{2}){1,2}")) return null;
        long seconds = 0;
        for (String segment : value.split(":")) seconds = seconds * 60 + Integer.parseInt(segment);
        return seconds;
    }

    static List<Object> search(String query, String type) throws Exception {
        return parseVideos(request("search", new JSONObject().put("query", query)), null, type);
    }

    static JSONObject request(String operation, JSONObject payload) throws IOException, JSONException {
        return request(operation, payload, Route.activeProxyOrDirect(), Collections.emptyMap());
    }

    static JSONObject request(String operation, JSONObject payload, Proxy proxy, Map<String, String> headers)
            throws IOException, JSONException {
        JSONObject client = new JSONObject().put("clientName", "WEB").put("clientVersion", CLIENT_VERSION)
                .put("hl", Locale.getDefault().getLanguage());
        if (headers.containsKey("X-Goog-Visitor-Id")) {
            client.put("visitorData", headers.get("X-Goog-Visitor-Id"));
        }
        byte[] body = payload.put("context", new JSONObject().put("client", client))
                .toString().getBytes(StandardCharsets.UTF_8);
        URL url = new URL("https://www.youtube.com/youtubei/v1/" + operation + "?prettyPrint=false");
        HttpURLConnection request = (HttpURLConnection) (proxy == null ? url.openConnection(Proxy.NO_PROXY) : url.openConnection(proxy));
        request.setRequestMethod("POST");
        request.setConnectTimeout(8000);
        request.setReadTimeout(8000);
        request.setInstanceFollowRedirects(false);
        request.setUseCaches(false);
        request.setRequestProperty("Content-Type", "application/json");
        request.setRequestProperty("Origin", "https://www.youtube.com");
        request.setRequestProperty("X-Youtube-Client-Name", "1");
        request.setRequestProperty("X-Youtube-Client-Version", CLIENT_VERSION);
        request.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0");
        for (Map.Entry<String, String> header : headers.entrySet()) {
            request.setRequestProperty(header.getKey(), header.getValue());
        }
        request.setDoOutput(true);
        request.setFixedLengthStreamingMode(body.length);
        try {
            try (OutputStream output = request.getOutputStream()) { output.write(body); }
            int status = request.getResponseCode();
            if (status != HttpURLConnection.HTTP_OK) throw new HttpStatusException(status);
            try (InputStream input = request.getInputStream()) {
                ByteArrayOutputStream result = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (result.size() + count > MAX_BODY_BYTES) throw new IOException("YouTube response too large");
                    result.write(buffer, 0, count);
                }
                return new JSONObject(new String(result.toByteArray(), StandardCharsets.UTF_8));
            }
        } finally {
            request.disconnect();
        }
    }

    static final class HttpStatusException extends IOException {
        final int status;

        HttpStatusException(int status) {
            super("YouTube HTTP " + status);
            this.status = status;
        }
    }

    private static List<Object> parseVideos(JSONObject result, Class<?> song, String videoType) throws ReflectiveOperationException {
        JSONArray sections = child(result, "contents", "twoColumnSearchResultsRenderer", "primaryContents", "sectionListRenderer")
                .optJSONArray("contents");
        if (sections == null) return Collections.emptyList();
        VideoItems videoItems = new VideoItems(song);
        List<Object> videos = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < sections.length(); i++) {
            JSONArray items = child(sections.optJSONObject(i), "itemSectionRenderer").optJSONArray("contents");
            if (items == null) continue;
            for (int j = 0; j < items.length() && videos.size() < MAX_RESULTS; j++) {
                JSONObject video = child(items.optJSONObject(j), "videoRenderer");
                String id = video.optString("videoId");
                String title = simpleText(child(video, "title"));
                if (!validVideo(id, title) || !seen.add(id)) continue;
                JSONObject owner = child(video, "ownerText");
                String ownerName = simpleText(owner);
                JSONArray ownerRuns = owner.optJSONArray("runs");
                String ownerId = ownerRuns == null ? "" : child(ownerRuns.optJSONObject(0), "navigationEndpoint", "browseEndpoint").optString("browseId");
                String thumbnail = bestThumbnail(child(video, "thumbnail"));
                videos.add(videoItems.create(id, title, ownerId, ownerName,
                        durationSeconds(simpleText(child(video, "lengthText"))), videoType, thumbnail, false));
            }
            if (videos.size() >= MAX_RESULTS) break;
        }
        return videos;
    }

    static String bestThumbnail(JSONObject thumbnailContainer) {
        if (thumbnailContainer == null) return null;
        JSONArray list = thumbnailContainer.optJSONArray("thumbnails");
        if (list == null || list.length() == 0) return null;
        for (int i = list.length() - 1; i >= 0; i--) {
            String url = child(list.optJSONObject(i)).optString("url");
            if (url.isEmpty()) continue;
            if (url.startsWith("//")) return "https:" + url;
            return url;
        }
        return null;
    }

    static boolean validVideo(String id, String title) {
        return id.matches("[A-Za-z0-9_-]{11}") && !title.trim().isEmpty();
    }

    static final class VideoItems {
        VideoItems(Class<?> ignored) {}
        Object create(String id, String title, String ownerId, String ownerName, String duration, String type) {
            return create(id, title, ownerId, ownerName, durationSeconds(duration), type, null, false);
        }
        Object create(String id, String title, String ownerId, String ownerName, Long duration, String type,
                      String thumbnail, boolean explicit) {
            return BridgeCatalog.song(id, title, ownerId, ownerName, duration, type, thumbnail);
        }
    }

    static JSONObject child(JSONObject value, String... path) {
        for (String segment : path) {
            if (value == null) break;
            value = value.optJSONObject(segment);
        }
        return value == null ? new JSONObject() : value;
    }

    static String simpleText(JSONObject text) {
        String compact = text.optString("simpleText");
        if (!compact.isEmpty()) return compact;
        JSONArray runs = text.optJSONArray("runs");
        if (runs == null) return "";
        StringBuilder joined = new StringBuilder();
        for (int i = 0; i < runs.length(); i++) joined.append(child(runs.optJSONObject(i)).optString("text"));
        return joined.toString();
    }

    private static Long durationSeconds(String value) {
        if (!value.matches("[0-9]{1,3}(:[0-9]{2}){1,2}")) return null;
        long seconds = 0;
        for (String segment : value.split(":")) seconds = seconds * 60 + Integer.parseInt(segment);
        return seconds;
    }
}
