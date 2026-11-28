package com.montanamusic.app;

import android.content.Intent;
import android.content.ComponentName;
import android.net.Uri;
import android.util.Log;

import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.Player;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.datasource.cache.CacheDataSource;
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor;
import androidx.media3.datasource.cache.SimpleCache;
import androidx.media3.database.StandaloneDatabaseProvider;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.session.MediaSession;
import androidx.media3.session.MediaSessionService;

import java.io.File;

public final class PlaybackService extends MediaSessionService {
    private static final long MAX_CACHE_BYTES = 256L * 1024L * 1024L;
    private static final String TAG = "MontanaPlayback";
    private MediaSession mediaSession;
    private SimpleCache mediaCache;

    @Override
    public void onCreate() {
        super.onCreate();

        File cacheDirectory = new File(getCacheDir(), "montana_audio_cache");
        mediaCache = new SimpleCache(
            cacheDirectory,
            new LeastRecentlyUsedCacheEvictor(MAX_CACHE_BYTES),
            new StandaloneDatabaseProvider(this)
        );

        DefaultHttpDataSource.Factory httpFactory = new DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(20000)
            .setReadTimeoutMs(60000);
        DefaultDataSource.Factory upstreamFactory = new DefaultDataSource.Factory(this, httpFactory);

        CacheDataSource.Factory cacheDataSourceFactory = new CacheDataSource.Factory()
            .setCache(mediaCache)
            .setUpstreamDataSourceFactory(upstreamFactory)
            // Supabase signed URLs change their token; use the stable object path as cache key.
            .setCacheKeyFactory(dataSpec -> dataSpec.uri.getPath())
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR);

        ExoPlayer player = new ExoPlayer.Builder(this)
            .setMediaSourceFactory(new DefaultMediaSourceFactory(this).setDataSourceFactory(cacheDataSourceFactory))
            .build();
        player.setAudioAttributes(
            new AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                .build(),
            true
        );
        player.setWakeMode(C.WAKE_MODE_LOCAL);
        mediaSession = new MediaSession.Builder(this, player).build();
    }

    @Override
    public MediaSession onGetSession(MediaSession.ControllerInfo controllerInfo) {
        return mediaSession;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        Player player = mediaSession == null ? null : mediaSession.getPlayer();
        if (player == null || !player.getPlayWhenReady() || player.getMediaItemCount() == 0) {
            stopSelf();
        }
    }

    @Override
    public void onDestroy() {
        if (mediaSession != null) {
            mediaSession.getPlayer().release();
            mediaSession.release();
            mediaSession = null;
        }
        if (mediaCache != null) {
            try {
                mediaCache.release();
            } catch (Exception error) {
                Log.w(TAG, "No se pudo cerrar la caché de audio.", error);
            }
            mediaCache = null;
        }
        super.onDestroy();
    }
}
