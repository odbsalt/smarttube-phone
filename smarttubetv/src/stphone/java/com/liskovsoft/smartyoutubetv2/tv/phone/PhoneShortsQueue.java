package com.liskovsoft.smartyoutubetv2.tv.phone;

import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.VideoGroup;

import java.util.ArrayList;
import java.util.List;

/**
 * The Shorts the user is swiping through (the row or grid the first Short came from, plus every batch loaded after it).
 * Swiping only ever moves inside this list, so it never lands on a regular video.
 */
final class PhoneShortsQueue {
    private static final List<Video> sVideos = new ArrayList<>();
    /** How long a preloaded Shorts feed is used before a fresh one is fetched */
    private static final long FRESH_MS = 20 * 60 * 1000L;

    /** The Shorts feed as YouTube returned it (for its next page), when the queue came from preload() */
    private static com.liskovsoft.mediaserviceinterfaces.data.MediaGroup sFeed;
    private static long sLoadedAt;
    /** The position after the last Short played: the Shorts tab carries on from there */
    private static int sResumeIndex;
    private static io.reactivex.disposables.Disposable sLoad;
    private static io.reactivex.disposables.Disposable sMore;
    private static final List<Runnable> sWaiting = new ArrayList<>();

    private PhoneShortsQueue() {
    }

    static synchronized void set(VideoGroup group) {
        sFromSearch = false;
        sPending.clear();
        sVideos.clear();
        sFeed = null;
        sResumeIndex = 0;
        append(group);
    }

    /** The queue is the Shorts of the search results (more come from the search's next pages) */
    private static boolean sFromSearch;

    static synchronized boolean isFromSearch() {
        return sFromSearch && !sVideos.isEmpty();
    }

    /** The Shorts among search results: these, and later ones as the search loads more (see addFromSearch) */
    static synchronized void setFromSearch(List<Video> videos) {
        setOnly(videos);
        sFromSearch = true;
    }

    /** More Shorts found in the search results: added to the end (when the queue is the search's) */
    static synchronized void addFromSearch(List<Video> videos) {
        if (!sFromSearch) {
            return;
        }
        for (Video video : videos) {
            if (video != null && video.videoId != null && indexOf(sVideos, video) < 0) {
                sVideos.add(video);
            }
        }
    }

    /** Exactly these Shorts */
    static synchronized void setOnly(List<Video> videos) {
        sPending.clear();
        sVideos.clear();
        sFeed = null;
        sResumeIndex = 0;
        sFromSearch = false;
        for (Video video : videos) {
            if (video != null && video.videoId != null && indexOf(sVideos, video) < 0) {
                sVideos.add(video);
            }
        }
    }

    // region The Shorts tab: a feed loaded ahead of time, so a tap starts a Short straight away (as in Flow)

    /** A loaded feed with a Short left to play */
    static synchronized boolean isReady() {
        return sFeed != null && System.currentTimeMillis() - sLoadedAt < FRESH_MS && sResumeIndex < sVideos.size();
    }

    /** The Short the Shorts tab opens on */
    static synchronized Video startVideo() {
        return sResumeIndex < sVideos.size() ? sVideos.get(sResumeIndex) : null;
    }

    static synchronized void markPlayed(Video video) {
        int index = indexOf(sVideos, video);
        if (index >= 0) {
            sResumeIndex = index + 1;
            if (sFeed != null && sResumeIndex >= sVideos.size() - 3) {
                loadMore();
            }
        }
    }

    /**
     * Loads the Shorts feed in the background (if there is no fresh one), with the first Shorts' pictures and the first
     * one's stream info, so opening it doesn't wait. onReady runs on the main thread once there is one (or the load
     * failed: then isReady() says so).
     */
    static synchronized void preload(android.content.Context context, Runnable onReady) {
        if (isReady()) {
            if (onReady != null) {
                onReady.run();
            }
            return;
        }
        if (onReady != null) {
            sWaiting.add(onReady);
        }
        if (sLoad != null && !sLoad.isDisposed() || sPersonalLoading) {
            return; // already on its way
        }
        android.content.Context app = context.getApplicationContext();
        boolean signed = false;
        try {
            signed = com.liskovsoft.youtubeapi.service.YouTubeServiceManager.instance().getSignInService().isSigned();
        } catch (Throwable e) {
            // the general feed then
        }
        if (signed) {
            preloadPersonal(app);
            return;
        }
        preloadGeneral(app);
    }

    // region Personal Shorts (signed in)

    /** Shorts the user's own Home feed showed: also starting points of the personal feed */
    private static final List<Video> sHomeShorts = new ArrayList<>();
    /** Personal Shorts still to be mixed in as the feed's pages come (one after every two) */
    private static final List<Video> sPending = new ArrayList<>();
    private static boolean sPersonalLoading;

    /** Shorts seen in the Home feed (the account's own recommendations) */
    static synchronized void rememberHomeShorts(List<Video> videos) {
        if (videos == null) {
            return;
        }
        for (Video video : videos) {
            if (video != null && video.videoId != null && video.isShorts && indexOf(sHomeShorts, video) < 0) {
                sHomeShorts.add(0, video);
            }
        }
        while (sHomeShorts.size() > 30) {
            sHomeShorts.remove(sHomeShorts.size() - 1);
        }
    }

    /**
     * Signed in: the subscribed channels' latest Shorts and the Shorts from the user's Home feed, the newest of them
     * first, then the Shorts YouTube plays after it (its Shorts player sequence), with the rest of the user's mixed
     * in as it goes. YouTube's general "Shorts" feed doesn't follow the account, so it's only the last resort.
     */
    private static void preloadPersonal(android.content.Context app) {
        sPersonalLoading = true;
        new Thread(() -> {
            List<Video> seeds = new ArrayList<>(PhoneNewVideos.subscriptionShorts(app));
            synchronized (PhoneShortsQueue.class) {
                // Home's Shorts between the subscriptions' (one after every two), so both kinds show early
                int at = 2;
                for (Video video : sHomeShorts) {
                    if (indexOf(seeds, video) < 0) {
                        seeds.add(Math.min(at, seeds.size()), video);
                        at += 3;
                    }
                }
            }
            android.util.Log.d("PhoneShorts", "personal: " + seeds.size() + " of the user's own Shorts");
            if (seeds.isEmpty()) {
                synchronized (PhoneShortsQueue.class) {
                    sPersonalLoading = false;
                    preloadGeneral(app);
                }
                return;
            }
            Video first = seeds.get(0);
            List<Video> rest = new ArrayList<>(seeds.subList(1, seeds.size()));
            com.liskovsoft.mediaserviceinterfaces.data.MediaGroup feed = null;
            try {
                feed = com.liskovsoft.youtubeapi.service.YouTubeServiceManager.instance().getContentService()
                        .getShortsFromObserve(first.videoId).blockingFirst(null);
            } catch (Throwable e) {
                android.util.Log.d("PhoneShorts", "personal: following failed: " + e);
            }
            synchronized (PhoneShortsQueue.class) {
                sPersonalLoading = false;
                sFromSearch = false;
                sVideos.clear();
                sPending.clear();
                sResumeIndex = 0;
                sVideos.add(first);
                sPending.addAll(rest);
                if (feed != null && feed.getMediaItems() != null) {
                    sFeed = feed;
                    appendFeed(feed);
                } else {
                    // No sequence from YouTube: the user's own Shorts alone, then the general feed after them
                    sVideos.addAll(sPending);
                    sPending.clear();
                    sFeed = null;
                }
                sLoadedAt = System.currentTimeMillis();
                if (sFeed == null) {
                    preloadGeneralAfter(app);
                    return;
                }
                warmUp(app);
                if (sVideos.size() < 6) {
                    loadMore();
                }
            }
            new android.os.Handler(android.os.Looper.getMainLooper()).post(PhoneShortsQueue::notifyWaiting);
        }, "shorts-personal").start();
    }

    /** The general feed, added after the Shorts already in the queue (the user's own stay first) */
    private static void preloadGeneralAfter(android.content.Context app) {
        sLoad = com.liskovsoft.sharedutils.rx.RxHelper.execute(
                com.liskovsoft.youtubeapi.service.YouTubeServiceManager.instance().getContentService().getShortsObserve(),
                feed -> {
                    synchronized (PhoneShortsQueue.class) {
                        if (feed != null && feed.getMediaItems() != null) {
                            sFeed = feed;
                            sLoadedAt = System.currentTimeMillis();
                            appendFeed(feed);
                            warmUp(app);
                        }
                    }
                    notifyWaiting();
                },
                error -> notifyWaiting());
    }

    // endregion

    private static void preloadGeneral(android.content.Context app) {
        sLoad = com.liskovsoft.sharedutils.rx.RxHelper.execute(
                com.liskovsoft.youtubeapi.service.YouTubeServiceManager.instance().getContentService().getShortsObserve(),
                feed -> {
                    synchronized (PhoneShortsQueue.class) {
                        if (feed != null && feed.getMediaItems() != null && !feed.getMediaItems().isEmpty()) {
                            sFromSearch = false;
                            sVideos.clear();
                            sFeed = feed;
                            sLoadedAt = System.currentTimeMillis();
                            sResumeIndex = 0;
                            appendFeed(feed);
                            warmUp(app);
                            if (sVideos.size() < 6) {
                                loadMore(); // the first page can hold only a Short or two: the next ones now
                            }
                        }
                    }
                    notifyWaiting();
                },
                error -> notifyWaiting());
    }

    private static void notifyWaiting() {
        List<Runnable> waiting;
        synchronized (PhoneShortsQueue.class) {
            waiting = new ArrayList<>(sWaiting);
            sWaiting.clear();
        }
        for (Runnable runnable : waiting) {
            runnable.run();
        }
    }

    /** The next page of the feed, added to the end (while the user swipes) */
    static synchronized void loadMore() {
        if (sFeed == null || (sMore != null && !sMore.isDisposed())) {
            return;
        }
        com.liskovsoft.mediaserviceinterfaces.data.MediaGroup feed = sFeed;
        sMore = com.liskovsoft.sharedutils.rx.RxHelper.execute(
                com.liskovsoft.youtubeapi.service.YouTubeServiceManager.instance().getContentService().continueGroupObserve(feed),
                next -> {
                    synchronized (PhoneShortsQueue.class) {
                        if (next != null && sFeed == feed) {
                            sFeed = next;
                            appendFeed(next);
                        }
                    }
                },
                error -> { });
    }

    /** True when the queue loads its own next pages (see loadMore) */
    static synchronized boolean hasOwnFeed() {
        return sFeed != null;
    }

    private static void appendFeed(com.liskovsoft.mediaserviceinterfaces.data.MediaGroup feed) {
        int added = 0;
        for (com.liskovsoft.mediaserviceinterfaces.data.MediaItem item : feed.getMediaItems()) {
            if (item == null || item.getVideoId() == null) {
                continue;
            }
            Video video = Video.from(item);
            video.isShorts = true;
            if (indexOf(sVideos, video) < 0) {
                sVideos.add(video);
                added++;
                // One of the user's own Shorts after every two of the feed (signed in)
                while (added % 2 == 0 && !sPending.isEmpty()) {
                    Video own = sPending.remove(0);
                    if (indexOf(sVideos, own) < 0) {
                        sVideos.add(own);
                        break;
                    }
                }
            }
        }
    }

    /** The first Shorts' pictures, and the first one's stream info (so its video starts without a round trip) */
    private static void warmUp(android.content.Context app) {
        Video first = startVideo();
        for (int i = sResumeIndex; i < Math.min(sVideos.size(), sResumeIndex + 3); i++) {
            PhoneUi.prefetchThumb(app, sVideos.get(i), true);
        }
        if (first != null && first.videoId != null) {
            String videoId = first.videoId;
            com.liskovsoft.sharedutils.rx.RxHelper.runAsync(
                    () -> com.liskovsoft.youtubeapi.service.YouTubeMediaItemService.preloadFormatInfo(videoId));
        }
    }

    // endregion

    /** A further batch of the same Shorts list (loaded while the user swipes) */
    static synchronized void append(VideoGroup group) {
        if (group == null || group.getVideos() == null) {
            return;
        }
        // The group comes from the Shorts section or a Shorts row: every item is a Short
        // (items there don't always carry the isShorts flag)
        for (Video video : new ArrayList<>(group.getVideos())) {
            if (video != null && video.videoId != null && indexOf(sVideos, video) < 0) {
                sVideos.add(video);
            }
        }
    }

    static synchronized boolean isActive() {
        return !sVideos.isEmpty();
    }

    static synchronized List<Video> videos() {
        return new ArrayList<>(sVideos);
    }

    static boolean contains(Video video) {
        return indexOf(videos(), video) >= 0;
    }

    private static final java.util.concurrent.ExecutorService AHEAD = java.util.concurrent.Executors.newSingleThreadExecutor();
    private static final java.util.Set<String> sAsked = java.util.Collections.synchronizedSet(new java.util.LinkedHashSet<>());

    /**
     * While a Short plays: the next two get their stream info now (as MeeTube does), so a swipe starts them without
     * waiting for YouTube. One at a time, after the playing Short's own request; each asked for once.
     */
    static void prefetchAhead(android.content.Context context, Video current) {
        android.content.Context app = context.getApplicationContext();
        Video next = next(current);
        Video afterNext = next != null ? next(next) : null;
        for (Video video : new Video[] {next, afterNext}) {
            if (video == null || video.videoId == null || !sAsked.add(video.videoId)) {
                continue;
            }
            if (sAsked.size() > 40) {
                java.util.Iterator<String> oldest = sAsked.iterator();
                oldest.next();
                oldest.remove();
            }
            PhoneUi.prefetchThumb(app, video, true);
            String videoId = video.videoId;
            AHEAD.execute(() -> {
                long start = android.os.SystemClock.elapsedRealtime();
                try {
                    com.liskovsoft.mediaserviceinterfaces.data.MediaItemFormatInfo info =
                            com.liskovsoft.youtubeapi.service.YouTubeMediaItemService.preloadFormatInfo(videoId);
                    long infoMs = android.os.SystemClock.elapsedRealtime() - start;
                    String media = mediaAhead(app, info);
                    android.util.Log.d("PhoneShorts", "ahead " + videoId + " info in " + infoMs + " ms, " + media + " in "
                            + (android.os.SystemClock.elapsedRealtime() - start - infoMs) + " ms");
                } catch (Throwable e) {
                    android.util.Log.d("PhoneShorts", "ahead " + videoId + ": " + e);
                }
            });
        }
    }

    private static volatile String sVideoItag;
    private static volatile int sVideoHeight;
    private static volatile String sVideoMime;
    private static volatile String sAudioItag;
    private static final int AHEAD_SECONDS = 4;

    /** The formats the playing Short plays in: the next Shorts most likely play in the same ones */
    static void rememberFormats(com.google.android.exoplayer2.Format video, com.google.android.exoplayer2.Format audio) {
        if (video != null && video.id != null) {
            sVideoItag = video.id;
            sVideoHeight = video.height;
            sVideoMime = video.sampleMimeType;
        }
        if (audio != null && audio.id != null) {
            sAudioItag = audio.id;
        }
    }

    /**
     * A Short's first seconds, before it's swiped to: streamed as files (DASH), they're downloaded into a small disk
     * cache in the formats the playing Short uses; streamed live (SABR), the connection to its server is opened.
     */
    private static String mediaAhead(android.content.Context app,
                                     com.liskovsoft.mediaserviceinterfaces.data.MediaItemFormatInfo info) {
        if (info == null || info.isUnplayable()) {
            return "no info";
        }
        com.liskovsoft.smartyoutubetv2.common.exoplayer.ExoMediaSourceFactory factory =
                new com.liskovsoft.smartyoutubetv2.common.exoplayer.ExoMediaSourceFactory(app);
        if (!info.containsDashFormats()) {
            String url = info.getServerAbrStreamingUrl();
            factory.warmUp(url);
            return url != null ? "sabr, connected" : "no media";
        }
        List<com.liskovsoft.mediaserviceinterfaces.data.MediaFormat> picked = new ArrayList<>();
        com.liskovsoft.mediaserviceinterfaces.data.MediaFormat video = null;
        com.liskovsoft.mediaserviceinterfaces.data.MediaFormat audio = null;
        com.liskovsoft.mediaserviceinterfaces.data.MediaFormat sameHeight = null;
        for (com.liskovsoft.mediaserviceinterfaces.data.MediaFormat format : info.getAdaptiveFormats()) {
            if (format == null || format.getITag() == null) {
                continue;
            }
            String mime = format.getMimeType() != null ? format.getMimeType() : "";
            if (format.getITag().equals(sVideoItag)) {
                video = format;
            } else if (format.getITag().equals(sAudioItag)) {
                audio = format;
            } else if (sameHeight == null && sVideoHeight > 0 && format.getHeight() == sVideoHeight && sVideoMime != null
                    && mime.startsWith("video/") && sameFamily(mime, sVideoMime)) {
                sameHeight = format;
            }
        }
        if (video == null) {
            video = sameHeight;
        }
        if (video != null) {
            picked.add(video);
        }
        if (audio != null) {
            picked.add(audio);
        }
        if (picked.isEmpty()) {
            factory.warmUp(info.getAdaptiveFormats().isEmpty() ? null : info.getAdaptiveFormats().get(0).getUrl());
            return "dash, connected";
        }
        long bytes = factory.prefetchStart(info, picked, AHEAD_SECONDS);
        return "dash " + (bytes / 1024) + " KB of " + (video != null ? video.getITag() : "-") + "+" + (audio != null ? audio.getITag() : "-");
    }

    /** "video/webm; codecs=vp9" and "video/x-vnd.on2.vp9": the same kind of video */
    private static boolean sameFamily(String mime, String exoMime) {
        String m = mime.toLowerCase();
        String e = exoMime.toLowerCase();
        if (e.contains("vp9")) return m.contains("vp9") || m.contains("vp09");
        if (e.contains("av01")) return m.contains("av01");
        if (e.contains("avc")) return m.contains("avc");
        return false;
    }

    static Video next(Video current) {
        List<Video> list = videos();
        int index = indexOf(list, current);
        if (index >= 0 && index + 1 < list.size()) {
            return list.get(index + 1);
        }
        return null;
    }

    static Video previous(Video current) {
        List<Video> list = videos();
        int index = indexOf(list, current);
        return index > 0 ? list.get(index - 1) : null;
    }

    static boolean isNearEnd(Video current) {
        List<Video> list = videos();
        int index = indexOf(list, current);
        return index >= 0 && index >= list.size() - 3;
    }

    static Video last() {
        List<Video> list = videos();
        return list.isEmpty() ? null : list.get(list.size() - 1);
    }

    private static int indexOf(List<Video> list, Video video) {
        if (video == null || video.videoId == null) {
            return -1;
        }
        for (int i = 0; i < list.size(); i++) {
            if (video.videoId.equals(list.get(i).videoId)) {
                return i;
            }
        }
        return -1;
    }
}
