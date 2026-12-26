package com.newtube.mobile.ui.shorts;

import android.app.DownloadManager;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.widget.NestedScrollView;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.database.StandaloneDatabaseProvider;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.datasource.cache.CacheDataSource;
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor;
import androidx.media3.datasource.cache.SimpleCache;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector;
import androidx.media3.ui.AspectRatioFrameLayout;
import androidx.media3.ui.PlayerView;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.PagerSnapHelper;
import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.Glide;
import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.liskovsoft.mediaserviceinterfaces.MediaItemService;
import com.liskovsoft.mediaserviceinterfaces.data.CommentGroup;
import com.liskovsoft.mediaserviceinterfaces.data.CommentItem;
import com.liskovsoft.mediaserviceinterfaces.data.MediaFormat;
import com.liskovsoft.mediaserviceinterfaces.data.MediaGroup;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItemFormatInfo;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItemMetadata;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.ChannelPresenter;
import com.liskovsoft.smartyoutubetv2.common.misc.MediaServiceManager;
import com.liskovsoft.smartyoutubetv2.tv.R;
import com.liskovsoft.youtubeapi.service.YouTubeServiceManager;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class ShortsReelActivity extends AppCompatActivity {

    public static final String EXTRA_VIDEO_IDS = "extra_video_ids";
    public static final String EXTRA_TITLES = "extra_titles";
    public static final String EXTRA_CHANNELS = "extra_channels";
    public static final String EXTRA_START_INDEX = "extra_start_index";

    private final List<String> mVideoIds = new ArrayList<>();
    private final List<String> mTitles = new ArrayList<>();
    private final List<String> mChannels = new ArrayList<>();
    private final Set<String> mLikedIds = new HashSet<>();
    private final Map<String, MediaItemMetadata> mMetaCache = new HashMap<>();
    private final Map<String, String> mUrlCache = new HashMap<>();
    private final Map<String, String> mFallbackUrlCache = new HashMap<>();
    private final Set<String> mSubscribedChannels = new HashSet<>();

    private RecyclerView mRecyclerView;
    private LinearLayoutManager mLayoutManager;
    private PagerSnapHelper mSnapHelper;
    private ExoPlayer mPlayer;
    private ExoPlayer mNextPlayer;
    private int mNextPreparedPos = -1;
    private static SimpleCache sShortsCache;
    private MediaGroup mLastShortsGroup;
    private boolean mLoadingMoreShorts;
    private boolean mShortsFallbackMode;
    private SeekBar mSeekBar;
    private boolean mUserScrubbing;
    private int mCurrentPos = -1;

    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final Runnable mHideScrubRunnable = () -> {
        if (mSeekBar != null && !mUserScrubbing) {
            mSeekBar.animate().alpha(0.15f).setDuration(300).start();
        }
    };
    private final Runnable mProgressTick = new Runnable() {
        @Override
        public void run() {
            if (mPlayer != null && mSeekBar != null && !mUserScrubbing) {
                long dur = mPlayer.getDuration();
                long pos = mPlayer.getCurrentPosition();
                if (dur > 0) {
                    int permille = (int) Math.min(1000, Math.max(0, (pos * 1000L) / dur));
                    mSeekBar.setProgress(permille);
                } else {
                    mSeekBar.setProgress(0);
                }
            }
            mHandler.postDelayed(this, 200);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        ArrayList<String> ids = getIntent().getStringArrayListExtra(EXTRA_VIDEO_IDS);
        ArrayList<String> titles = getIntent().getStringArrayListExtra(EXTRA_TITLES);
        ArrayList<String> channels = getIntent().getStringArrayListExtra(EXTRA_CHANNELS);
        int startIndex = getIntent().getIntExtra(EXTRA_START_INDEX, 0);

        if (ids == null || ids.isEmpty()) {
            finish();
            return;
        }
        mVideoIds.addAll(ids);
        if (titles != null) mTitles.addAll(titles);
        if (channels != null) mChannels.addAll(channels);

        mPlayer = buildPlayer();
        mNextPlayer = buildPlayer();
        attachActiveListener();

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        mRecyclerView = new RecyclerView(this);
        mRecyclerView.setBackgroundColor(Color.BLACK);
        mRecyclerView.setHasFixedSize(true);
        mRecyclerView.setItemViewCacheSize(6);
        mLayoutManager = new LinearLayoutManager(this, RecyclerView.VERTICAL, false);
        mRecyclerView.setLayoutManager(mLayoutManager);
        mSnapHelper = new PagerSnapHelper();
        mSnapHelper.attachToRecyclerView(mRecyclerView);
        mRecyclerView.setAdapter(new ShortsAdapter());

        mRecyclerView.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(@NonNull RecyclerView rv, int newState) {
                if (newState == RecyclerView.SCROLL_STATE_SETTLING || newState == RecyclerView.SCROLL_STATE_IDLE) {
                    View snapView = mSnapHelper.findSnapView(mLayoutManager);
                    if (snapView != null) {
                        int pos = mLayoutManager.getPosition(snapView);
                        if (pos != RecyclerView.NO_POSITION && pos != mCurrentPos) {
                            playAt(pos);
                        }
                    }
                }
            }
        });

        root.addView(mRecyclerView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        // Top bar: Back arrow + "Shorts"
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(14), dp(38), dp(14), dp(12));
        GradientDrawable topGrad = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xBB000000, 0x00000000});
        topBar.setBackground(topGrad);

        TextView backBtn = new TextView(this);
        backBtn.setText("←");
        backBtn.setTextColor(Color.WHITE);
        backBtn.setTextSize(22f);
        backBtn.setPadding(dp(6), dp(4), dp(14), dp(4));
        backBtn.setOnClickListener(v -> finish());

        TextView headerTitle = new TextView(this);
        headerTitle.setText("Shorts");
        headerTitle.setTextColor(Color.WHITE);
        headerTitle.setTextSize(19f);
        headerTitle.setTypeface(null, android.graphics.Typeface.BOLD);
        LinearLayout.LayoutParams htLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        topBar.addView(backBtn);
        topBar.addView(headerTitle, htLp);

        TextView moreBtn = new TextView(this);
        moreBtn.setText("⋮");
        moreBtn.setTextColor(Color.WHITE);
        moreBtn.setTextSize(22f);
        moreBtn.setTypeface(null, android.graphics.Typeface.BOLD);
        moreBtn.setPadding(dp(12), dp(4), dp(8), dp(4));
        moreBtn.setOnClickListener(v -> showMoreOptions(mCurrentPos));
        topBar.addView(moreBtn);

        root.addView(topBar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP));

        // Interactive bottom red scrub bar (auto-fades after 2.5s; touch/drag to reveal & seek)
        mSeekBar = new SeekBar(this);
        mSeekBar.setMax(1000);
        mSeekBar.setProgress(0);
        mSeekBar.setPadding(0, dp(10), 0, dp(10));
        GradientDrawable track = new GradientDrawable();
        track.setColor(0x33FFFFFF);
        track.setSize(0, dp(3));
        GradientDrawable fill = new GradientDrawable();
        fill.setColor(0xFFFF0033);
        fill.setSize(0, dp(3));
        ClipDrawable clip = new ClipDrawable(fill, Gravity.START, ClipDrawable.HORIZONTAL);
        LayerDrawable layers = new LayerDrawable(new android.graphics.drawable.Drawable[]{track, clip});
        layers.setId(0, android.R.id.background);
        layers.setId(1, android.R.id.progress);
        mSeekBar.setProgressDrawable(layers);
        GradientDrawable thumb = new GradientDrawable();
        thumb.setShape(GradientDrawable.OVAL);
        thumb.setColor(0xFFFF0033);
        thumb.setSize(dp(12), dp(12));
        mSeekBar.setThumb(thumb);
        mSeekBar.setSplitTrack(false);

        mSeekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (fromUser && mPlayer != null) {
                    long dur = mPlayer.getDuration();
                    if (dur > 0) {
                        mPlayer.seekTo((dur * progress) / 1000L);
                    }
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar sb) {
                mUserScrubbing = true;
                mHandler.removeCallbacks(mHideScrubRunnable);
                sb.animate().alpha(1f).setDuration(120).start();
            }

            @Override
            public void onStopTrackingTouch(SeekBar sb) {
                mUserScrubbing = false;
                scheduleScrubFade();
            }
        });

        FrameLayout.LayoutParams progLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(30),
                Gravity.BOTTOM);
        progLp.bottomMargin = dp(2);
        root.addView(mSeekBar, progLp);
        scheduleScrubFade();

        setContentView(root);

        int safeStart = Math.max(0, Math.min(startIndex, mVideoIds.size() - 1));
        mRecyclerView.scrollToPosition(safeStart);
        mRecyclerView.post(() -> playAt(safeStart));
        mHandler.post(mProgressTick);
    }

    private void scheduleScrubFade() {
        mHandler.removeCallbacks(mHideScrubRunnable);
        mHandler.postDelayed(mHideScrubRunnable, 2500);
    }

    private GradientDrawable glassCircleBg() {
        GradientDrawable d = new GradientDrawable();
        d.setColor(0x6616161C);
        d.setStroke(dp(1), 0x26FFFFFF);
        d.setShape(GradientDrawable.OVAL);
        return d;
    }

    private GradientDrawable subscribePillBg(boolean subscribed) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(subscribed ? 0x9926262E : Color.WHITE);
        if (subscribed) {
            d.setStroke(dp(1), 0x33FFFFFF);
        }
        d.setCornerRadius(dp(99));
        return d;
    }

    private final Player.Listener mActiveListener = new Player.Listener() {
        @Override
        public void onRenderedFirstFrame() {
            RecyclerView.ViewHolder vh = mRecyclerView.findViewHolderForAdapterPosition(mCurrentPos);
            if (vh instanceof ShortViewHolder) {
                ((ShortViewHolder) vh).thumbIv.setVisibility(View.GONE);
                ((ShortViewHolder) vh).spinner.setVisibility(View.GONE);
            }
        }

        @Override
        public void onPlaybackStateChanged(int playbackState) {
            RecyclerView.ViewHolder vh = mRecyclerView.findViewHolderForAdapterPosition(mCurrentPos);
            if (vh instanceof ShortViewHolder) {
                ShortViewHolder svh = (ShortViewHolder) vh;
                if (playbackState == Player.STATE_READY) {
                    svh.thumbIv.setVisibility(View.GONE);
                    svh.spinner.setVisibility(View.GONE);
                }
            }
        }

        @Override
        public void onPlayerError(@NonNull PlaybackException error) {
            if (mCurrentPos >= 0 && mCurrentPos < mVideoIds.size()) {
                String vid = mVideoIds.get(mCurrentPos);
                mUrlCache.remove(vid);
                String fb = mFallbackUrlCache.remove(vid);
                if (!TextUtils.isEmpty(fb)) {
                    mUrlCache.put(vid, fb);
                    startStream(mCurrentPos, fb);
                }
            }
        }
    };

    private synchronized SimpleCache getShortsCache() {
        if (sShortsCache == null) {
            java.io.File dir = new java.io.File(getCacheDir(), "shorts_cache");
            sShortsCache = new SimpleCache(
                    dir,
                    new LeastRecentlyUsedCacheEvictor(64L * 1024 * 1024),
                    new StandaloneDatabaseProvider(getApplicationContext()));
        }
        return sShortsCache;
    }

    private ExoPlayer buildPlayer() {
        DefaultTrackSelector trackSelector = new DefaultTrackSelector(this);
        trackSelector.setParameters(trackSelector.buildUponParameters()
                .setMaxVideoSize(1280, 1920)
                .setMinVideoSize(640, 640));
        DefaultLoadControl loadControl = new DefaultLoadControl.Builder()
                .setBufferDurationsMs(600, 8000, 100, 250)
                .build();
        DefaultHttpDataSource.Factory httpFactory = new DefaultHttpDataSource.Factory()
                .setAllowCrossProtocolRedirects(true);
        DefaultDataSource.Factory upstreamFactory = new DefaultDataSource.Factory(this, httpFactory);
        CacheDataSource.Factory cacheFactory = new CacheDataSource.Factory()
                .setCache(getShortsCache())
                .setUpstreamDataSourceFactory(upstreamFactory)
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR);
        ExoPlayer p = new ExoPlayer.Builder(this)
                .setMediaSourceFactory(new DefaultMediaSourceFactory(cacheFactory))
                .setTrackSelector(trackSelector)
                .setLoadControl(loadControl)
                .build();
        p.setRepeatMode(Player.REPEAT_MODE_ONE);
        return p;
    }

    private void attachActiveListener() {
        if (mNextPlayer != null) mNextPlayer.removeListener(mActiveListener);
        if (mPlayer != null) {
            mPlayer.removeListener(mActiveListener);
            mPlayer.addListener(mActiveListener);
        }
    }

    private void playAt(int position) {
        if (position < 0 || position >= mVideoIds.size()) return;
        mCurrentPos = position;

        boolean usedPrewarmed = (position == mNextPreparedPos && mNextPlayer != null);
        if (usedPrewarmed) {
            if (mPlayer != null) {
                mPlayer.pause();
                mPlayer.stop();
                mPlayer.clearMediaItems();
            }
            ExoPlayer tmp = mPlayer;
            mPlayer = mNextPlayer;
            mNextPlayer = tmp;
            mNextPreparedPos = -1;
            attachActiveListener();
        } else {
            if (mPlayer != null) {
                mPlayer.stop();
                mPlayer.clearMediaItems();
            }
        }

        for (int i = 0; i < mRecyclerView.getChildCount(); i++) {
            RecyclerView.ViewHolder vh = mRecyclerView.getChildViewHolder(mRecyclerView.getChildAt(i));
            if (vh instanceof ShortViewHolder) {
                ShortViewHolder svh = (ShortViewHolder) vh;
                if (svh.getBindingAdapterPosition() == position) {
                    svh.playerView.setPlayer(mPlayer);
                    svh.spinner.setVisibility(View.GONE);
                    if (usedPrewarmed && mPlayer != null && mPlayer.getPlaybackState() == Player.STATE_READY) {
                        svh.thumbIv.setVisibility(View.GONE);
                    }
                } else {
                    svh.playerView.setPlayer(null);
                    svh.spinner.setVisibility(View.GONE);
                }
            }
        }

        String vid = mVideoIds.get(position);
        if (usedPrewarmed) {
            if (mPlayer != null) {
                mPlayer.setPlayWhenReady(true);
                mPlayer.play();
            }
        } else {
            String cachedUrl = mUrlCache.get(vid);
            if (!TextUtils.isEmpty(cachedUrl)) {
                startStream(position, cachedUrl);
            } else {
                new Thread(() -> {
                    try {
                        MediaItemFormatInfo formatInfo = YouTubeServiceManager.instance()
                                .getMediaItemService().getFormatInfo(vid);
                        String streamUrl = pickStreamUrl(formatInfo, vid);
                        if (!TextUtils.isEmpty(streamUrl)) {
                            mUrlCache.put(vid, streamUrl);
                            runOnUiThread(() -> {
                                if (!isFinishing() && !isDestroyed() && mCurrentPos == position) {
                                    startStream(position, streamUrl);
                                }
                            });
                        }
                    } catch (Throwable ignored) {}
                }).start();
            }
        }

        // Pre-warm next ExoPlayer + preload next 4 URLs so next swipe starts with zero delay
        prewarmNextPlayer(position + 1);
        preloadUrl(position + 2);
        preloadUrl(position + 3);
        preloadUrl(position + 4);

        if (mSeekBar != null) {
            mSeekBar.setAlpha(1f);
            scheduleScrubFade();
        }
        // Endless Shorts: fetch more Shorts when within 6 items of the end
        if (position >= mVideoIds.size() - 6) {
            loadMoreShorts();
        }

        // Load metadata (avatar, subscribe state, like/comment counts) without cancelling other items
        fetchMetadata(position);
        fetchMetadata(position + 1);
        fetchMetadata(position + 2);
    }

    private void fetchMetadata(int position) {
        if (position < 0 || position >= mVideoIds.size()) return;
        String vid = mVideoIds.get(position);
        if (mMetaCache.containsKey(vid)) return;
        new Thread(() -> {
            try {
                MediaItemService svc = YouTubeServiceManager.instance().getMediaItemService();
                MediaItemMetadata metadata = svc.getMetadata(vid);
                if (metadata == null) {
                    metadata = svc.getMetadataObserve(vid).blockingFirst();
                }
                if (metadata == null || isFinishing() || isDestroyed()) return;
                final MediaItemMetadata finalMeta = metadata;
                mMetaCache.put(vid, finalMeta);
                if (finalMeta.isSubscribed() && !TextUtils.isEmpty(finalMeta.getChannelId())) {
                    mSubscribedChannels.add(finalMeta.getChannelId());
                }
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    RecyclerView.ViewHolder vh = mRecyclerView.findViewHolderForAdapterPosition(position);
                    if (vh instanceof ShortViewHolder) {
                        bindMetadata((ShortViewHolder) vh, position, finalMeta);
                    }
                });
            } catch (Throwable ignored) {}
        }).start();
    }

    private void loadMoreShorts() {
        if (mLoadingMoreShorts) return;
        mLoadingMoreShorts = true;
        new Thread(() -> {
            try {
                com.liskovsoft.mediaserviceinterfaces.ContentService cs =
                        YouTubeServiceManager.instance().getContentService();
                MediaGroup group = null;
                if (!mShortsFallbackMode) {
                    group = (mLastShortsGroup == null)
                            ? cs.getShortsObserve().blockingFirst()
                            : cs.continueGroup(mLastShortsGroup);
                }
                List<com.liskovsoft.mediaserviceinterfaces.data.MediaItem> items =
                        group != null ? group.getMediaItems() : null;
                if (items == null || items.isEmpty()) {
                    mShortsFallbackMode = true;
                    group = cs.getRecommendedObserve().blockingFirst();
                    items = group != null ? group.getMediaItems() : null;
                }
                if (group != null) {
                    mLastShortsGroup = group;
                }
                if (items != null && !items.isEmpty()) {
                    List<String> newIds = new ArrayList<>();
                    List<String> newTitles = new ArrayList<>();
                    List<String> newChans = new ArrayList<>();
                    for (com.liskovsoft.mediaserviceinterfaces.data.MediaItem it : items) {
                        if (it != null && !TextUtils.isEmpty(it.getVideoId()) && !mVideoIds.contains(it.getVideoId())) {
                            newIds.add(it.getVideoId());
                            newTitles.add(it.getTitle() != null ? it.getTitle() : "");
                            newChans.add(it.getAuthor() != null ? it.getAuthor() : "");
                        }
                    }
                    if (!newIds.isEmpty()) {
                        runOnUiThread(() -> {
                            if (isFinishing() || isDestroyed()) return;
                            int start = mVideoIds.size();
                            mVideoIds.addAll(newIds);
                            mTitles.addAll(newTitles);
                            mChannels.addAll(newChans);
                            if (mRecyclerView.getAdapter() != null) {
                                mRecyclerView.getAdapter().notifyItemRangeInserted(start, newIds.size());
                            }
                        });
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                mLoadingMoreShorts = false;
            }
        }).start();
    }

    private void prewarmNextPlayer(int position) {
        if (position < 0 || position >= mVideoIds.size() || mNextPlayer == null) return;
        String vid = mVideoIds.get(position);
        String cachedUrl = mUrlCache.get(vid);
        if (!TextUtils.isEmpty(cachedUrl)) {
            mNextPreparedPos = position;
            mNextPlayer.stop();
            mNextPlayer.clearMediaItems();
            mNextPlayer.setMediaItem(buildMediaItem(cachedUrl));
            mNextPlayer.setPlayWhenReady(false);
            mNextPlayer.prepare();
        } else {
            new Thread(() -> {
                try {
                    MediaItemFormatInfo info = YouTubeServiceManager.instance()
                            .getMediaItemService().getFormatInfo(vid);
                    String url = pickStreamUrl(info, vid);
                    if (!TextUtils.isEmpty(url)) {
                        mUrlCache.put(vid, url);
                        runOnUiThread(() -> {
                            if (!isFinishing() && !isDestroyed() && mNextPlayer != null && mCurrentPos + 1 == position) {
                                mNextPreparedPos = position;
                                mNextPlayer.stop();
                                mNextPlayer.clearMediaItems();
                                mNextPlayer.setMediaItem(buildMediaItem(url));
                                mNextPlayer.setPlayWhenReady(false);
                                mNextPlayer.prepare();
                            }
                        });
                    }
                } catch (Throwable ignored) {}
            }).start();
        }
    }

    private MediaItem buildMediaItem(String url) {
        if (url != null && url.endsWith(".mpd")) {
            return new MediaItem.Builder()
                    .setUri(Uri.parse(url))
                    .setMimeType(MimeTypes.APPLICATION_MPD)
                    .build();
        }
        return MediaItem.fromUri(Uri.parse(url));
    }

    private void startStream(int position, String streamUrl) {
        if (mPlayer == null || isFinishing() || isDestroyed() || mCurrentPos != position) return;
        mPlayer.setMediaItem(buildMediaItem(streamUrl));
        mPlayer.prepare();
        mPlayer.setPlayWhenReady(true);
    }

    private void preloadUrl(int position) {
        if (position < 0 || position >= mVideoIds.size()) return;
        String vid = mVideoIds.get(position);
        if (mUrlCache.containsKey(vid)) return;
        new Thread(() -> {
            try {
                MediaItemFormatInfo info = YouTubeServiceManager.instance()
                        .getMediaItemService().getFormatInfo(vid);
                String url = pickStreamUrl(info, vid);
                if (!TextUtils.isEmpty(url)) {
                    mUrlCache.put(vid, url);
                }
            } catch (Throwable ignored) {}
        }).start();
    }

    private void bindMetadata(ShortViewHolder holder, int position, MediaItemMetadata meta) {
        if (meta == null) return;
        if (!TextUtils.isEmpty(meta.getAuthor())) {
            String author = meta.getAuthor().trim();
            holder.chanTv.setText(author.startsWith("@") ? author : "@" + author);
        }
        if (!TextUtils.isEmpty(meta.getAuthorImageUrl())) {
            Glide.with(this)
                    .load(meta.getAuthorImageUrl())
                    .circleCrop()
                    .into(holder.avatarIv);
        }
        String chId = meta.getChannelId();
        boolean subbed = !TextUtils.isEmpty(chId) && mSubscribedChannels.contains(chId);
        holder.subBtn.setText(subbed ? "Subscribed" : "Subscribe");
        holder.subBtn.setTextColor(subbed ? Color.WHITE : Color.BLACK);
        holder.subBtn.setBackground(subscribePillBg(subbed));
        holder.subBtn.setVisibility(TextUtils.isEmpty(chId) ? View.GONE : View.VISIBLE);

        boolean liked = mLikedIds.contains(mVideoIds.get(position));
        String likeCount = !TextUtils.isEmpty(meta.getLikeCount()) ? meta.getLikeCount() : (liked ? "1" : "Like");
        if (liked && !TextUtils.isEmpty(meta.getLikeCount())) {
            likeCount = bumpCountString(meta.getLikeCount(), 1);
        }
        holder.likeLabel.setText(likeCount);

        String commentCount = !TextUtils.isEmpty(meta.getCommentsCount()) ? meta.getCommentsCount() : "0";
        holder.commentLabel.setText(commentCount);
    }

    private String bumpCountString(String raw, int delta) {
        if (TextUtils.isEmpty(raw)) return delta > 0 ? "1" : "0";
        String trimmed = raw.trim();
        try {
            String digitsOnly = trimmed.replace(",", "");
            if (digitsOnly.matches("^[0-9]+$")) {
                long val = Long.parseLong(digitsOnly);
                return String.valueOf(Math.max(0, val + delta));
            }
        } catch (Throwable ignored) {}
        return delta > 0 ? trimmed + " +1" : trimmed;
    }

    private void toggleLike(int position, TextView likeIcon, TextView likeLabel) {
        if (position < 0 || position >= mVideoIds.size()) return;
        String videoId = mVideoIds.get(position);
        boolean nowLiked = !mLikedIds.contains(videoId);
        MediaItemMetadata meta = mMetaCache.get(videoId);
        String baseCount = meta != null && !TextUtils.isEmpty(meta.getLikeCount()) ? meta.getLikeCount() : null;
        if (nowLiked) {
            mLikedIds.add(videoId);
            likeIcon.setText("♥");
            likeIcon.setTextColor(0xFFFF4757);
            likeLabel.setText(baseCount != null ? bumpCountString(baseCount, 1) : "1");
        } else {
            mLikedIds.remove(videoId);
            likeIcon.setText("♡");
            likeIcon.setTextColor(Color.WHITE);
            likeLabel.setText(baseCount != null ? baseCount : "Like");
        }

        likeIcon.animate().scaleX(1.3f).scaleY(1.3f).setDuration(120)
                .withEndAction(() -> likeIcon.animate().scaleX(1f).scaleY(1f).setDuration(120).start())
                .start();

        new Thread(() -> {
            try {
                com.liskovsoft.youtubeapi.service.data.YouTubeMediaItem item =
                        new com.liskovsoft.youtubeapi.service.data.YouTubeMediaItem();
                item.setVideoId(videoId);
                MediaItemService svc = YouTubeServiceManager.instance().getMediaItemService();
                if (nowLiked) svc.setLike(item);
                else svc.removeLike(item);
            } catch (Throwable ignored) {}
        }).start();
    }

    private void toggleSubscribe(int position, TextView subBtn) {
        if (position < 0 || position >= mVideoIds.size()) return;
        MediaItemMetadata meta = mMetaCache.get(mVideoIds.get(position));
        if (meta == null || TextUtils.isEmpty(meta.getChannelId())) return;
        String chId = meta.getChannelId();
        boolean nowSub = !mSubscribedChannels.contains(chId);
        if (nowSub) mSubscribedChannels.add(chId);
        else mSubscribedChannels.remove(chId);

        subBtn.setText(nowSub ? "Subscribed" : "Subscribe");
        subBtn.setTextColor(nowSub ? Color.WHITE : Color.BLACK);
        subBtn.setBackground(subscribePillBg(nowSub));

        new Thread(() -> {
            try {
                MediaItemService svc = YouTubeServiceManager.instance().getMediaItemService();
                if (nowSub) svc.subscribe(chId);
                else svc.unsubscribe(chId);
            } catch (Throwable ignored) {}
        }).start();
    }

    private void openChannel(int position) {
        if (position < 0 || position >= mVideoIds.size()) return;
        MediaItemMetadata meta = mMetaCache.get(mVideoIds.get(position));
        if (meta == null || TextUtils.isEmpty(meta.getChannelId())) return;
        Video v = new Video();
        v.channelId = meta.getChannelId();
        v.author = meta.getAuthor();
        v.title = meta.getAuthor();
        ChannelPresenter.instance(this).openChannel(v);
    }

    private void openComments(int position) {
        if (position < 0 || position >= mVideoIds.size()) return;
        MediaItemMetadata meta = mMetaCache.get(mVideoIds.get(position));
        String key = meta != null ? meta.getCommentsKey() : null;
        if (TextUtils.isEmpty(key)) {
            Toast.makeText(this, "Comments unavailable for this Short", Toast.LENGTH_SHORT).show();
            return;
        }
        new Thread(() -> {
            try {
                CommentGroup group = YouTubeServiceManager.instance().getCommentsService()
                        .getCommentsObserve(key)
                        .blockingFirst();
                runOnUiThread(() -> {
                    if (!isFinishing() && !isDestroyed()) {
                        showCommentsDialog(group);
                    }
                });
            } catch (Throwable t) {
                runOnUiThread(() -> {
                    if (!isFinishing() && !isDestroyed()) {
                        Toast.makeText(this, "Could not load comments", Toast.LENGTH_SHORT).show();
                    }
                });
            }
        }).start();
    }

    private void showMoreOptions(int position) {
        if (position < 0 || position >= mVideoIds.size()) return;
        String[] opts = new String[]{"Download Short", "Open Channel", "Share Short", "Copy Link"};
        new AlertDialog.Builder(this)
                .setTitle("Options")
                .setItems(opts, (d, which) -> {
                    if (which == 0) {
                        downloadShort(position);
                    } else if (which == 1) {
                        openChannel(position);
                    } else if (which == 2) {
                        shareShort(position);
                    } else if (which == 3) {
                        String url = "https://youtube.com/shorts/" + mVideoIds.get(position);
                        android.content.ClipboardManager cm = (android.content.ClipboardManager)
                                getSystemService(CLIPBOARD_SERVICE);
                        if (cm != null) {
                            cm.setPrimaryClip(android.content.ClipData.newPlainText("Short URL", url));
                            Toast.makeText(this, "Link copied", Toast.LENGTH_SHORT).show();
                        }
                    }
                })
                .show();
    }

    private void downloadShort(int position) {
        if (position < 0 || position >= mVideoIds.size()) return;
        String vid = mVideoIds.get(position);
        Toast.makeText(this, "Starting download...", Toast.LENGTH_SHORT).show();
        Video v = new Video();
        v.videoId = vid;
        MediaServiceManager.instance().loadFormatInfo(v, info -> {
            String url = null;
            if (info != null) {
                if (info.getUrlFormats() != null && !info.getUrlFormats().isEmpty()) {
                    MediaFormat best = null;
                    int bestH = -1;
                    for (MediaFormat f : info.getUrlFormats()) {
                        if (f != null && !TextUtils.isEmpty(f.getUrl()) && f.getHeight() > bestH) {
                            bestH = f.getHeight();
                            best = f;
                        }
                    }
                    if (best != null) url = best.getUrl();
                }
                if (TextUtils.isEmpty(url) && info.getAdaptiveFormats() != null) {
                    for (MediaFormat f : info.getAdaptiveFormats()) {
                        if (f != null && !TextUtils.isEmpty(f.getUrl())
                                && f.getMimeType() != null && f.getMimeType().contains("video/mp4")) {
                            url = f.getUrl();
                            break;
                        }
                    }
                }
            }
            final String dlUrl = url;
            runOnUiThread(() -> {
                if (TextUtils.isEmpty(dlUrl)) {
                    Toast.makeText(this, "No downloadable MP4 stream found", Toast.LENGTH_SHORT).show();
                    return;
                }
                try {
                    DownloadManager dm = (DownloadManager) getSystemService(DOWNLOAD_SERVICE);
                    DownloadManager.Request req = new DownloadManager.Request(Uri.parse(dlUrl));
                    req.addRequestHeader("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120.0 Mobile Safari/537.36");
                    String rawTitle = position < mTitles.size() ? mTitles.get(position) : "short";
                    String safeTitle = rawTitle.replaceAll("[^a-zA-Z0-9._-]", "_");
                    if (safeTitle.length() > 40) safeTitle = safeTitle.substring(0, 40);
                    req.setTitle("ArpXTube - " + rawTitle);
                    req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
                    req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS,
                            "ArpXTube_" + safeTitle + "_" + vid + ".mp4");
                    if (dm != null) {
                        dm.enqueue(req);
                        Toast.makeText(this, "Downloading to Downloads folder", Toast.LENGTH_SHORT).show();
                    }
                } catch (Throwable t) {
                    Toast.makeText(this, "Download failed", Toast.LENGTH_SHORT).show();
                }
            });
        });
    }

    private void showCommentsDialog(CommentGroup group) {
        List<CommentItem> items = group != null ? group.getComments() : null;
        if (items == null || items.isEmpty()) {
            Toast.makeText(this, "No comments yet", Toast.LENGTH_SHORT).show();
            return;
        }
        BottomSheetDialog sheet = new BottomSheetDialog(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable sheetBg = new GradientDrawable();
        sheetBg.setColor(0xFF16161B);
        sheetBg.setCornerRadii(new float[]{dp(20), dp(20), dp(20), dp(20), 0, 0, 0, 0});
        root.setBackground(sheetBg);

        // Drag handle
        View handle = new View(this);
        GradientDrawable handleBg = new GradientDrawable();
        handleBg.setColor(0x44FFFFFF);
        handleBg.setCornerRadius(dp(99));
        handle.setBackground(handleBg);
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(dp(40), dp(4));
        hLp.gravity = Gravity.CENTER_HORIZONTAL;
        hLp.topMargin = dp(10);
        hLp.bottomMargin = dp(10);
        root.addView(handle, hLp);

        // Header row: Comments + count + Close
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(18), dp(4), dp(14), dp(12));

        TextView title = new TextView(this);
        String countText = "";
        if (mCurrentPos >= 0 && mCurrentPos < mVideoIds.size()) {
            MediaItemMetadata meta = mMetaCache.get(mVideoIds.get(mCurrentPos));
            if (meta != null && !TextUtils.isEmpty(meta.getCommentsCount())) {
                countText = "  " + meta.getCommentsCount();
            }
        }
        title.setText("Comments" + countText);
        title.setTextColor(Color.WHITE);
        title.setTextSize(18f);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        header.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView closeBtn = new TextView(this);
        closeBtn.setText("✕");
        closeBtn.setTextColor(Color.WHITE);
        closeBtn.setTextSize(18f);
        closeBtn.setPadding(dp(10), dp(4), dp(6), dp(4));
        closeBtn.setOnClickListener(v -> sheet.dismiss());
        header.addView(closeBtn);
        root.addView(header);

        View divider = new View(this);
        divider.setBackgroundColor(0x1FFFFFFF);
        root.addView(divider, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));

        NestedScrollView scroll = new NestedScrollView(this);
        scroll.setNestedScrollingEnabled(true);
        int maxH = (int) (getResources().getDisplayMetrics().heightPixels * 0.65f);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(16), dp(8), dp(16), dp(20));

        final EditText input = new EditText(this);
        input.setHint("Add a comment...");
        input.setHintTextColor(0x88FFFFFF);
        input.setTextColor(Color.WHITE);
        input.setTextSize(14f);
        GradientDrawable inputBg = new GradientDrawable();
        inputBg.setColor(0x22FFFFFF);
        inputBg.setCornerRadius(dp(20));
        input.setBackground(inputBg);
        input.setPadding(dp(14), dp(8), dp(14), dp(8));

        final String activeVid = (mCurrentPos >= 0 && mCurrentPos < mVideoIds.size())
                ? mVideoIds.get(mCurrentPos) : "";
        final String[] replyTargetId = new String[]{null};
        appendCommentsToList(list, items, activeVid, input, replyTargetId);

        if (!TextUtils.isEmpty(group.getNextCommentsKey())) {
            final String[] nextKeyHolder = new String[]{group.getNextCommentsKey()};
            TextView loadMoreBtn = new TextView(this);
            loadMoreBtn.setText("Load more comments");
            loadMoreBtn.setTextColor(0xFF3EA6FF);
            loadMoreBtn.setTextSize(14f);
            loadMoreBtn.setTypeface(null, android.graphics.Typeface.BOLD);
            loadMoreBtn.setGravity(Gravity.CENTER);
            loadMoreBtn.setPadding(0, dp(12), 0, dp(12));
            loadMoreBtn.setOnClickListener(v -> {
                String k = nextKeyHolder[0];
                if (TextUtils.isEmpty(k)) return;
                loadMoreBtn.setText("Loading...");
                new Thread(() -> {
                    try {
                        CommentGroup more = YouTubeServiceManager.instance().getCommentsService()
                                .getCommentsObserve(k)
                                .blockingFirst();
                        runOnUiThread(() -> {
                            list.removeView(loadMoreBtn);
                            if (more != null && more.getComments() != null) {
                                appendCommentsToList(list, more.getComments(), activeVid, input, replyTargetId);
                            }
                            String nk = more != null ? more.getNextCommentsKey() : null;
                            nextKeyHolder[0] = nk;
                            if (!TextUtils.isEmpty(nk)) {
                                loadMoreBtn.setText("Load more comments");
                                list.addView(loadMoreBtn);
                            }
                        });
                    } catch (Throwable ignored) {
                        runOnUiThread(() -> loadMoreBtn.setText("Load more comments"));
                    }
                }).start();
            });
            list.addView(loadMoreBtn);
        }
        scroll.addView(list);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, maxH));

        // Bottom comment composer bar
        View div2 = new View(this);
        div2.setBackgroundColor(0x1FFFFFFF);
        root.addView(div2, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));

        LinearLayout composer = new LinearLayout(this);
        composer.setOrientation(LinearLayout.HORIZONTAL);
        composer.setGravity(Gravity.CENTER_VERTICAL);
        composer.setPadding(dp(12), dp(8), dp(12), dp(12));

        TextView sendBtn = new TextView(this);
        sendBtn.setText("Send");
        sendBtn.setTextColor(Color.BLACK);
        sendBtn.setTextSize(13f);
        sendBtn.setTypeface(null, android.graphics.Typeface.BOLD);
        sendBtn.setPadding(dp(14), dp(8), dp(14), dp(8));
        GradientDrawable sendBg = new GradientDrawable();
        sendBg.setColor(Color.WHITE);
        sendBg.setCornerRadius(dp(20));
        sendBtn.setBackground(sendBg);

        LinearLayout.LayoutParams inLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        inLp.rightMargin = dp(8);
        composer.addView(input, inLp);
        composer.addView(sendBtn);
        root.addView(composer);

        final int activePos = mCurrentPos;
        sendBtn.setOnClickListener(v -> {
            String txt = input.getText() != null ? input.getText().toString().trim() : "";
            if (txt.isEmpty() || activePos < 0 || activePos >= mVideoIds.size()) return;
            String vid = mVideoIds.get(activePos);
            String parentId = replyTargetId[0];
            sendBtn.setEnabled(false);
            new Thread(() -> {
                try {
                    com.liskovsoft.mediaserviceinterfaces.CommentsService cs =
                            YouTubeServiceManager.instance().getCommentsService();
                    CommentItem posted = TextUtils.isEmpty(parentId)
                            ? cs.createCommentObserve(vid, txt).blockingFirst()
                            : cs.createReplyObserve(vid, parentId, txt).blockingFirst();
                    runOnUiThread(() -> {
                        sendBtn.setEnabled(true);
                        input.setText("");
                        input.setHint("Add a comment...");
                        replyTargetId[0] = null;
                        Toast.makeText(this, TextUtils.isEmpty(parentId) ? "Comment posted!" : "Reply posted!", Toast.LENGTH_SHORT).show();
                        View row = buildCommentRow(
                                posted != null && !TextUtils.isEmpty(posted.getAuthorName()) ? posted.getAuthorName() : "You",
                                posted != null ? posted.getAuthorPhoto() : null,
                                "Just now",
                                posted != null && !TextUtils.isEmpty(posted.getMessage()) ? posted.getMessage() : txt,
                                "0",
                                posted != null ? posted.getId() : null,
                                posted != null ? posted.getReplyCount() : null,
                                vid, input, replyTargetId);
                        list.addView(row, 0);
                    });
                } catch (Throwable t) {
                    runOnUiThread(() -> {
                        sendBtn.setEnabled(true);
                        Toast.makeText(this, "Sign in to post comments", Toast.LENGTH_SHORT).show();
                    });
                }
            }).start();
        });

        sheet.setContentView(root);
        sheet.getBehavior().setState(BottomSheetBehavior.STATE_EXPANDED);
        sheet.getBehavior().setSkipCollapsed(true);
        sheet.show();
    }

    private void appendCommentsToList(LinearLayout list, List<CommentItem> items, String videoId,
                                      EditText input, String[] replyTargetId) {
        if (items == null) return;
        for (CommentItem c : items) {
            if (c == null) continue;
            if (TextUtils.isEmpty(c.getMessage()) && TextUtils.isEmpty(c.getAuthorName())) continue;
            String author = !TextUtils.isEmpty(c.getAuthorName()) ? c.getAuthorName() : "YouTube User";
            String date = !TextUtils.isEmpty(c.getPublishedDate()) ? c.getPublishedDate() : "";
            String msg = !TextUtils.isEmpty(c.getMessage()) ? c.getMessage() : "";
            View row = buildCommentRow(author, c.getAuthorPhoto(), date, msg,
                    c.getLikeCount(), c.getId(), c.getReplyCount(), videoId, input, replyTargetId);
            list.addView(row);
        }
    }

    private View buildCommentRow(String author, String photoUrl, String date, String msg,
                                 String likeCount, String commentId, String replyCount,
                                 String videoId, EditText input, String[] replyTargetId) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(10), 0, dp(10));

        ImageView av = new ImageView(this);
        av.setBackground(glassCircleBg());
        LinearLayout.LayoutParams avLp = new LinearLayout.LayoutParams(dp(34), dp(34));
        avLp.rightMargin = dp(12);
        row.addView(av, avLp);
        if (!TextUtils.isEmpty(photoUrl)) {
            Glide.with(this).load(photoUrl).circleCrop().into(av);
        }

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView metaTv = new TextView(this);
        metaTv.setText(author + (!TextUtils.isEmpty(date) ? " • " + date : ""));
        metaTv.setTextColor(0x99FFFFFF);
        metaTv.setTextSize(12f);
        col.addView(metaTv);

        TextView msgTv = new TextView(this);
        msgTv.setText(msg);
        msgTv.setTextColor(Color.WHITE);
        msgTv.setTextSize(14f);
        msgTv.setPadding(0, dp(3), 0, dp(6));
        col.addView(msgTv);

        LinearLayout actRow = new LinearLayout(this);
        actRow.setOrientation(LinearLayout.HORIZONTAL);
        actRow.setGravity(Gravity.CENTER_VERTICAL);

        final boolean[] cLiked = new boolean[]{false};
        TextView likeBtn = new TextView(this);
        String initLike = !TextUtils.isEmpty(likeCount) ? likeCount : "0";
        likeBtn.setText("👍 " + initLike);
        likeBtn.setTextColor(0xCCFFFFFF);
        likeBtn.setTextSize(12.5f);
        likeBtn.setPadding(0, dp(4), dp(18), dp(4));
        likeBtn.setOnClickListener(v -> {
            cLiked[0] = !cLiked[0];
            likeBtn.setTextColor(cLiked[0] ? 0xFF3EA6FF : 0xCCFFFFFF);
            likeBtn.setText("👍 " + (cLiked[0] ? bumpCountString(initLike, 1) : initLike));
            if (!TextUtils.isEmpty(commentId)) {
                new Thread(() -> {
                    try {
                        YouTubeServiceManager.instance().getCommentsService()
                                .toggleLikeObserve(commentId).blockingFirst();
                    } catch (Throwable ignored) {}
                }).start();
            }
        });
        actRow.addView(likeBtn);

        TextView dislikeBtn = new TextView(this);
        dislikeBtn.setText("👎");
        dislikeBtn.setTextColor(0x99FFFFFF);
        dislikeBtn.setTextSize(12.5f);
        dislikeBtn.setPadding(0, dp(4), dp(16), dp(4));
        dislikeBtn.setOnClickListener(v -> {
            dislikeBtn.setTextColor(0xFFFF6B81);
            if (!TextUtils.isEmpty(commentId)) {
                new Thread(() -> {
                    try {
                        YouTubeServiceManager.instance().getCommentsService()
                                .toggleDislikeObserve(commentId).blockingFirst();
                    } catch (Throwable ignored) {}
                }).start();
            }
        });
        actRow.addView(dislikeBtn);

        TextView replyBtn = new TextView(this);
        replyBtn.setText(!TextUtils.isEmpty(replyCount) ? "💬 " + replyCount + "  Reply" : "💬 Reply");
        replyBtn.setTextColor(0xCCFFFFFF);
        replyBtn.setTextSize(12.5f);
        replyBtn.setPadding(dp(4), dp(4), dp(12), dp(4));
        replyBtn.setOnClickListener(v -> {
            if (!TextUtils.isEmpty(commentId)) {
                if (replyTargetId != null) replyTargetId[0] = commentId;
                input.setHint("Reply to " + author + "...");
                input.requestFocus();
                android.view.inputmethod.InputMethodManager imm = (android.view.inputmethod.InputMethodManager)
                        getSystemService(INPUT_METHOD_SERVICE);
                if (imm != null) imm.showSoftInput(input, 0);
            }
        });
        actRow.addView(replyBtn);

        col.addView(actRow);
        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return row;
    }

    private void shareShort(int position) {
        if (position < 0 || position >= mVideoIds.size()) return;
        String url = "https://youtube.com/shorts/" + mVideoIds.get(position);
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("text/plain");
        send.putExtra(Intent.EXTRA_TEXT, url);
        startActivity(Intent.createChooser(send, "Share Short"));
    }

    private String pickStreamUrl(MediaItemFormatInfo info, String videoId) {
        if (info == null) return null;
        // Save direct HLS/MP4 fallback in case DASH MPD fails on any device
        String directFallback = null;
        if (info.containsHlsUrl() && !TextUtils.isEmpty(info.getHlsManifestUrl())) {
            directFallback = info.getHlsManifestUrl();
        } else if (info.getUrlFormats() != null && !info.getUrlFormats().isEmpty()) {
            MediaFormat best = null;
            int bestH = -1;
            for (MediaFormat f : info.getUrlFormats()) {
                if (f != null && !TextUtils.isEmpty(f.getUrl()) && f.getHeight() > bestH) {
                    bestH = f.getHeight();
                    best = f;
                }
            }
            if (best != null) directFallback = best.getUrl();
        }
        if (!TextUtils.isEmpty(directFallback) && !TextUtils.isEmpty(videoId)) {
            mFallbackUrlCache.put(videoId, directFallback);
        }

        // Prefer DASH MPD manifest so Shorts play in true 720p/1080p HD
        if (info.containsDashFormats()) {
            try (java.io.InputStream mpd = info.createMpdStream()) {
                if (mpd != null) {
                    java.io.File dir = new java.io.File(getCacheDir(), "shorts_mpd");
                    if (!dir.exists()) dir.mkdirs();
                    java.io.File outFile = new java.io.File(dir, videoId + ".mpd");
                    try (java.io.FileOutputStream fos = new java.io.FileOutputStream(outFile)) {
                        byte[] buf = new byte[8192];
                        int r;
                        while ((r = mpd.read(buf)) != -1) {
                            fos.write(buf, 0, r);
                        }
                    }
                    if (outFile.length() > 0) {
                        return Uri.fromFile(outFile).toString();
                    }
                }
            } catch (Throwable ignored) {}
        }
        return directFallback;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (mPlayer != null && mCurrentPos >= 0) {
            RecyclerView.ViewHolder vh = mRecyclerView.findViewHolderForAdapterPosition(mCurrentPos);
            if (vh instanceof ShortViewHolder) {
                ((ShortViewHolder) vh).playerView.setPlayer(mPlayer);
            }
            mPlayer.setPlayWhenReady(true);
            mPlayer.play();
        }
        mHandler.removeCallbacks(mProgressTick);
        mHandler.post(mProgressTick);
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (mPlayer != null) mPlayer.pause();
    }

    @Override
    protected void onDestroy() {
        mHandler.removeCallbacks(mProgressTick);
        mHandler.removeCallbacks(mHideScrubRunnable);
        if (mPlayer != null) {
            mPlayer.release();
            mPlayer = null;
        }
        if (mNextPlayer != null) {
            mNextPlayer.release();
            mNextPlayer = null;
        }
        super.onDestroy();
    }

    private class ShortsAdapter extends RecyclerView.Adapter<ShortViewHolder> {
        @NonNull
        @Override
        public ShortViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            FrameLayout container = new FrameLayout(parent.getContext());
            container.setClipChildren(false);
            container.setClipToPadding(false);
            container.setBackgroundColor(Color.BLACK);
            container.setLayoutParams(new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));

            PlayerView pv = (PlayerView) android.view.LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.view_shorts_player, container, false);
            container.addView(pv, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));

            // Instant thumbnail placeholder so there is zero black screen while buffering
            ImageView thumbIv = new ImageView(parent.getContext());
            thumbIv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            container.addView(thumbIv, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));

            // Center floating heart for double-tap like animation
            TextView heartBurst = new TextView(parent.getContext());
            heartBurst.setText("♥");
            heartBurst.setTextColor(0xFFFF4757);
            heartBurst.setTextSize(88f);
            heartBurst.setAlpha(0f);
            heartBurst.setGravity(Gravity.CENTER);
            container.addView(heartBurst, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER));

            // Bottom dark gradient scrim for readability
            View bottomScrim = new View(parent.getContext());
            bottomScrim.setBackground(new GradientDrawable(
                    GradientDrawable.Orientation.BOTTOM_TOP,
                    new int[]{0xCC000000, 0x00000000}));
            container.addView(bottomScrim, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dp(200),
                    Gravity.BOTTOM));

            ProgressBar spinner = new ProgressBar(parent.getContext());
            spinner.setVisibility(View.GONE);
            container.addView(spinner, new FrameLayout.LayoutParams(
                    dp(40), dp(40), Gravity.CENTER));

            // Bottom-left: Avatar + @Channel + Subscribe pill + Video title
            LinearLayout metaBox = new LinearLayout(parent.getContext());
            metaBox.setOrientation(LinearLayout.VERTICAL);

            LinearLayout channelRow = new LinearLayout(parent.getContext());
            channelRow.setOrientation(LinearLayout.HORIZONTAL);
            channelRow.setGravity(Gravity.CENTER_VERTICAL);

            ImageView avatarIv = new ImageView(parent.getContext());
            avatarIv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            avatarIv.setBackground(glassCircleBg());
            LinearLayout.LayoutParams avLp = new LinearLayout.LayoutParams(dp(34), dp(34));
            avLp.rightMargin = dp(8);
            channelRow.addView(avatarIv, avLp);

            TextView chanTv = new TextView(parent.getContext());
            chanTv.setTextColor(Color.WHITE);
            chanTv.setTextSize(14f);
            chanTv.setTypeface(null, android.graphics.Typeface.BOLD);
            chanTv.setMaxLines(1);
            chanTv.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams chLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            chLp.rightMargin = dp(8);
            channelRow.addView(chanTv, chLp);

            TextView subBtn = new TextView(parent.getContext());
            subBtn.setText("Subscribe");
            subBtn.setTextColor(Color.BLACK);
            subBtn.setTextSize(12.5f);
            subBtn.setTypeface(null, android.graphics.Typeface.BOLD);
            subBtn.setPadding(dp(12), dp(6), dp(12), dp(6));
            subBtn.setBackground(subscribePillBg(false));
            subBtn.setVisibility(View.GONE);
            channelRow.addView(subBtn);

            metaBox.addView(channelRow);

            TextView titleTv = new TextView(parent.getContext());
            titleTv.setTextColor(Color.WHITE);
            titleTv.setTextSize(14f);
            titleTv.setMaxLines(2);
            titleTv.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            tLp.topMargin = dp(8);
            metaBox.addView(titleTv, tLp);

            FrameLayout.LayoutParams metaLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM);
            metaLp.leftMargin = dp(14);
            metaLp.rightMargin = dp(84);
            metaLp.bottomMargin = dp(52);
            container.addView(metaBox, metaLp);

            // Left-side vertical action stack: Like, Comment, Share, Save
            LinearLayout actionsCol = new LinearLayout(parent.getContext());
            actionsCol.setOrientation(LinearLayout.VERTICAL);
            actionsCol.setGravity(Gravity.CENTER_HORIZONTAL);
            actionsCol.setClipChildren(false);
            actionsCol.setClipToPadding(false);

            TextView likeIcon = new TextView(parent.getContext());
            likeIcon.setText("♡");
            likeIcon.setGravity(Gravity.CENTER);
            likeIcon.setTextColor(Color.WHITE);
            likeIcon.setTextSize(24f);
            likeIcon.setIncludeFontPadding(false);
            likeIcon.setMinWidth(dp(44));
            likeIcon.setPadding(dp(6), dp(4), dp(6), dp(4));

            TextView likeLabel = new TextView(parent.getContext());
            likeLabel.setText("Like");
            likeLabel.setGravity(Gravity.CENTER);
            likeLabel.setTextColor(Color.WHITE);
            likeLabel.setTextSize(12f);

            LinearLayout likeWrap = new LinearLayout(parent.getContext());
            likeWrap.setOrientation(LinearLayout.VERTICAL);
            likeWrap.setGravity(Gravity.CENTER);
            likeWrap.setClipChildren(false);
            likeWrap.setClipToPadding(false);
            likeWrap.setPadding(dp(8), dp(6), dp(8), dp(10));
            likeWrap.addView(likeIcon);
            likeWrap.addView(likeLabel);

            TextView commentIcon = new TextView(parent.getContext());
            commentIcon.setText("💬");
            commentIcon.setGravity(Gravity.CENTER);
            commentIcon.setTextColor(Color.WHITE);
            commentIcon.setTextSize(22f);

            TextView commentLabel = new TextView(parent.getContext());
            commentLabel.setText("0");
            commentLabel.setGravity(Gravity.CENTER);
            commentLabel.setTextColor(Color.WHITE);
            commentLabel.setTextSize(12f);

            LinearLayout commentWrap = new LinearLayout(parent.getContext());
            commentWrap.setOrientation(LinearLayout.VERTICAL);
            commentWrap.setGravity(Gravity.CENTER);
            commentWrap.setPadding(dp(8), dp(6), dp(8), dp(10));
            commentWrap.addView(commentIcon);
            commentWrap.addView(commentLabel);

            TextView shareIcon = new TextView(parent.getContext());
            shareIcon.setText("↗");
            shareIcon.setGravity(Gravity.CENTER);
            shareIcon.setTextColor(Color.WHITE);
            shareIcon.setTextSize(24f);

            TextView shareLabel = new TextView(parent.getContext());
            shareLabel.setText("Share");
            shareLabel.setGravity(Gravity.CENTER);
            shareLabel.setTextColor(Color.WHITE);
            shareLabel.setTextSize(12f);

            LinearLayout shareWrap = new LinearLayout(parent.getContext());
            shareWrap.setOrientation(LinearLayout.VERTICAL);
            shareWrap.setGravity(Gravity.CENTER);
            shareWrap.setPadding(dp(8), dp(6), dp(8), dp(10));
            shareWrap.addView(shareIcon);
            shareWrap.addView(shareLabel);

            TextView dlIcon = new TextView(parent.getContext());
            dlIcon.setText("⬇");
            dlIcon.setGravity(Gravity.CENTER);
            dlIcon.setTextColor(Color.WHITE);
            dlIcon.setTextSize(22f);

            TextView dlLabel = new TextView(parent.getContext());
            dlLabel.setText("Save");
            dlLabel.setGravity(Gravity.CENTER);
            dlLabel.setTextColor(Color.WHITE);
            dlLabel.setTextSize(12f);

            LinearLayout dlWrap = new LinearLayout(parent.getContext());
            dlWrap.setOrientation(LinearLayout.VERTICAL);
            dlWrap.setGravity(Gravity.CENTER);
            dlWrap.setPadding(dp(8), dp(6), dp(8), dp(6));
            dlWrap.addView(dlIcon);
            dlWrap.addView(dlLabel);

            actionsCol.addView(likeWrap);
            actionsCol.addView(commentWrap);
            actionsCol.addView(shareWrap);
            actionsCol.addView(dlWrap);

            FrameLayout.LayoutParams actLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM | Gravity.START);
            actLp.leftMargin = dp(8);
            actLp.bottomMargin = dp(135);
            container.addView(actionsCol, actLp);

            return new ShortViewHolder(container, pv, thumbIv, spinner, heartBurst, avatarIv, titleTv, chanTv, subBtn,
                    likeWrap, likeIcon, likeLabel, commentWrap, commentLabel, shareWrap, dlWrap);
        }

        @Override
        public void onBindViewHolder(@NonNull ShortViewHolder holder, int position) {
            holder.titleTv.setText(position < mTitles.size() ? mTitles.get(position) : "");
            String ch = position < mChannels.size() ? mChannels.get(position) : "";
            holder.chanTv.setText(!TextUtils.isEmpty(ch) ? (ch.startsWith("@") ? ch : "@" + ch) : "");

            String vid = mVideoIds.get(position);
            holder.thumbIv.setVisibility(position == mCurrentPos && mPlayer != null && mPlayer.isPlaying()
                    ? View.GONE : View.VISIBLE);
            Glide.with(ShortsReelActivity.this)
                    .load("https://i.ytimg.com/vi/" + vid + "/hqdefault.jpg")
                    .into(holder.thumbIv);
            boolean liked = mLikedIds.contains(vid);
            holder.likeIcon.setText(liked ? "♥" : "♡");
            holder.likeIcon.setTextColor(liked ? 0xFFFF4757 : Color.WHITE);

            MediaItemMetadata cached = mMetaCache.get(vid);
            if (cached != null) {
                bindMetadata(holder, position, cached);
            } else {
                holder.avatarIv.setImageDrawable(null);
                holder.subBtn.setVisibility(View.GONE);
                holder.likeLabel.setText(liked ? "1" : "Like");
                holder.commentLabel.setText("0");
                fetchMetadata(position);
            }

            holder.avatarIv.setOnClickListener(v -> openChannel(holder.getBindingAdapterPosition()));
            holder.chanTv.setOnClickListener(v -> openChannel(holder.getBindingAdapterPosition()));
            holder.subBtn.setOnClickListener(v -> toggleSubscribe(holder.getBindingAdapterPosition(), holder.subBtn));
            holder.likeWrap.setOnClickListener(v -> toggleLike(holder.getBindingAdapterPosition(), holder.likeIcon, holder.likeLabel));
            holder.commentWrap.setOnClickListener(v -> openComments(holder.getBindingAdapterPosition()));
            holder.shareWrap.setOnClickListener(v -> shareShort(holder.getBindingAdapterPosition()));
            holder.dlWrap.setOnClickListener(v -> downloadShort(holder.getBindingAdapterPosition()));

            GestureDetector gd = new GestureDetector(ShortsReelActivity.this,
                    new GestureDetector.SimpleOnGestureListener() {
                        @Override
                        public boolean onSingleTapConfirmed(@NonNull MotionEvent e) {
                            if (mPlayer != null) {
                                if (mPlayer.isPlaying()) mPlayer.pause();
                                else mPlayer.play();
                            }
                            return true;
                        }

                        @Override
                        public boolean onDoubleTap(@NonNull MotionEvent e) {
                            int pos = holder.getBindingAdapterPosition();
                            if (pos >= 0 && pos < mVideoIds.size() && !mLikedIds.contains(mVideoIds.get(pos))) {
                                toggleLike(pos, holder.likeIcon, holder.likeLabel);
                            }
                            holder.heartBurst.setScaleX(0.4f);
                            holder.heartBurst.setScaleY(0.4f);
                            holder.heartBurst.setAlpha(1f);
                            holder.heartBurst.animate()
                                    .scaleX(1.25f)
                                    .scaleY(1.25f)
                                    .alpha(0f)
                                    .setDuration(550)
                                    .start();
                            return true;
                        }

                        @Override
                        public boolean onDown(@NonNull MotionEvent e) {
                            return true;
                        }
                    });
            holder.playerView.setOnTouchListener((v, event) -> gd.onTouchEvent(event));

            if (position == mCurrentPos) {
                holder.playerView.setPlayer(mPlayer);
            } else {
                holder.playerView.setPlayer(null);
            }
        }

        @Override
        public int getItemCount() {
            return mVideoIds.size();
        }
    }

    private static class ShortViewHolder extends RecyclerView.ViewHolder {
        final PlayerView playerView;
        final ImageView thumbIv;
        final ProgressBar spinner;
        final TextView heartBurst;
        final ImageView avatarIv;
        final TextView titleTv;
        final TextView chanTv;
        final TextView subBtn;
        final View likeWrap;
        final TextView likeIcon;
        final TextView likeLabel;
        final View commentWrap;
        final TextView commentLabel;
        final View shareWrap;
        final View dlWrap;

        ShortViewHolder(View itemView, PlayerView pv, ImageView ti, ProgressBar sp, TextView hb, ImageView av, TextView t, TextView c,
                        TextView sub, View lw, TextView li, TextView ll, View cw, TextView cl, View sw, View dw) {
            super(itemView);
            playerView = pv;
            thumbIv = ti;
            spinner = sp;
            heartBurst = hb;
            avatarIv = av;
            titleTv = t;
            chanTv = c;
            subBtn = sub;
            likeWrap = lw;
            likeIcon = li;
            likeLabel = ll;
            commentWrap = cw;
            commentLabel = cl;
            shareWrap = sw;
            dlWrap = dw;
        }
    }
}
