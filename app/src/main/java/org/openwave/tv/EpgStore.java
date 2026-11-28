package org.openwave.tv;

import android.content.Context;
import android.util.Xml;
import org.json.JSONArray;
import org.json.JSONObject;
import org.xmlpull.v1.XmlPullParser;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public final class EpgStore {
    private final Context context;
    private final Map<String, List<Programme>> data = new HashMap<>();
    public EpgStore(Context context) { this.context = context.getApplicationContext(); load(); }

    public Programme current(Channel c) {
        long now = System.currentTimeMillis();
        for (Programme p : entries(c)) if (p.start <= now && p.stop > now) return p;
        return null;
    }
    public Programme next(Channel c) {
        long now = System.currentTimeMillis();
        for (Programme p : entries(c)) if (p.start > now) return p;
        return null;
    }
    public List<Programme> entries(Channel c) {
        List<Programme> list = data.get(c.playlistId + ":" + c.epgId);
        return list == null ? new ArrayList<>() : list;
    }

    public int refresh(Playlist playlist, List<Channel> channels) throws Exception {
        if (playlist.epgUrl.isEmpty()) throw new Exception("Set an XMLTV guide URL for this playlist first");
        Set<String> wanted = new HashSet<>();
        for (Channel c : channels) if (!c.epgId.isEmpty()) wanted.add(c.epgId);
        Map<String, List<Programme>> updated = new HashMap<>();
        long earliest = System.currentTimeMillis() - 7L * 86400000L;
        long latest = System.currentTimeMillis() + 7L * 86400000L;
        int count = 0;
        try (InputStream in = Network.open(playlist.epgUrl, context.getContentResolver())) {
            XmlPullParser xml = Xml.newPullParser();
            xml.setInput(in, "UTF-8");
            Programme current = null;
            String field = "";
            for (int event = xml.getEventType(); event != XmlPullParser.END_DOCUMENT; event = xml.next()) {
                if (event == XmlPullParser.START_TAG) {
                    String tag = xml.getName();
                    if (tag.equals("programme")) {
                        current = new Programme();
                        current.channel = xml.getAttributeValue(null, "channel");
                        current.start = parseTime(xml.getAttributeValue(null, "start"));
                        current.stop = parseTime(xml.getAttributeValue(null, "stop"));
                    } else if (current != null && (tag.equals("title") || tag.equals("desc"))) field = tag;
                } else if (event == XmlPullParser.TEXT && current != null) {
                    if (field.equals("title")) current.title += xml.getText();
                    if (field.equals("desc")) current.description += xml.getText();
                } else if (event == XmlPullParser.END_TAG) {
                    String tag = xml.getName();
                    if (tag.equals("programme") && current != null) {
                        if (wanted.contains(current.channel) && current.stop >= earliest && current.start <= latest) {
                            String key = playlist.id + ":" + current.channel;
                            updated.computeIfAbsent(key, ignored -> new ArrayList<>()).add(current);
                            count++;
                        }
                        current = null;
                    }
                    if (tag.equals("title") || tag.equals("desc")) field = "";
                }
            }
        }
        for (List<Programme> list : updated.values()) list.sort((a, b) -> Long.compare(a.start, b.start));
        data.keySet().removeIf(key -> key.startsWith(playlist.id + ":"));
        data.putAll(updated);
        save();
        return count;
    }

    private static long parseTime(String value) {
        if (value == null || value.length() < 12) return 0;
        String clean = value.trim();
        try {
            String format = clean.length() >= 19 ? "yyyyMMddHHmmss Z" : clean.length() >= 17 ? "yyyyMMddHHmm Z" : "yyyyMMddHHmm";
            Date date = new SimpleDateFormat(format, Locale.US).parse(clean);
            return date == null ? 0 : date.getTime();
        } catch (Exception e) { return 0; }
    }
    private void save() {
        JSONObject all = new JSONObject();
        try {
            for (Map.Entry<String, List<Programme>> item : data.entrySet()) {
                JSONArray array = new JSONArray();
                for (Programme p : item.getValue()) array.put(p.toJson());
                all.put(item.getKey(), array);
            }
            File file = new File(context.getFilesDir(), "epg.json");
            try (FileOutputStream out = new FileOutputStream(file)) { out.write(all.toString().getBytes(StandardCharsets.UTF_8)); }
        } catch (Exception ignored) { }
    }
    private void load() {
        File file = new File(context.getFilesDir(), "epg.json");
        if (!file.exists()) return;
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] bytes = new byte[(int) file.length()];
            int n = in.read(bytes);
            if (n < 0) return;
            JSONObject all = new JSONObject(new String(bytes, 0, n, StandardCharsets.UTF_8));
            for (java.util.Iterator<String> it = all.keys(); it.hasNext(); ) {
                String key = it.next();
                JSONArray array = all.getJSONArray(key);
                List<Programme> list = new ArrayList<>();
                for (int i = 0; i < array.length(); i++) list.add(Programme.fromJson(array.getJSONObject(i)));
                data.put(key, list);
            }
        } catch (Exception ignored) { }
    }
}
