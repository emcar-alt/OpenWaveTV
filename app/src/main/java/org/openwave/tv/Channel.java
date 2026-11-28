package org.openwave.tv;

import org.json.JSONObject;

public final class Channel {
    public String id = "";
    public String name = "";
    public String group = "Other";
    public String url = "";
    public String logo = "";
    public String epgId = "";
    public String kind = "live";
    public String playlistId = "";
    public String catchupTemplate = "";
    public int catchupDays = 0;

    public String key() { return playlistId + ":" + id; }

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("id", id); o.put("name", name); o.put("group", group);
            o.put("url", url); o.put("logo", logo); o.put("epgId", epgId);
            o.put("kind", kind); o.put("playlistId", playlistId);
            o.put("catchupTemplate", catchupTemplate); o.put("catchupDays", catchupDays);
        } catch (Exception ignored) { }
        return o;
    }

    public static Channel fromJson(JSONObject o) {
        Channel c = new Channel();
        c.id = o.optString("id"); c.name = o.optString("name");
        c.group = o.optString("group", "Other"); c.url = o.optString("url");
        c.logo = o.optString("logo"); c.epgId = o.optString("epgId");
        c.kind = o.optString("kind", "live"); c.playlistId = o.optString("playlistId");
        c.catchupTemplate = o.optString("catchupTemplate");
        c.catchupDays = o.optInt("catchupDays");
        return c;
    }
}
