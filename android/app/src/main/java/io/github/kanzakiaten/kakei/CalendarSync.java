package io.github.kanzakiaten.kakei;

import android.Manifest;
import android.accounts.Account;
import android.accounts.AccountManager;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.provider.CalendarContract;
import android.provider.CalendarContract.Calendars;
import android.provider.CalendarContract.Events;
import android.provider.CalendarContract.Reminders;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** 端末のGoogleカレンダーへ、家計ポケットの予定を書き込む。ほかの予定は読み取りも変更もしない。 */
final class CalendarSync {
    private static final String GOOGLE = "com.google";
    private static final long LENGTH = 15 * 60000L;

    private final Context context;
    private final ContentResolver resolver;
    private final SharedPreferences prefs;

    CalendarSync(Context c) {
        context = c.getApplicationContext();
        resolver = context.getContentResolver();
        prefs = context.getSharedPreferences("calendar", Context.MODE_PRIVATE);
    }

    boolean permitted() {
        return context.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED
            && context.checkSelfPermission(Manifest.permission.WRITE_CALENDAR) == PackageManager.PERMISSION_GRANTED;
    }

    /** 画面からの依頼を実行する。失敗は例外の文章で返す。 */
    synchronized JSONObject run(String action, JSONObject data) throws Exception {
        if (action.equals("disconnect")) {
            prefs.edit().putBoolean("enabled", false).remove("error").apply();
            return new JSONObject();
        }
        if (!permitted()) throw new Exception("カレンダーへのアクセスが許可されていません。");
        switch (action) {
            case "list": return new JSONObject().put("calendars", calendars());
            case "select": select(data); return status();
            case "sync": sync(); return status();
            case "status": return status();
            case "remove": remove(); return new JSONObject();
            default: throw new Exception("この操作には対応していません。");
        }
    }

    void savePlan(String json) throws Exception {
        new CalendarPlan(json);  // 読めない内容なら、ここで止める
        prefs.edit().putString("plan", json).apply();
    }

    private Cursor calendarRows(String where, String... args) {
        return resolver.query(Calendars.CONTENT_URI, new String[]{Calendars._ID, Calendars.ACCOUNT_NAME,
            Calendars.CALENDAR_DISPLAY_NAME, Calendars.SYNC_EVENTS, Calendars.MAX_REMINDERS},
            Calendars.ACCOUNT_TYPE + "='" + GOOGLE + "' AND " + Calendars.CALENDAR_ACCESS_LEVEL + ">=" + Calendars.CAL_ACCESS_CONTRIBUTOR + where,
            args, Calendars.ACCOUNT_NAME + "," + Calendars.IS_PRIMARY + " DESC," + Calendars.CALENDAR_DISPLAY_NAME);
    }

    private JSONArray calendars() throws JSONException {
        JSONArray out = new JSONArray();
        try (Cursor c = calendarRows("")) {
            while (c != null && c.moveToNext()) {
                out.put(new JSONObject().put("id", c.getString(0)).put("account", c.getString(1))
                    .put("name", c.getString(2)).put("sync", c.getInt(3) == 1));
            }
        }
        return out;
    }

    private void select(JSONObject data) throws Exception {
        String id = data.getString("calendarId"), plan = data.getJSONObject("plan").toString();
        savePlan(plan);
        try (Cursor c = calendarRows(" AND " + Calendars._ID + "=?", id)) {
            if (c == null || !c.moveToFirst()) throw new Exception("選んだカレンダーが見つかりません。一覧を更新してください。");
            SharedPreferences.Editor e = prefs.edit();
            if (!id.equals(prefs.getString("calendarId", ""))) e.remove("events").remove("eventsData");
            e.putString("calendarId", id).putString("account", c.getString(1)).putString("name", c.getString(2))
                .putBoolean("enabled", true).remove("lastLocalWrite").remove("eventCount").apply();
        }
        sync();
    }

    synchronized void sync() throws Exception {
        if (!prefs.getBoolean("enabled", false)) return;
        try {
            if (!permitted()) throw new Exception("カレンダーへのアクセスが許可されていません。");
            CalendarPlan plan = new CalendarPlan(prefs.getString("plan", ""));
            if (!plan.enabled) {
                prefs.edit().putString("message", "予定の追加は止めています。登録済みの予定は残っています。").remove("error").apply();
                return;
            }
            String id = prefs.getString("calendarId", "");
            int max;
            try (Cursor c = calendarRows(" AND " + Calendars._ID + "=? AND " + Calendars.ACCOUNT_NAME + "=?", id, prefs.getString("account", ""))) {
                if (c == null || !c.moveToFirst()) throw new Exception("連携先のカレンダーが見つかりません。もう一度選んでください。");
                max = c.isNull(4) ? 5 : c.getInt(4);
            }
            boolean limited = false;
            for (CalendarPlan.Item it : plan.items) if (it.reminders.size() > max) limited = true;
            JSONObject next = plan.apply(new Store(id, max), saved(plan.dataId));
            prefs.edit().putString("events", next.toString()).putString("eventsData", plan.dataId)
                .putLong("lastLocalWrite", System.currentTimeMillis()).putInt("eventCount", next.length())
                .putString("planThrough", plan.end).putBoolean("reminderLimited", limited)
                .remove("message").remove("error").apply();
        } catch (Exception e) {
            String m = e.getMessage();
            prefs.edit().putString("error", m == null ? "カレンダーを更新できませんでした。" : m).apply();
            throw e;
        }
    }

    private JSONObject saved(String dataId) throws JSONException {
        return dataId.equals(prefs.getString("eventsData", "")) ? new JSONObject(prefs.getString("events", "{}")) : new JSONObject();
    }

    private void remove() throws Exception {
        CalendarPlan plan = new CalendarPlan(prefs.getString("plan", ""));
        Store store = new Store(prefs.getString("calendarId", ""), 0);
        List<Long> ids = new ArrayList<>();
        ids.addAll(CalendarPlan.owned(store.rows(), plan.dataId, saved(plan.dataId), ids).values());
        for (long id : ids) store.delete(id);
        prefs.edit().clear().apply();
    }

    JSONObject status() throws JSONException {
        boolean ok = permitted(), on = prefs.getBoolean("enabled", false);
        JSONObject o = new JSONObject().put("permission", ok).put("enabled", on)
            .put("calendarId", prefs.getString("calendarId", "")).put("account", prefs.getString("account", ""))
            .put("name", prefs.getString("name", "")).put("message", prefs.getString("message", ""))
            .put("error", on ? prefs.getString("error", "") : "")
            .put("lastLocalWrite", prefs.getLong("lastLocalWrite", 0)).put("eventCount", prefs.getInt("eventCount", 0))
            .put("planThrough", prefs.getString("planThrough", "")).put("reminderLimited", prefs.getBoolean("reminderLimited", false));
        if (ok && on) syncSettings(o);
        return o;
    }

    /** 端末 → アカウント → カレンダーの順に、同期の設定を調べる。 */
    private void syncSettings(JSONObject o) throws JSONException {
        String name = prefs.getString("account", ""), master = "unknown", account = "unknown", calendar = "unknown";
        boolean visible = false;
        try {
            master = ContentResolver.getMasterSyncAutomatically() ? "on" : "off";
            for (Account a : AccountManager.get(context).getAccountsByType(GOOGLE)) {
                if (!a.name.equals(name)) continue;
                visible = true;
                account = ContentResolver.getSyncAutomatically(a, CalendarContract.AUTHORITY) ? "on" : "off";
            }
            try (Cursor c = calendarRows(" AND " + Calendars._ID + "=?", prefs.getString("calendarId", ""))) {
                if (c != null && c.moveToFirst()) calendar = c.getInt(3) == 1 ? "on" : "off";
            }
        } catch (RuntimeException e) {
            // 読み取れない項目は「確認できません」のままにする
        }
        String state = master.equals("off") ? "master_off" : account.equals("off") ? "account_off" : calendar.equals("off") ? "calendar_off"
            : master.equals("on") && account.equals("on") && calendar.equals("on") ? "ready" : "unknown";
        o.put("syncDiagnosticsVersion", 1).put("syncState", state).put("masterSyncState", master)
            .put("accountSyncState", account).put("calendarSyncState", calendar)
            .put("accountAccess", visible ? "visible" : "not_visible").put("syncCheckedAt", System.currentTimeMillis());
    }

    /** 選んだカレンダーの読み書き。 */
    private final class Store implements CalendarPlan.Store {
        private final String calendarId;
        private final int maxReminders;

        Store(String calendarId, int maxReminders) {
            this.calendarId = calendarId;
            this.maxReminders = maxReminders;
        }

        @Override
        public List<CalendarPlan.Row> rows() {
            List<CalendarPlan.Row> out = new ArrayList<>();
            // 目印が同期で消えた場合に備え、説明の書き出しでも探す（控えの ID と一致したものだけ使う）
            try (Cursor c = resolver.query(Events.CONTENT_URI, new String[]{Events._ID, Events.CUSTOM_APP_URI},
                Events.CALENDAR_ID + "=? AND " + Events.DELETED + "=0 AND (" + Events.CUSTOM_APP_PACKAGE + "=? OR " + Events.DESCRIPTION + " LIKE ?)",
                new String[]{calendarId, context.getPackageName(), "家計ポケット%"}, Events._ID)) {
                // 読めないまま進むと同じ予定を重ねて登録してしまう
                if (c == null) throw new IllegalStateException("カレンダーを読み取れませんでした。");
                while (c.moveToNext()) out.add(new CalendarPlan.Row(c.getLong(0), c.getString(1)));
            }
            return out;
        }

        private ContentValues values(CalendarPlan.Item it, String uri) {
            ContentValues v = new ContentValues();
            v.put(Events.TITLE, it.title);
            v.put(Events.DESCRIPTION, it.description);
            v.put(Events.DTSTART, it.start);
            v.put(Events.DTEND, it.start + LENGTH);
            v.put(Events.EVENT_TIMEZONE, CalendarPlan.ZONE);
            v.put(Events.AVAILABILITY, Events.AVAILABILITY_FREE);
            v.put(Events.CUSTOM_APP_PACKAGE, context.getPackageName());
            v.put(Events.CUSTOM_APP_URI, uri);
            return v;
        }

        @Override
        public long insert(CalendarPlan.Item it, String uri) {
            ContentValues v = values(it, uri);
            v.put(Events.CALENDAR_ID, Long.parseLong(calendarId));
            Uri u = resolver.insert(Events.CONTENT_URI, v);
            if (u == null) throw new IllegalStateException("カレンダーに予定を追加できませんでした。");
            long id = ContentUris.parseId(u);
            remind(id, it);
            return id;
        }

        @Override
        public void update(long id, CalendarPlan.Item it, String uri) {
            resolver.update(ContentUris.withAppendedId(Events.CONTENT_URI, id), values(it, uri), null, null);
            resolver.delete(Reminders.CONTENT_URI, Reminders.EVENT_ID + "=?", new String[]{String.valueOf(id)});
            remind(id, it);
        }

        private void remind(long id, CalendarPlan.Item it) {
            for (int i = 0; i < it.reminders.size() && i < maxReminders; i++) {
                ContentValues v = new ContentValues();
                v.put(Reminders.EVENT_ID, id);
                v.put(Reminders.MINUTES, it.reminders.get(i));
                v.put(Reminders.METHOD, Reminders.METHOD_ALERT);
                resolver.insert(Reminders.CONTENT_URI, v);
            }
        }

        @Override
        public void delete(long id) {
            resolver.delete(ContentUris.withAppendedId(Events.CONTENT_URI, id), null, null);
        }
    }
}
