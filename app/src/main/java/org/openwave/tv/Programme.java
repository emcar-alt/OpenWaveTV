package org.openwave.tv;

import org.json.JSONObject;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public final class Programme {
    public String channel = "";
    public String title = "";
    public String description = "";
    public long start;
    public long stop;

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try { o.put("channel", channel); o.put("title", title); o.put("description", description); o.put("start", start); o.put("stop", stop); }
        catch (Exception ignored) { }
        return o;
    }
    public static Programme fromJson(JSONObject o) {
        Programme p = new Programme();
        p.channel = o.optString("channel"); p.title = o.optString("title");
        p.description = o.optString("description"); p.start = o.optLong("start"); p.stop = o.optLong("stop");
        return p;
    }
    public String timeLabel() {
        return new SimpleDateFormat("h:mm a", Locale.getDefault()).format(new Date(start));
    }
}
