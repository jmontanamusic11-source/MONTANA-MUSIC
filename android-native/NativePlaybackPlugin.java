package com.montanamusic.app;

import android.content.ComponentName;
import android.net.Uri;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;

import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.Player;
import androidx.media3.session.MediaController;
import androidx.media3.session.SessionToken;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.google.common.util.concurrent.ListenableFuture;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

@CapacitorPlugin(name = "NativePlayback")
public final class NativePlaybackPlugin extends Plugin {
    private MediaController controller;
    private ListenableFuture<MediaController> controllerFuture;

    private void withController(PluginCall call, ControllerAction action) {
        if (controller != null) {
            runAction(call, controller, action);
            return;
        }
        if (controllerFuture == null) {
            SessionToken token = new SessionToken(
                getContext(),
                new ComponentName(getContext(), PlaybackService.class)
            );
            controllerFuture = new MediaController.Builder(getContext(), token).buildAsync();
        }
        controllerFuture.addListener(() -> {
            try {
                controller = controllerFuture.get();
                controller.addListener(new Player.Listener() {
                    @Override
                    public void onIsPlayingChanged(boolean isPlaying) {
                        emitState();
                    }

                    @Override
                    public void onMediaItemTransition(MediaItem item, int reason) {
                        emitState();
                    }

                    @Override
                    public void onPlaybackStateChanged(int state) {
                        emitState();
                    }
                });
                runAction(call, controller, action);
            } catch (Exception e) {
                if (e instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                call.reject("No se pudo conectar con el servicio de reproducción.", e);
            }
        }, getContext().getMainExecutor());
    }

    private void runAction(PluginCall call, MediaController player, ControllerAction action) {
        try {
            action.run(player);
        } catch (Exception e) {
            call.reject("Ocurrió un error al controlar el reproductor nativo.", e);
        }
    }

    private JSObject stateObject() {
        JSObject state = new JSObject();
        if (controller == null) return state;
        MediaItem item = controller.getCurrentMediaItem();
        state.put("mediaId", item == null ? "" : item.mediaId);
        state.put("isPlaying", controller.isPlaying());
        state.put("position", controller.getCurrentPosition());
        state.put("duration", controller.getDuration());
        state.put("playbackState", controller.getPlaybackState());
        return state;
    }

    private void emitState() {
        if (controller != null) notifyListeners("playbackState", stateObject());
    }

    @PluginMethod
    public void playQueue(PluginCall call) {
        JSArray tracks = call.getArray("tracks");
        int startIndex = call.getInt("startIndex", 0);
        if (tracks == null || tracks.length() == 0) {
            call.reject("La lista de reproducción está vacía.");
            return;
        }
        List<MediaItem> items = new ArrayList<>();
        try {
            for (int i = 0; i < tracks.length(); i++) {
                JSONObject track = tracks.getJSONObject(i);
                String url = track.optString("url", "");
                if (url.isEmpty()) continue;
                String title = track.optString("title", "MONTANA MUSIC");
                String artist = track.optString("artist", "Artista independiente");
                String mediaId = track.optString("mediaId", String.valueOf(i));
                String artwork = track.optString("artwork", "");
                MediaMetadata.Builder metadata = new MediaMetadata.Builder()
                    .setTitle(title)
                    .setArtist(artist);
                if (!artwork.isEmpty()) metadata.setArtworkUri(Uri.parse(artwork));
                items.add(new MediaItem.Builder()
                    .setMediaId(mediaId)
                    .setUri(Uri.parse(url))
                    .setMediaMetadata(metadata.build())
                    .build());
            }
        } catch (Exception e) {
            call.reject("No se pudo preparar la lista de canciones.", e);
            return;
        }
        if (items.isEmpty()) {
            call.reject("No hay canciones con una dirección de audio válida.");
            return;
        }
        final int safeIndex = Math.max(0, Math.min(startIndex, items.size() - 1));
        withController(call, player -> {
            player.setMediaItems(items, safeIndex, 0L);
            player.prepare();
            player.play();
            call.resolve();
            emitState();
        });
    }

    private String offlineFileName(String mediaId, String extension) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(mediaId.getBytes("UTF-8"));
        StringBuilder hex = new StringBuilder();
        for (byte b : digest) hex.append(String.format("%02x", b));
        return hex.toString() + extension;
    }

    @PluginMethod
    public void downloadTrack(PluginCall call) {
        String source = call.getString("url", "");
        String mediaId = call.getString("mediaId", "");
        if (source.isEmpty() || mediaId.isEmpty()) {
            call.reject("Falta la dirección o el identificador de la canción.");
            return;
        }
        new Thread(() -> {
            HttpURLConnection connection = null;
            File temporary = null;
            try {
                Uri sourceUri = Uri.parse(source);
                String segment = sourceUri.getLastPathSegment();
                String extension = ".mp3";
                if (segment != null && segment.matches("(?i).+\\.(mp3|m4a|aac|ogg|opus|wav|flac)")) {
                    extension = segment.substring(segment.lastIndexOf('.')).toLowerCase();
                }
                File directory = new File(getContext().getFilesDir(), "offline_music");
                if (!directory.exists() && !directory.mkdirs()) throw new Exception("No se pudo crear la carpeta de descargas.");
                String name = offlineFileName(mediaId, extension);
                File destination = new File(directory, name);
                temporary = new File(directory, name + ".part");
                connection = (HttpURLConnection) new URL(source).openConnection();
                connection.setConnectTimeout(20000);
                connection.setReadTimeout(60000);
                connection.setInstanceFollowRedirects(true);
                connection.connect();
                int response = connection.getResponseCode();
                if (response < 200 || response >= 300) throw new Exception("El servidor no permitió descargar la canción (HTTP " + response + ").");
                try (InputStream input = connection.getInputStream();
                     FileOutputStream output = new FileOutputStream(temporary)) {
                    byte[] buffer = new byte[64 * 1024];
                    int count;
                    while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
                    output.getFD().sync();
                }
                if (!temporary.renameTo(destination)) throw new Exception("No se pudo guardar el archivo descargado.");
                JSObject result = new JSObject();
                result.put("mediaId", mediaId);
                result.put("uri", Uri.fromFile(destination).toString());
                result.put("size", destination.length());
                call.resolve(result);
            } catch (Exception e) {
                if (temporary != null && temporary.exists()) temporary.delete();
                call.reject("No se pudo descargar la canción: " + e.getMessage(), e);
            } finally {
                if (connection != null) connection.disconnect();
            }
        }, "MontanaMusicDownload").start();
    }

    @PluginMethod
    public void deleteDownload(PluginCall call) {
        String mediaId = call.getString("mediaId", "");
        if (mediaId.isEmpty()) {
            call.reject("Falta el identificador de la canción.");
            return;
        }
        try {
            File directory = new File(getContext().getFilesDir(), "offline_music");
            boolean deleted = false;
            if (directory.exists()) {
                File[] files = directory.listFiles();
                if (files != null) {
                    for (File file : files) {
                        if (file.getName().endsWith(".part")) continue;
                        String name = file.getName();
                        int dot = name.lastIndexOf('.');
                        String extension = dot >= 0 ? name.substring(dot) : ".mp3";
                        if (name.equals(offlineFileName(mediaId, extension))) deleted = file.delete() || deleted;
                    }
                }
            }
            JSObject result = new JSObject();
            result.put("deleted", deleted);
            call.resolve(result);
        } catch (Exception e) {
            call.reject("No se pudo eliminar la descarga.", e);
        }
    }

    @PluginMethod
    public void pause(PluginCall call) {
        withController(call, player -> { player.pause(); call.resolve(); emitState(); });
    }

    @PluginMethod
    public void resume(PluginCall call) {
        withController(call, player -> { player.play(); call.resolve(); emitState(); });
    }

    @PluginMethod
    public void next(PluginCall call) {
        withController(call, player -> {
            if (player.hasNextMediaItem()) player.seekToNextMediaItem();
            call.resolve();
            emitState();
        });
    }

    @PluginMethod
    public void previous(PluginCall call) {
        withController(call, player -> {
            if (player.hasPreviousMediaItem()) player.seekToPreviousMediaItem();
            else player.seekTo(0L);
            call.resolve();
            emitState();
        });
    }

    @PluginMethod
    public void seekTo(PluginCall call) {
        long position = call.getLong("position", 0L);
        withController(call, player -> { player.seekTo(Math.max(0L, position)); call.resolve(); });
    }

    @PluginMethod
    public void getState(PluginCall call) {
        withController(call, player -> call.resolve(stateObject()));
    }

    @Override
    protected void handleOnDestroy() {
        if (controllerFuture != null) {
            MediaController.releaseFuture(controllerFuture);
            controllerFuture = null;
        }
        controller = null;
    }

    private interface ControllerAction {
        void run(MediaController controller);
    }
}
