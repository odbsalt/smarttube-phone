package com.liskovsoft.smartyoutubetv2.tv.phone;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;

import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * The Shorts watched in StreamTube, newest first: History shows them in its Shorts shelf. The history YouTube gives
 * this app (its TV history) leaves Shorts out, so they're kept here, on the phone. Not while history is paused.
 */
final class PhoneShortsHistory {
    private static final String PREFS = "phone_shorts_history";
    private static final String KEY = "items";
    private static final int MAX = 300;
    private static String sLastId;

    private PhoneShortsHistory() {
    }

    static void add(Context context, Video video) {
        add(context, video, true);
    }

    /**
     * A regular video watched (only its place in time is used: the You page puts the Shorts in between YouTube's
     * history at the right places)
     */
    static void addVideo(Context context, Video video) {
        add(context, video, false);
    }

    private static void add(Context context, Video video, boolean isShort) {
        if (video == null || TextUtils.isEmpty(video.videoId) || video.videoId.equals(sLastId)) {
            return;
        }
        try {
            if (com.liskovsoft.smartyoutubetv2.common.prefs.GeneralData.instance(context).getHistoryState()
                    == com.liskovsoft.smartyoutubetv2.common.prefs.GeneralData.HISTORY_DISABLED) {
                return;
            }
        } catch (Throwable ignored) {
            // kept then
        }
        sLastId = video.videoId;
        SharedPreferences prefs = context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        try {
            JSONArray old = new JSONArray(prefs.getString(KEY, "[]"));
            JSONArray items = new JSONArray();
            items.put(new JSONObject().put("video", video.toString()).put("at", System.currentTimeMillis()).put("short", isShort));
            for (int i = 0; i < old.length() && items.length() < MAX; i++) {
                JSONObject item = old.optJSONObject(i);
                Video kept = item != null ? Video.fromString(item.optString("video", null)) : null;
                if (kept != null && !video.videoId.equals(kept.videoId)) {
                    items.put(item);
                }
            }
            prefs.edit().putString(KEY, items.toString()).apply();
        } catch (Exception e) {
            android.util.Log.d("PhoneHistory", "shorts history: " + e);
        }
    }

    static List<Video> list(Context context) {
        List<Video> shorts = new ArrayList<>();
        for (Video video : listAll(context)) {
            if (video.isShorts) {
                shorts.add(video);
            }
        }
        return shorts;
    }

    /** Everything watched in the app, newest first: Shorts (isShorts) and regular videos */
    static List<Video> listAll(Context context) {
        List<Video> videos = new ArrayList<>();
        SharedPreferences prefs = context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        try {
            JSONArray items = new JSONArray(prefs.getString(KEY, "[]"));
            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.optJSONObject(i);
                Video video = item != null ? Video.fromString(item.optString("video", null)) : null;
                if (video != null && video.videoId != null) {
                    video.isShorts = item.optBoolean("short", true);
                    videos.add(video);
                }
            }
        } catch (Exception e) {
            android.util.Log.d("PhoneHistory", "shorts history: " + e);
        }
        return videos;
    }

    /**
     * YouTube's history (no Shorts) with the Shorts watched in the app put in where they were watched: walking the
     * app's own list newest first, a Short goes in as it comes, a regular video brings YouTube's history up to it.
     */
    static List<Video> merge(Context context, List<Video> youtube, int max) {
        List<Video> result = new ArrayList<>();
        java.util.Set<String> ids = new java.util.HashSet<>();
        int next = 0;
        for (Video own : listAll(context)) {
            if (result.size() >= max) {
                break;
            }
            if (own.isShorts) {
                if (ids.add(own.videoId)) {
                    result.add(own);
                }
                continue;
            }
            int at = -1;
            for (int i = next; i < youtube.size(); i++) {
                if (own.videoId.equals(youtube.get(i).videoId)) {
                    at = i;
                    break;
                }
            }
            for (int i = next; i <= at; i++) {
                Video video = youtube.get(i);
                if (video.videoId == null || ids.add(video.videoId)) {
                    result.add(video);
                }
            }
            if (at >= 0) {
                next = at + 1;
            }
        }
        for (int i = next; i < youtube.size() && result.size() < max; i++) {
            Video video = youtube.get(i);
            if (video.videoId == null || ids.add(video.videoId)) {
                result.add(video);
            }
        }
        while (result.size() > max) {
            result.remove(result.size() - 1);
        }
        return result;
    }
}
