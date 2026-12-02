package com.liskovsoft.smartyoutubetv2.tv.phone;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.text.format.DateUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.liskovsoft.sharedutils.rx.RxHelper;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.PlaybackPresenter;
import com.liskovsoft.smartyoutubetv2.tv.R;
import com.liskovsoft.youtubeapi.service.YouTubeServiceManager;

import java.util.ArrayList;
import java.util.List;

/**
 * The Notifications tab: new videos from subscribed channels, newest first (collected by {@link PhoneNewVideos}).
 * Opening it also looks for new ones right away and marks everything as seen.
 */
public class PhoneNotificationsActivity extends PhoneActivity {
    private final List<PhoneNewVideos.Entry> mItems = new ArrayList<>();
    private RecyclerView mList;
    private TextView mEmpty;
    private TextView mAction;

    static void open(Activity activity) {
        activity.startActivity(new Intent(activity, PhoneNotificationsActivity.class));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.phone_activity_downloads); // the same plain list screen
        ((TextView) findViewById(R.id.phone_screen_title)).setText(R.string.phone_tab_notifications);
        mList = findViewById(R.id.phone_downloads_list);
        mEmpty = findViewById(R.id.phone_downloads_empty);
        mAction = findViewById(R.id.phone_downloads_total);
        applyInsets(findViewById(R.id.phone_root), findViewById(R.id.phone_top_bar), mList);
        findViewById(R.id.phone_back).setOnClickListener(v -> finish());

        mAction.setText(R.string.phone_new_videos_clear);
        mAction.setTextColor(getResources().getColor(R.color.phone_text));
        int pad = (int) (8 * getResources().getDisplayMetrics().density);
        mAction.setPadding(pad, pad, 0, pad);
        mAction.setOnClickListener(v -> {
            PhoneNewVideos.clear(this);
            load();
        });

        mList.setLayoutManager(new LinearLayoutManager(this));
        mList.setAdapter(new Adapter());
    }

    /** One row: from YouTube's notifications (as the YouTube app shows them), or the app's own new uploads */
    private static final class Row {
        Video video;
        String who;
        String title;
        CharSequence time;
        String avatar;
        boolean unseen;
        boolean thisWeek;
        com.liskovsoft.mediaserviceinterfaces.data.MediaItem item; // YouTube's (to hide it)
    }

    /** YouTube's notifications for the account, as in the YouTube app; null until loaded (or when there are none) */
    private List<Row> mYouTube;
    private io.reactivex.disposables.Disposable mYouTubeAction;

    private void loadYouTube() {
        if (!YouTubeServiceManager.instance().getSignInService().isSigned()) {
            return;
        }
        RxHelper.disposeActions(mYouTubeAction);
        mYouTubeAction = RxHelper.execute(YouTubeServiceManager.instance().getNotificationsService().getNotificationItemsObserve(),
                group -> {
                    List<Row> rows = new ArrayList<>();
                    if (group != null && group.getMediaItems() != null) {
                        for (com.liskovsoft.mediaserviceinterfaces.data.MediaItem item : group.getMediaItems()) {
                            if (item == null) {
                                continue;
                            }
                            Video video = Video.from(item);
                            Row row = new Row();
                            row.video = video;
                            row.item = item;
                            String second = video.getSecondTitle() != null ? video.getSecondTitle().toString() : "";
                            String[] parts = second.split("\\s*[•·]\\s*", 2);
                            row.who = parts.length > 0 ? parts[0] : null;
                            row.time = parts.length > 1 ? parts[1] : null;
                            row.title = video.getTitle();
                            row.avatar = item.getBackgroundImageUrl();
                            row.unseen = "unread".equals(item.getBadgeText());
                            row.thisWeek = isThisWeek(row.time != null ? row.time.toString() : null);
                            video.badge = null;
                            rows.add(row);
                        }
                    }
                    if (!rows.isEmpty() && !isFinishing() && !isDestroyed()) {
                        mYouTube = rows;
                        load();
                    }
                }, error -> { });
    }

    private static final java.util.regex.Pattern AGO = java.util.regex.Pattern.compile(
            "(\\d+)\\s*(second|minute|hour|day|week|month|year)", java.util.regex.Pattern.CASE_INSENSITIVE);

    /** "3 days ago" and the like: under a week (anything not understood counts as this week) */
    private static boolean isThisWeek(String time) {
        if (time == null) {
            return true;
        }
        java.util.regex.Matcher m = AGO.matcher(time);
        if (!m.find()) {
            return true;
        }
        String unit = m.group(2).toLowerCase(java.util.Locale.ROOT);
        return unit.startsWith("second") || unit.startsWith("minute") || unit.startsWith("hour")
                || unit.startsWith("day") && Integer.parseInt(m.group(1)) < 7;
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        RxHelper.disposeActions(mYouTubeAction);
    }

    @Override
    protected void onResume() {
        super.onResume();
        load();
        loadYouTube();
        PhoneNewVideos.markRead(this);
        // Fresh right now, not only at the next background check
        RxHelper.runAsync(() -> {
            try {
                if (PhoneNewVideos.check(getApplicationContext()) > 0) {
                    runOnUiThread(() -> {
                        if (!isFinishing() && !isDestroyed()) {
                            load();
                            PhoneNewVideos.markRead(this);
                        }
                    });
                }
            } catch (Throwable ignored) {
                // offline: the list shows what was found before
            }
        });
    }

    /** The rows, under "This week" and "Older" (as the YouTube app) */
    private final List<Object> mRows = new ArrayList<>();
    /** How many of the newest were not seen yet when the screen opened: they get the blue dot */
    private int mUnseen = -1;

    private void load() {
        if (mUnseen < 0) {
            mUnseen = PhoneNewVideos.unread(this);
        }
        mItems.clear();
        mItems.addAll(PhoneNewVideos.inbox(this));
        List<Row> rows = mYouTube;
        if (rows == null) {
            // Not signed in, or YouTube's list didn't come: the new uploads the app found
            rows = new ArrayList<>();
            long weekAgo = System.currentTimeMillis() - 7L * 24 * 60 * 60 * 1000;
            for (int i = 0; i < mItems.size(); i++) {
                PhoneNewVideos.Entry entry = mItems.get(i);
                Row row = new Row();
                row.video = entry.video;
                row.who = entry.video.getAuthor();
                row.title = entry.video.getTitle();
                row.time = DateUtils.getRelativeTimeSpanString(entry.foundAtMs, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS);
                row.unseen = i < mUnseen;
                row.thisWeek = entry.foundAtMs >= weekAgo;
                rows.add(row);
            }
        }
        mRows.clear();
        boolean week = false;
        boolean older = false;
        for (Row row : rows) {
            if (row.thisWeek && !week && !older) {
                mRows.add(getString(R.string.phone_notify_this_week));
                week = true;
            } else if (!row.thisWeek && !older) {
                mRows.add(getString(R.string.phone_notify_older));
                older = true;
            }
            mRows.add(row);
        }
        if (mList.getAdapter() != null) {
            mList.getAdapter().notifyDataSetChanged();
        }
        boolean signedIn = YouTubeServiceManager.instance().getSignInService().isSigned();
        mEmpty.setText(!signedIn ? R.string.phone_new_videos_sign_in
                : PhoneNewVideos.isEnabled(this) ? R.string.phone_new_videos_empty : R.string.phone_new_videos_off);
        boolean empty = rows.isEmpty();
        mEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
        // Clear empties the app's own list (YouTube's notifications are the account's)
        mAction.setVisibility(mYouTube == null && !empty ? View.VISIBLE : View.GONE);
    }

    /** ⋮: share the video, or no more notifications from its channel */
    private void showMenu(Row row) {
        Video video = row.video;
        PhonePlayerSheet.Sheet sheet = new PhonePlayerSheet.Sheet(this, video.getTitle());
        sheet.addRow(R.drawable.ic_phone_share_arrow, getString(R.string.phone_share), null, false, () -> {
            sheet.dismiss();
            PhoneShareSheet.showVideo(this, video.getTitle(), video.videoId, 0);
        });
        if (row.item != null) {
            sheet.addRow(R.drawable.ic_phone_delete, getString(R.string.phone_notify_hide), null, false, () -> {
                sheet.dismiss();
                mYouTube.remove(row);
                load();
                RxHelper.execute(YouTubeServiceManager.instance().getNotificationsService().hideNotificationObserve(row.item),
                        error -> { }, () -> { });
            });
        } else if (video.channelId != null) {
            sheet.addRow(R.drawable.ic_phone_bell_off, getString(R.string.phone_notify_turn_off), null, false, () -> {
                sheet.dismiss();
                PhoneNewVideos.setBell(this, video.channelId, PhoneNewVideos.BELL_NONE);
                android.widget.Toast.makeText(this, R.string.phone_bell_none_about, android.widget.Toast.LENGTH_SHORT).show();
            });
        }
        sheet.show();
    }

    @Override
    protected boolean hasPendingActions() {
        return false;
    }

    @Override
    protected void onListScrollEnd(Video lastVideo) {
    }

    @Override
    public void finish() {
        super.finish();
        overridePendingTransition(0, 0);
    }

    private final class Adapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        private static final int HEADING = 0;
        private static final int ROW = 1;

        @Override
        public int getItemViewType(int position) {
            return mRows.get(position) instanceof String ? HEADING : ROW;
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View view;
            if (viewType == HEADING) {
                TextView heading = new TextView(parent.getContext());
                float density = parent.getResources().getDisplayMetrics().density;
                heading.setPadding((int) (20 * density), (int) (18 * density), (int) (20 * density), (int) (8 * density));
                heading.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 16);
                heading.setTextColor(parent.getResources().getColor(R.color.phone_text_2));
                heading.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));
                view = heading;
            } else {
                view = LayoutInflater.from(parent.getContext()).inflate(R.layout.phone_item_notification, parent, false);
            }
            return new RecyclerView.ViewHolder(view) {
            };
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            Object row = mRows.get(position);
            if (row instanceof String) {
                ((TextView) holder.itemView).setText((String) row);
                return;
            }
            Row item = (Row) row;
            Video video = item.video;
            View view = holder.itemView;
            // As the YouTube app: who it's from (or "For you"), the video's title, when
            TextView who = view.findViewById(R.id.phone_notify_who);
            who.setText(item.who);
            who.setVisibility(android.text.TextUtils.isEmpty(item.who) ? View.GONE : View.VISIBLE);
            ((TextView) view.findViewById(R.id.phone_title)).setText(item.title);
            ((TextView) view.findViewById(R.id.phone_meta)).setText(item.time);
            view.findViewById(R.id.phone_notify_dot).setVisibility(item.unseen ? View.VISIBLE : View.INVISIBLE);
            ImageView avatar = view.findViewById(R.id.phone_avatar);
            if (item.avatar != null) {
                PhoneUi.loadAvatar(avatar, item.avatar);
            } else {
                PhoneUi.bindAuthorAvatar(avatar, video);
            }

            ImageView thumb = view.findViewById(R.id.phone_thumb);
            thumb.setImageTintList(null);
            thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
            PhoneUi.loadThumb(thumb, video, false);
            View badge = view.findViewById(R.id.phone_badge);
            if (badge != null) {
                badge.setVisibility(View.GONE);
            }
            View progress = view.findViewById(R.id.phone_progress);
            if (progress != null) {
                progress.setVisibility(View.GONE);
            }
            view.findViewById(R.id.phone_more).setOnClickListener(v -> showMenu(item));
            view.setOnLongClickListener(v -> {
                showMenu(item);
                return true;
            });
            view.setOnClickListener(v -> PlaybackPresenter.instance(PhoneNotificationsActivity.this).openVideo(video));
        }

        @Override
        public int getItemCount() {
            return mRows.size();
        }
    }
}
