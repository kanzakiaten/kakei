package io.github.kanzakiaten.kakei;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

/** 画面から届いた予定の一覧と、カレンダーにある予定を照合する。このアプリが登録した予定だけを扱う。 */
final class CalendarPlan {
    static final String ZONE = "Asia/Tokyo";

    /** 登録する予定1件。 */
    static final class Item {
        String key, title, description;
        long start;
        final List<Integer> reminders = new ArrayList<>();

        String hash() {
            return Integer.toHexString((title + "\n" + description).hashCode()) + "." + start + "." + reminders;
        }
    }

    /** カレンダーにある予定1件。uri は登録時に付けた目印。 */
    static final class Row {
        final long id;
        final String uri;

        Row(long id, String uri) {
            this.id = id;
            this.uri = uri;
        }
    }

    interface Store {
        List<Row> rows();
        long insert(Item item, String uri);
        void update(long id, Item item, String uri);
        void delete(long id);
    }

    final String dataId;
    final String end;
    final boolean enabled;
    final List<Item> items = new ArrayList<>();

    CalendarPlan(String json) throws JSONException, ParseException {
        JSONObject o = new JSONObject(json);
        if (o.getInt("schema") != 1) throw new JSONException("schema");
        dataId = o.getString("dataId");
        if (dataId.isEmpty()) throw new JSONException("dataId");
        end = o.optString("end");
        enabled = o.getBoolean("enabled");
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone(ZONE));
        JSONArray a = o.getJSONArray("items");
        for (int i = 0; i < a.length(); i++) {
            JSONObject x = a.getJSONObject(i);
            Item it = new Item();
            it.key = x.getString("key");
            it.title = x.getString("title");
            it.description = x.getString("description");
            it.start = f.parse(x.getString("date") + " " + x.getString("time")).getTime();
            JSONArray r = x.optJSONArray("reminders");
            if (r != null) for (int j = 0; j < r.length(); j++) it.reminders.add(r.getInt(j));
            items.add(it);
        }
    }

    static String mark(String dataId) {
        return "kakei-pocket://event/" + encode(dataId) + "/";
    }

    private static String encode(String s) {
        try {
            return java.net.URLEncoder.encode(s, "UTF-8");
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * 登録済みの予定を目印（なければ控えの ID）で見つけ、キーごとにまとめる。
     * saved は「キー → [予定ID, 内容のハッシュ]」の控え。同じキーの余りは extras に入る。
     */
    static Map<String, Long> owned(List<Row> rows, String dataId, JSONObject saved, List<Long> extras) {
        String prefix = mark(dataId);
        Map<Long, String> byId = new HashMap<>();
        for (java.util.Iterator<String> it = saved.keys(); it.hasNext(); ) {
            String key = it.next();
            JSONArray v = saved.optJSONArray(key);
            if (v != null) byId.put(v.optLong(0), encode(key));
        }
        Map<String, Long> found = new HashMap<>();
        for (Row r : rows) {
            String k = r.uri != null && r.uri.startsWith(prefix) ? r.uri.substring(prefix.length()) : null;
            // 目印が別の家計データのものなら触らない
            if (k == null && (r.uri == null || r.uri.isEmpty())) k = byId.get(r.id);
            if (k == null) continue;
            if (found.containsKey(k)) extras.add(r.id);
            else found.put(k, r.id);
        }
        return found;
    }

    /** カレンダーを予定の一覧に合わせ、新しい控えを返す。 */
    JSONObject apply(Store store, JSONObject saved) throws JSONException {
        List<Long> extras = new ArrayList<>();
        Map<String, Long> found = owned(store.rows(), dataId, saved, extras);
        JSONObject next = new JSONObject();
        for (Item it : items) {
            if (next.has(it.key)) continue;
            String k = encode(it.key), uri = mark(dataId) + k, hash = it.hash();
            Long id = found.remove(k);
            if (id == null) {
                id = store.insert(it, uri);
            } else {
                JSONArray old = saved.optJSONArray(it.key);
                if (old == null || old.optLong(0) != id || !hash.equals(old.optString(1))) store.update(id, it, uri);
            }
            next.put(it.key, new JSONArray().put((long) id).put(hash));
        }
        for (long id : found.values()) store.delete(id);
        for (long id : extras) store.delete(id);
        return next;
    }
}
