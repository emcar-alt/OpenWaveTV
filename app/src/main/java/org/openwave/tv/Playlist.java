package org.openwave.tv;

import org.json.JSONObject;
import java.util.UUID;

public final class Playlist {
    public String id = UUID.randomUUID().toString();
    public String name = "Playlist";
    public String type = "m3u";
    public String source = "";
    public String username = "";
    public String password = "";
    public String epgUrl = "";
    public long updatedAt = 0;

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("id", id); o.put("name", name); o.put("type", type);
            o.put("source", source); o.put("username", username);
            o.put("password", password); o.put("epgUrl", epgUrl);
            o.put("updatedAt", updatedAt);
        } catch (Exception ignored) { }
        return o;
    }

    public static Playlist fromJson(JSONObject o) {
        Playlist p = new Playlist();
        p.id = o.optString("id", p.id); p.name = o.optString("name", p.name);
        p.type = o.optString("type", p.type); p.source = o.optString("source");
        p.username = o.optString("username"); p.password = o.optString("password");
        p.epgUrl = o.optString("epgUrl"); p.updatedAt = o.optLong("updatedAt");
        return p;
    }
}
