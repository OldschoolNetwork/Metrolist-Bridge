package music.bridge;

import static music.bridge.WebSearch.child;

import android.os.SystemClock;
import android.util.Log;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

public final class WebHome {
    private static final String MUSIC_CHANNEL = "UC-9-kyTW8ZkZNDHQJ6FgpwQ";
    private static final long CACHE_MS = 5 * 60_000L;
    private static final long RETRY_MS = 15_000L;
    private static List<Shelf> cachedShelves = Collections.emptyList();
    private static long cacheUntil;

    private WebHome() {}

    static synchronized List<Shelf> musicShelves() throws ReflectiveOperationException {
        if (SystemClock.elapsedRealtime() < cacheUntil) return cachedShelves;
        long cacheDuration = RETRY_MS;
        try {
            JSONObject page = WebSearch.request("browse", new JSONObject().put("browseId", MUSIC_CHANNEL));
            List<Shelf> shelves = parseMusicShelves(page);
            if (!shelves.isEmpty()) {
                cachedShelves = shelves;
                cacheDuration = CACHE_MS;
            }
        } catch (IOException | JSONException e) {
            Log.i("MusicBridge", "Public music browse: " + e.getClass().getSimpleName());
        } finally {
            cacheUntil = SystemClock.elapsedRealtime() + cacheDuration;
        }
        return cachedShelves;
    }

    private static List<Shelf> parseMusicShelves(JSONObject page) throws ReflectiveOperationException {
        JSONArray tabs = child(page, "contents", "twoColumnBrowseResultsRenderer").optJSONArray("tabs");
        if (tabs == null) return Collections.emptyList();
        for (int i = 0; i < tabs.length(); i++) {
            JSONObject tab = child(tabs.optJSONObject(i), "tabRenderer");
            if (!tab.optBoolean("selected")) continue;
            JSONArray contents = child(tab, "content", "richGridRenderer").optJSONArray("contents");
            if (contents != null) return parseGrid(contents);
        }
        return Collections.emptyList();
    }

    private static List<Shelf> parseGrid(JSONArray grid) throws ReflectiveOperationException {
        WebSearch.VideoItems items = new WebSearch.VideoItems(null);
        List<Shelf> shelves = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < grid.length() && shelves.size() < 4; i++) {
            JSONObject section = child(grid.optJSONObject(i), "richSectionRenderer", "content", "richShelfRenderer");
            String title = WebSearch.simpleText(child(section, "title"));
            JSONArray entries = section.optJSONArray("contents");
            if (title.isEmpty() || entries == null) continue;
            List<Object> videos = new ArrayList<>();
            for (int j = 0; j < entries.length() && videos.size() < 12; j++) {
                JSONObject video = child(entries.optJSONObject(j), "richItemRenderer", "content", "lockupViewModel");
                if (!"LOCKUP_CONTENT_TYPE_VIDEO".equals(video.optString("contentType"))) continue;
                JSONObject metadata = child(video, "metadata", "lockupMetadataViewModel");
                String id = video.optString("contentId");
                String name = child(metadata, "title").optString("content");
                if (!WebSearch.validVideo(id, name) || !seen.add(id)) continue;
                JSONObject row = first(child(metadata, "metadata", "contentMetadataViewModel").optJSONArray("metadataRows"));
                JSONObject byline = child(first(row.optJSONArray("metadataParts")), "text");
                JSONObject owner = child(first(byline.optJSONArray("commandRuns")), "onTap", "innertubeCommand", "browseEndpoint");
                JSONObject image = child(video, "contentImage", "thumbnailViewModel");
                JSONObject overlay = child(first(image.optJSONArray("overlays")), "thumbnailBottomOverlayViewModel");
                String duration = child(first(overlay.optJSONArray("badges")), "thumbnailBadgeViewModel").optString("text");
                videos.add(items.create(id, name, owner.optString("browseId"), byline.optString("content"), duration,
                        "MUSIC_VIDEO_TYPE_UNSPECIFIED_VIDEO"));
            }
            if (!videos.isEmpty()) shelves.add(new Shelf(title, videos));
        }
        return shelves;
    }

    private static JSONObject first(JSONArray items) {
        return items == null ? null : items.optJSONObject(0);
    }

    static final class Shelf {
        final String title;
        final List<Object> videos;

        Shelf(String title, List<Object> videos) {
            this.title = title;
            this.videos = videos;
        }
    }
}
