package music.bridge;

import static music.bridge.WebSearch.child;

import android.os.Looper;
import android.util.Log;
import java.io.IOException;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

public final class WebArtist {
    private static final Pattern MUSIC = Pattern.compile(
            "(?i)\\b(?:official (?:music |lyric(?:s)? )?video|official (?:audio|visuali[sz]er))\\b");

    private WebArtist() {}

    static List<Object> officialSongs(String channelId, Class<?> songType)
            throws IOException, JSONException, ReflectiveOperationException {
        JSONObject response = WebSearch.request("browse", new JSONObject().put("browseId", channelId));
        JSONObject info = child(response, "metadata", "channelMetadataRenderer");
        String artist = info.optString("title");
        JSONArray tabs = child(response, "contents", "twoColumnBrowseResultsRenderer").optJSONArray("tabs");
        WebSearch.VideoItems factory = new WebSearch.VideoItems(songType);
        List<Object> result = new ArrayList<>();
        if (tabs == null) return result;
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < tabs.length(); i++) {
            JSONObject tab = child(tabs.optJSONObject(i), "tabRenderer");
            if (!tab.optBoolean("selected")) continue;
            JSONArray sections = child(tab, "content", "sectionListRenderer").optJSONArray("contents");
            if (sections == null) continue;
            for (int j = 0; j < sections.length() && result.size() < 16; j++) {
                JSONArray contents = child(sections.optJSONObject(j), "itemSectionRenderer").optJSONArray("contents");
                if (contents == null) continue;
                for (int k = 0; k < contents.length() && result.size() < 16; k++) {
                    JSONArray entries = child(contents.optJSONObject(k), "shelfRenderer", "content", "horizontalListRenderer")
                            .optJSONArray("items");
                    if (entries == null) continue;
                    for (int n = 0; n < entries.length() && result.size() < 16; n++) {
                        JSONObject video = child(entries.optJSONObject(n), "lockupViewModel");
                        if (!"LOCKUP_CONTENT_TYPE_VIDEO".equals(video.optString("contentType"))) continue;
                        String id = video.optString("contentId");
                        String name = child(video, "metadata", "lockupMetadataViewModel", "title").optString("content");
                        if (!WebSearch.validVideo(id, name) || !MUSIC.matcher(name).find() || !seen.add(id)) continue;
                        // The channel's official clip is played in audio mode from the artist's song queue.
                        result.add(factory.create(id, name, channelId, artist, "", null));
                    }
                }
            }
            break;
        }
        return result;
    }
}
