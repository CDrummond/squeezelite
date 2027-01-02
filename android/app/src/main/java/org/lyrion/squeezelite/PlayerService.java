/*
 *  Squeezelite Android
 *
 *  (c) Craig Drummond 2025-2026 <craig.p.drummond@gmail.com>
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 *
 */

package org.lyrion.squeezelite;

import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.graphics.Color;
import android.media.AudioManager;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.SystemClock;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.support.v4.media.MediaBrowserCompat;
import android.support.v4.media.MediaDescriptionCompat;
import android.support.v4.media.session.MediaSessionCompat;
import android.view.KeyEvent;

import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.app.ServiceCompat;
import androidx.core.content.ContextCompat;
import androidx.media.MediaBrowserServiceCompat;
import androidx.media.MediaSessionManager;
import androidx.media.session.MediaButtonReceiver;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

public class PlayerService extends MediaBrowserServiceCompat {
    // How long after losing connection to server should we stop player?
    public static final String STATUS_INTENT = PlayerService.class.getCanonicalName()+".STATUS";
    private static final String QUIT_INTENT = PlayerService.class.getCanonicalName() + ".QUIT";
    public static final String RUNNING_KEY = "running";
    // Set by Lyrion when it starts the player because Android Auto connected: the car's pause key can arrive
    // before Android Auto's connection state says connected
    public static final String CAR_CONNECTING_EXTRA = "carConnecting";
    public static final String NOTIFICATION_CHANNEL_ID = "squeezelite_service";
    private static final int MSG_ID = 1;

    private String currentServerAddress = null;
    private NotificationCompat.Builder notificationBuilder;
    private NotificationManagerCompat notificationManager;
    private final Handler handler;
    private PowerManager.WakeLock wakeLock = null;
    private WifiManager.WifiLock wifiLock = null;
    private Library lib = null;
    private static final String MEDIA_ROOT_ID = "root";
    private static final String MEDIA_INFO_ID = "info";
    private int initialConnectionTimeout = 0;
    private int connectionLostTimeout = 0;
    private final ScheduledExecutorService executorService = Executors.newSingleThreadScheduledExecutor();
    private ScheduledFuture<?> terminateOnConnectionLostHandler;
    private String playerName;
    private MediaSessionCompat mediaSession;
    private MediaSessionCompat.Callback mediaSessionCallback;
    private volatile NowPlaying nowPlaying;
    private volatile AudioFocus audioFocus;
    private volatile CarConnection carConnection;
    private final Object stopLock = new Object();
    // A pause key this soon after Android Auto connects is ignored: the car or Android
    // Auto sends one (seen 0.4-15 s after connect, 2026-11-04..06), which paused what a controller had just resumed.
    private static final long CAR_CONNECT_PAUSE_WINDOW_MS = 20000;
    // When Lyrion last started the player for a car connect, 0 if never
    private long carConnectingAt = 0;
    // An output disconnect this close to an Android Auto session end is left to the Android Auto handling
    private static final long CAR_SESSION_END_MARGIN_MS = 10000;
    private BroadcastReceiver noisyReceiver = null;
    private AndroidAutoDisconnectAction disconnectAction = AndroidAutoDisconnectAction.NONE;
    // Android 13+: where media goes, for checkCarSpeaker()
    private MediaRoute mediaRoute = null;
    // A Bluetooth headset's play/pause button sends pause or play depending on whether the phone says audio plays,
    // and after a pause it says so for several seconds more. So a second pause press soon after one, while paused,
    // means play. Only button presses count: a car sending pause after our own pause (Android Auto disconnect)
    // must not start playback.
    private static final long PAUSE_AGAIN_MEANS_PLAY_MS = 10000;
    private long lastPauseKeyTime = 0;
    private boolean started = false;

    // stopService() is not enough, as Android Auto can keep the service bound and so alive
    public static void stop(Context context) {
        if (Utils.isPlayerRunning(context)) {
            context.startService(new Intent(context, PlayerService.class).setAction(QUIT_INTENT));
        }
    }

    public PlayerService() {
        handler = new Handler(Looper.getMainLooper());
    }

    @Override
    public boolean onUnbind(Intent intent) {
        Utils.debug("");
        return super.onUnbind(intent);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        Utils.debug("");
        // The player starts in onStartCommand, so that Android Auto binding to browse does not start it. The
        // session is needed for browsing though: browsers are only connected once its token is set. It is only
        // made active while the player runs. Its token can only be set once, and the player can be started
        // again by the same service.
        mediaSession = new MediaSessionCompat(getApplicationContext(), "Squeezelite");
        setSessionToken(mediaSession.getSessionToken());
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        Utils.debug("");
        stopForegroundService();
        if (mediaSession != null) {
            mediaSession.release();
            mediaSession = null;
        }
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return super.onBind(intent);
    }

    // Android Auto only shows media apps it can browse, so offer it a library that just says where to browse
    @Override
    public BrowserRoot onGetRoot(String clientPackageName, int clientUid, @Nullable Bundle rootHints) {
        return new BrowserRoot(MEDIA_ROOT_ID, null);
    }

    @Override
    public void onLoadChildren(String parentId, Result<List<MediaBrowserCompat.MediaItem>> result) {
        List<MediaBrowserCompat.MediaItem> items = new ArrayList<>();
        if (MEDIA_ROOT_ID.equals(parentId)) {
            MediaDescriptionCompat description = new MediaDescriptionCompat.Builder()
                    .setMediaId(MEDIA_INFO_ID)
                    .setTitle(getString(R.string.android_auto_playback_only))
                    .setSubtitle(getString(R.string.android_auto_browse_hint))
                    .build();
            items.add(new MediaBrowserCompat.MediaItem(description, MediaBrowserCompat.MediaItem.FLAG_BROWSABLE));
        }
        result.sendResult(items);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        Utils.debug("");
        if (intent != null) {
            String action = intent.getAction();
            if (QUIT_INTENT.equals(action)) {
                stopForegroundService();
                return START_NOT_STICKY;
            }
            if (intent.getBooleanExtra(CAR_CONNECTING_EXTRA, false)) {
                Utils.debug("Started for a car connect");
                carConnectingAt = SystemClock.elapsedRealtime();
            }
        }

        if (!started) {
            started = true;
            startForegroundService();
        } else {
            // Every startForegroundService() needs a startForeground(), or Android kills the service
            goForeground();
        }

        SharedPreferences prefs = Prefs.get(this);

        if (!Prefs.hasBeenConfigured(prefs)) {
            Intent actIntent = new Intent(this, MainActivity.class);
            actIntent.putExtra(MainActivity.FROM_PLAYER_SERVICE_EXTRA, true);
            actIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            startActivity(actIntent);
            stopForegroundService();
            return START_NOT_STICKY;
        }

        connectionLostTimeout = Utils.toInt(Prefs.get(this).getString(Prefs.CONNECTION_LOST_TIMEOUT_KEY, Prefs.DEFAULT_CONNECTION_LOST_TIMEOUT), 60);
        initialConnectionTimeout = Utils.toInt(Prefs.get(this).getString(Prefs.INITIAL_CONNECTION_TIMEOUT_KEY, Prefs.DEFAULT_INITIAL_CONNECTION_TIMEOUT), 0);
        if (null!=mediaSession) {
            MediaButtonReceiver.handleIntent(mediaSession, intent);
        }
        super.onStartCommand(intent, flags, startId);
        return START_STICKY;
    }

    private void startForegroundService() {
        Utils.debug("");
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            createNotificationChannel();
        } else {
            notificationBuilder = new NotificationCompat.Builder(this);
            notificationManager = NotificationManagerCompat.from(this);
        }
        createNotification();
        startPlayer();
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private void createNotificationChannel() {
        Utils.debug("");
        notificationManager = NotificationManagerCompat.from(this);
        NotificationChannel chan = new NotificationChannel(NOTIFICATION_CHANNEL_ID, getApplicationContext().getResources().getString(R.string.main_notification), NotificationManager.IMPORTANCE_LOW);
        chan.setLightColor(Color.BLUE);
        chan.setLockscreenVisibility(Notification.VISIBILITY_PRIVATE);
        chan.setShowBadge(false);
        chan.enableLights(false);
        chan.enableVibration(false);
        chan.setSound(null, null);
        notificationManager.createNotificationChannel(chan);
        notificationBuilder = new NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID);
    }

    // Built even without the notification permission: startForeground() must still be called (Android kills a
    // service started with startForegroundService() otherwise, 2026-11-05), and then only the notification isn't
    // shown.
    @SuppressLint("MissingPermission")
    private synchronized Notification updateNotification() {
        Utils.debug("");
        boolean allowed = Utils.notificationAllowed(this, NOTIFICATION_CHANNEL_ID);
        try {
            Intent intent = new Intent(this, MainActivity.class);
            intent.putExtra(MainActivity.FROM_PLAYER_SERVICE_EXTRA, true);
            PendingIntent pendingIntent = PendingIntent.getActivity(this, 0, intent,
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ? PendingIntent.FLAG_MUTABLE : PendingIntent.FLAG_UPDATE_CURRENT);
            SharedPreferences prefs = Prefs.get(this);
            String name = Utils.isEmpty(playerName) ? prefs.getString(Prefs.PLAYER_NAME_KEY, Prefs.DEFAULT_PLAYER_NAME) : playerName;
            Intent quitIntent = new Intent(this, PlayerService.class);
            quitIntent.setAction(QUIT_INTENT);

            String track = null==nowPlaying ? null : nowPlaying.getDescription();
            notificationBuilder
                    .setOngoing(true)
                    .setOnlyAlertOnce(true)
                    .setSmallIcon(R.drawable.ic_mono_icon)
                    .setContentTitle(name + (Utils.isEmpty(currentServerAddress) ? "" : (" (" + currentServerAddress +")")))
                    .setContentText(track)
                    .setCategory(Notification.CATEGORY_SERVICE)
                    .setContentIntent(pendingIntent)
                    .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                    .setVibrate(null)
                    .setSound(null)
                    .setShowWhen(false)
                    .setChannelId(NOTIFICATION_CHANNEL_ID);
            notificationBuilder.clearActions();
            notificationBuilder.addAction(new NotificationCompat.Action(R.drawable.ic_action_quit, getString(R.string.stop_player), PendingIntent.getService(this, 0, quitIntent, PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE)));
            Notification notification = notificationBuilder.build();
            Utils.debug("Build notification.");
            if (allowed) {
                notificationManager.notify(MSG_ID, notification);
            }
            return notification;
        } catch (Exception e) {
            Utils.error("Failed to create control notification", e);
        }
        return null;
    }

    private void createNotification() {
        Utils.debug("");
        Notification notification = updateNotification();
        if (null==notification) {
            return;
        }

        Utils.debug("startForegroundService");
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Utils.debug("startForegroundService");
            startForegroundService(new Intent(this, PlayerService.class));
        } else {
            Utils.debug("startService");
            startService(new Intent(this, PlayerService.class));
        }

        goForeground(notification);
    }

    private void goForeground() {
        if (null==notificationBuilder) {
            return;
        }
        Notification notification = updateNotification();
        if (null!=notification) {
            goForeground(notification);
        }
    }

    private void goForeground(Notification notification) {
        Utils.debug("ServiceCompat.startForeground");
        try {
            ServiceCompat.startForeground(this, MSG_ID, notification, Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ? ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK : 0);
        } catch (Exception e) {
            Utils.error("Failed to start in the foreground", e);
        }
    }

    private void stopForegroundService() {
        Utils.debug("");
        // Something bound to the service (e.g. Android Auto browsing it) keeps it alive after stopSelf(), and
        // then the next start command has to start the player again
        started = false;
        stopForeground(true);
        stopSelf();
        stopPlayer();
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    private void startPlayer() {
        if (null==lib) {
            lib = new Library();
        }
        startTerminateTimer(initialConnectionTimeout);
        playerName = lib.startPlayer(this);
        if (Prefs.get(this).getBoolean(Prefs.USE_WAKE_LOCK_KEY, Prefs.DEFAULT_USE_WAKE_LOCK)) {
            if (null==wakeLock) {
                PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                if (pm != null) {
                    wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Squeezelite:player");
                }
            }
            if (null!=wakeLock && !wakeLock.isHeld()) {
                wakeLock.acquire();
            }
        }
        if (Prefs.get(this).getBoolean(Prefs.USE_WIFI_LOCK_KEY, Prefs.DEFAULT_USE_WIFI_LOCK)) {
            acquireWifiLock();
        }
        sendStatus(true);
        if (!Utils.isEmpty(playerName)) {
            updateNotification();
        }
        SharedPreferences prefs = Prefs.get(this);
        disconnectAction = AndroidAutoDisconnectAction.forSettings(
                prefs.getBoolean(Prefs.AUTOSTART_ANDROID_AUTO_KEY, false),
                prefs.getBoolean(Prefs.PAUSE_ON_ANDROID_AUTO_DISCONNECT_KEY, false));
        boolean useAudioFocus = prefs.getBoolean(Prefs.AUDIO_FOCUS_KEY, Prefs.DEFAULT_AUDIO_FOCUS);
        // Audio focus needs it too, to tell Android Auto starting up from another app taking focus
        if (useAudioFocus || AndroidAutoDisconnectAction.NONE!=disconnectAction) {
            AndroidAutoDisconnectAction action = disconnectAction;
            carConnection = new CarConnection(this, () -> {
                if (AndroidAutoDisconnectAction.STOP==action) {
                    stopForegroundService();
                } else if (AndroidAutoDisconnectAction.PAUSE==action) {
                    // Android has already moved the audio from Android Auto to the speaker by now (it can take a
                    // second to see the session end): stop the output before LMS's pause comes back
                    Library library = lib;
                    if (null!=library && library.isPlaying()) {
                        Utils.debug("Android Auto disconnected while playing, stopping the output at once");
                        library.stopOutput();
                    }
                    pausePlayback();
                }
            });
        }
        if (useAudioFocus) {
            audioFocus = new AudioFocus(this, lib, carConnection);
        }
        // After AudioFocus has set its session start callback
        if (null!=carConnection) {
            carConnection.start();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                mediaRoute = new MediaRoute(this, this::checkCarSpeaker);
            }
        }
        if (Prefs.get(this).getBoolean(Prefs.PAUSE_ON_OUTPUT_DISCONNECT_KEY, Prefs.DEFAULT_PAUSE_ON_OUTPUT_DISCONNECT)) {
            registerNoisyReceiver();
        }

        if (mediaSessionCallback==null) {
            mediaSessionCallback=new MediaSessionCompat.Callback() {
                @Override
                public void onPlay() {
                    Utils.debug("");
                    if (null!=lib) {
                        lib.play();
                    }
                }

                @Override
                public void onPause() {
                    Utils.debug("");
                    pausePlayback();
                }

                @Override
                public void onStop() {
                    Utils.debug("");
                    cancelPendingResume();
                    if (null!=lib) {
                        lib.stopPlayback();
                    }
                }

                @Override
                public void onSkipToNext() {
                    if (null!=lib) {
                        lib.next();
                    }                }

                @Override
                public void onSkipToPrevious() {
                    if (null!=lib) {
                        lib.prev();
                    }
                }

                @Override
                public void onSeekTo(long pos) {
                    if (null!=lib) {
                        lib.seekTo(pos);
                    }
                }

                // Act on ACTION_DOWN, and consume it, so that the event does not also reach the
                // transport callbacks above. ACTION_UP falls through to super, which ignores it.
                @Override
                public boolean onMediaButtonEvent(Intent mediaButtonEvent) {
                    KeyEvent event = mediaButtonEvent.getParcelableExtra(Intent.EXTRA_KEY_EVENT);
                    if (null!=lib && null!=event && KeyEvent.ACTION_DOWN==event.getAction()) {
                        Utils.debug("KeyCode:" + event.getKeyCode() + ", from " + caller());
                        switch (event.getKeyCode()) {
                            case KeyEvent.KEYCODE_MEDIA_PLAY:
                                lastPauseKeyTime = 0;
                                lib.play();
                                return true;
                            case KeyEvent.KEYCODE_MEDIA_PAUSE: {
                                if (carStartingUp()) {
                                    Utils.debug("Ignoring pause on car connect");
                                    return true;
                                }
                                long now = SystemClock.elapsedRealtime();
                                if (!lib.isPlaying() && lastPauseKeyTime>0 && now-lastPauseKeyTime<PAUSE_AGAIN_MEANS_PLAY_MS) {
                                    Utils.debug("Pause again while paused, so play");
                                    lastPauseKeyTime = 0;
                                    lib.play();
                                } else {
                                    lastPauseKeyTime = now;
                                    pausePlayback();
                                }
                                return true;
                            }
                            case KeyEvent.KEYCODE_MEDIA_STOP:
                                cancelPendingResume();
                                lib.stopPlayback();
                                return true;
                            // These do not say which of the two is wanted, so toggle
                            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                            case KeyEvent.KEYCODE_HEADSETHOOK:
                                cancelPendingResume();
                                lib.playPause();
                                return true;
                            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
                                lib.prev();
                                return true;
                            case KeyEvent.KEYCODE_MEDIA_NEXT:
                                lib.next();
                                return true;
                            default:
                                break;
                        }
                    }
                    return super.onMediaButtonEvent(mediaButtonEvent);
                }
            };
        }
        mediaSession.setFlags(MediaSessionCompat.FLAG_HANDLES_MEDIA_BUTTONS | MediaSessionCompat.FLAG_HANDLES_TRANSPORT_CONTROLS);
        mediaSession.setCallback(mediaSessionCallback);
        if (Prefs.get(this).getBoolean(Prefs.SEND_TRACK_DETAILS_KEY, Prefs.DEFAULT_SEND_TRACK_DETAILS)) {
            // Only activate the session when there is something to publish - Android will not
            // relay its contents to connected devices otherwise
            mediaSession.setActive(true);
            nowPlaying = new NowPlaying(this, lib, mediaSession);
            nowPlaying.update();
        }
    }

    // Which app sent the current media session command, for the log
    private String caller() {
        try {
            MediaSessionManager.RemoteUserInfo info = null==mediaSession ? null : mediaSession.getCurrentControllerInfo();
            return null==info ? "?" : (info.getPackageName() + " (uid " + info.getUid() + ")");
        } catch (Exception e) {
            return "?";
        }
    }

    // Android Auto has just connected (or is connecting)
    private boolean carStartingUp() {
        CarConnection connection = carConnection;
        if (carConnectingAt > 0 && SystemClock.elapsedRealtime() - carConnectingAt < CAR_CONNECT_PAUSE_WINDOW_MS) {
            return true;
        }
        if (null==connection) {
            return false;
        }
        long since = connection.connectedSince();
        if (since > 0) {
            return SystemClock.elapsedRealtime() - since < CAR_CONNECT_PAUSE_WINDOW_MS;
        }
        // Not seen yet: the key can arrive before the connection state change
        return CarConnection.state(this) > CarConnection.NOT_CONNECTED;
    }

    // Bluetooth audio or headphones disconnected: Android is about to play through the speaker
    private void registerNoisyReceiver() {
        if (null!=noisyReceiver) {
            return;
        }
        noisyReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (!AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(intent.getAction()) || null==lib || !lib.isPlaying()) {
                    return;
                }
                CarConnection connection = carConnection;
                if ((null!=connection && connection.activeOrEndedWithin(CAR_SESSION_END_MARGIN_MS)) ||
                        CarConnection.state(context) > CarConnection.NOT_CONNECTED) {
                    Utils.debug("Audio output disconnected, left to the Android Auto handling");
                    return;
                }
                Utils.info("Audio output disconnected, pausing");
                // Android switches to the speaker about a second after this; LMS's pause may take longer to arrive
                lib.stopOutput();
                pausePlayback();
            }
        };
        try {
            ContextCompat.registerReceiver(this, noisyReceiver, new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                    ContextCompat.RECEIVER_NOT_EXPORTED);
        } catch (Exception e) {
            Utils.error("Failed to watch for audio output disconnects", e);
            noisyReceiver = null;
        }
    }

    private void unregisterNoisyReceiver() {
        if (null!=noisyReceiver) {
            try {
                unregisterReceiver(noisyReceiver);
            } catch (Exception e) {
                Utils.error("Failed to stop watching for audio output disconnects", e);
            }
            noisyReceiver = null;
        }
    }

    // During an Android Auto session media should go to the car: Android Auto captures it for as long as the session
    // runs. If it would go to the phone's speaker while a session runs and this player plays (e.g. the car was
    // switched off right after a short start while a controller resumed playback), stop the output and pause.
    // Not with the disconnect action set to none, where playback is meant to go on on the phone.
    private void checkCarSpeaker() {
        Library library = lib;
        CarConnection connection = carConnection;
        MediaRoute route = mediaRoute;
        if (null==library || !library.isPlaying() || null==connection || 0==connection.connectedSince() ||
                null==route || AndroidAutoDisconnectAction.NONE==disconnectAction || !route.goesToSpeaker()) {
            return;
        }
        Utils.info("Android Auto is connected but media would play on the phone's speaker: pausing");
        library.stopOutput();
        pausePlayback();
    }

    private void pausePlayback() {
        cancelPendingResume();
        if (null!=lib) {
            lib.pause();
        }
    }

    private void cancelPendingResume() {
        if (null!=audioFocus) {
            audioFocus.cancelPendingResume();
        }
    }

    // The connection-lost timer stops the service on its executor thread, and onDestroy() then stops it again on
    // the main thread: without the lock both released the same objects at once ("Receiver not registered").
    // Not the service's own lock, which updateNotification() takes from the player thread stopPlayer() waits for.
    private void stopPlayer() {
        synchronized (stopLock) {
            if (null==lib) {
                return;
            }
            if (null!=wakeLock) {
                try {
                    if (wakeLock.isHeld()) {
                        wakeLock.release();
                    }
                } catch (Exception ignored) {
                }
                wakeLock = null;
            }
            releaseWifiLock();
            sendStatus(false);
            stopTerminateTimer();
            if (null!=nowPlaying) {
                nowPlaying.release();
                nowPlaying = null;
            }
            if (null!=audioFocus) {
                audioFocus.release();
                audioFocus = null;
            }
            if (null!=mediaRoute) {
                mediaRoute.release();
                mediaRoute = null;
            }
            if (null!=carConnection) {
                carConnection.release();
                carConnection = null;
            }
            unregisterNoisyReceiver();
            lib.stopPlayer(this);
            // A new start gets a new one, as its state (e.g. the initial power on) is per start
            lib = null;
            if (mediaSession != null) {
                mediaSession.setActive(false);
            }
        }
    }

    public void playbackStateChanged(boolean playing) {
        Utils.debug("playing:"+playing);
        handler.post(() -> {
            CarConnection connection = carConnection;
            if (null!=connection) {
                connection.playbackStateChanged(playing);
            }
            AudioFocus focus = audioFocus;
            if (null!=focus) {
                // An exception here would kill the main thread, and every later update with it
                try {
                    if (playing) {
                        focus.request();
                    } else {
                        focus.abandon();
                    }
                } catch (Exception e) {
                    Utils.error("Failed to handle audio focus", e);
                }
            }
            if (playing) {
                checkCarSpeaker();
            }
            NowPlaying np = nowPlaying;
            if (null!=np) {
                np.update();
            }
        });
    }

    public void trackChanged() {
        updateNotification();
    }

    private void acquireWifiLock() {
        try {
            if (wifiLock == null) {
                WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                if (wm != null) {
                    int mode = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                            ? WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                            : WifiManager.WIFI_MODE_FULL_HIGH_PERF;
                    wifiLock = wm.createWifiLock(mode, "Squeezelite:wifi");
                    wifiLock.setReferenceCounted(false);
                }
            }
            if (wifiLock != null && !wifiLock.isHeld()) {
                wifiLock.acquire();
                Utils.debug("WifiLock acquired");
            }
        } catch (Exception e) {
            Utils.warn("Failed to acquire WifiLock", e);
        }
    }

    private void releaseWifiLock() {
        if (wifiLock != null) {
            try {
                if (wifiLock.isHeld()) {
                    wifiLock.release();
                }
            } catch (Exception ignored) {
            }
            wifiLock = null;
        }
    }

    private void sendStatus(boolean running) {
        Intent intent = new Intent(STATUS_INTENT);
        intent.putExtra(RUNNING_KEY, running);
        sendBroadcast(intent);
    }

    public void poweredOff() {
        Utils.debug("");
        if (Prefs.get(this).getBoolean(Prefs.STOP_ON_POWER_OFF_KEY, Prefs.DEFAULT_STOP_ON_POWER_OFF)) {
            handler.post(this::stopForegroundService);
        }
    }

    public void connectionStateChanged(String ip) {
        boolean changed = (null==currentServerAddress && null!=ip) || (null!=currentServerAddress && null==ip) || (null!=currentServerAddress && !currentServerAddress.equals(ip));
        currentServerAddress = ip;
        if (changed) {
            handler.post(this::updateNotification);
        }
        if (Utils.isEmpty(ip)) {
            startTerminateTimer(connectionLostTimeout);
        } else {
            stopTerminateTimer();
            // Now that we know where the server is, read what it is playing
            NowPlaying np = nowPlaying;
            if (null!=np) {
                handler.post(np::update);
            }
        }
    }

    private void startTerminateTimer(int timeout) {
        Utils.debug("");
        stopTerminateTimer();
        if (timeout>0) {
            terminateOnConnectionLostHandler = executorService.schedule(this::stopForegroundService, timeout, TimeUnit.SECONDS);
        }
    }

    private void stopTerminateTimer() {
        Utils.debug("");
        if (null!= terminateOnConnectionLostHandler) {
            terminateOnConnectionLostHandler.cancel(false);
            terminateOnConnectionLostHandler = null;
        }
    }
}
