/*
 *  Squeezelite Android
 *
 *  (c) Vincent Verdeil 2026 <werdeil@hotmail.com>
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

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

/**
 * Holds audio focus whilst playing, as Android Auto only routes the media of the focus holder to
 * the car. Android Auto also takes focus for itself as a session starts, which is reclaimed.
 */
public class AudioFocus {
    private static final long RECLAIM_DELAY = 1500;
    private static final long RECLAIM_RETRY_DELAY = 500;
    private static final long RECLAIM_TIMEOUT = 10000;
    // A loss later than this into a car session is another app. Android Auto takes focus as the session
    // starts (seen: at once, and again 9s later); a podcast app started after this pauses the player.
    private static final long STARTUP_WINDOW = 15000;
    // A focus loss this soon after a session ended still counts as Android Auto's
    private static final long CAR_SESSION_END_MARGIN = 10000;

    private final Context context;
    private final AudioManager audioManager;
    private final Library lib;
    private final CarConnection carConnection;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private AudioFocusRequest request = null;
    private boolean haveFocus = false;
    private boolean pausedByLoss = false;
    private boolean suppressAutoResume = false;
    private long reclaimDeadline = 0;

    private final AudioManager.OnAudioFocusChangeListener listener = this::onFocusChange;
    private final Runnable reclaimTask = this::reclaim;

    public AudioFocus(Context context, Library lib, CarConnection carConnection) {
        this.context = context.getApplicationContext();
        this.audioManager = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        this.lib = lib;
        this.carConnection = carConnection;
        if (null!=carConnection) {
            carConnection.setOnSessionStarted(this::onCarConnectionStarted);
        }
    }

    private void onFocusChange(int focusChange) {
        Utils.debug("focusChange:" + focusChange);
        switch (focusChange) {
            case AudioManager.AUDIOFOCUS_GAIN:
                handler.removeCallbacks(callCheck);
                haveFocus = true;
                handler.removeCallbacks(reclaimTask);
                reclaimDeadline = 0;
                if (pausedByLoss && !suppressAutoResume) {
                    pausedByLoss = false;
                    lib.play();
                }
                break;
            case AudioManager.AUDIOFOCUS_LOSS:
                haveFocus = false;
                // Only resumed later if it was playing: 'pause 0' on a stopped player starts its playlist from the top
                boolean wasPlaying = lib.isPlaying();
                if (wasPlaying && inOrJustAfterCarSession()) {
                    // Android Auto takes focus as it disconnects, and Android moves the audio to the speaker a few
                    // hundred ms later, before LMS's pause (and its fade) is done: stop the output now
                    Utils.debug("Focus lost during an Android Auto session, stopping the output at once");
                    lib.stopOutput();
                }
                lib.pause();
                handler.removeCallbacks(reclaimTask);
                pausedByLoss = wasPlaying && !suppressAutoResume && mayBeCarStarting();
                if (pausedByLoss) {
                    scheduleReclaim(RECLAIM_DELAY);
                } else {
                    Utils.debug("Another player has taken over");
                }
                break;
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT:
                // e.g. phone call, or navigation prompt. Only resumed afterwards if it was playing: 'pause 0' on a
                // stopped player starts its playlist from the top. Not after a call: whether to resume then is the
                // controller's setting (Lyrion's "after a call"), and resuming here ignored it.
                if (lib.isPlaying()) {
                    boolean call = inCall();
                    pausedByLoss = !suppressAutoResume && !call;
                    Utils.debug("Transient loss, audio mode " + audioManager.getMode() + (call ? ": a call, not resuming after it" : ""));
                    lib.pause();
                    if (pausedByLoss) {
                        // Telecom requests focus and sets the call mode at about the same time (an outgoing call),
                        // so the mode can still be normal when the loss arrives: look again shortly after.
                        for (long delay : CALL_CHECK_DELAYS) {
                            handler.postDelayed(callCheck, delay);
                        }
                    }
                }
                break;
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK:
                // Android (8+) lowers our volume itself
                break;
            default:
                break;
        }
    }

    private static final long[] CALL_CHECK_DELAYS = {500, 1500, 3000};
    private final Runnable callCheck = this::checkCall;

    private void checkCall() {
        if (pausedByLoss && inCall()) {
            pausedByLoss = false;
            Utils.debug("Paused for a call (audio mode " + audioManager.getMode() + "), not resuming after it");
        }
    }

    private boolean inCall() {
        int mode = audioManager.getMode();
        return AudioManager.MODE_RINGTONE==mode || AudioManager.MODE_IN_CALL==mode ||
                AudioManager.MODE_IN_COMMUNICATION==mode ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && AudioManager.MODE_CALL_SCREENING==mode);
    }

    private boolean inOrJustAfterCarSession() {
        return null!=carConnection && carConnection.activeOrEndedWithin(CAR_SESSION_END_MARGIN);
    }

    private boolean mayBeCarStarting() {
        if (null==carConnection) {
            return true;
        }
        long since = carConnection.connectedSince();
        // 0 is a session not seen yet, i.e. only now starting
        return 0==since || (SystemClock.elapsedRealtime()-since)<STARTUP_WINDOW;
    }

    private void onCarConnectionStarted() {
        if (pausedByLoss) {
            scheduleReclaim(RECLAIM_DELAY);
        }
    }

    private void scheduleReclaim(long delay) {
        if (0==reclaimDeadline) {
            reclaimDeadline = SystemClock.elapsedRealtime()+RECLAIM_TIMEOUT;
        }
        handler.removeCallbacks(reclaimTask);
        handler.postDelayed(reclaimTask, delay);
    }

    private void reclaim() {
        if (!pausedByLoss) {
            return;
        }
        long version = null==carConnection ? 0 : carConnection.queryVersion();
        new Thread(() -> {
            int state = CarConnection.state(context);
            handler.post(() -> onCarConnectionState(state, version));
        }).start();
    }

    private void onCarConnectionState(int state, long version) {
        if (!pausedByLoss) {
            return;
        }
        if (state<=CarConnection.NOT_CONNECTED || (null!=carConnection && version!=carConnection.queryVersion())) {
            long now = SystemClock.elapsedRealtime();
            if (now<reclaimDeadline) {
                handler.postDelayed(reclaimTask, Math.min(RECLAIM_RETRY_DELAY, reclaimDeadline-now));
                return;
            }
            pausedByLoss = false;
            reclaimDeadline = 0;
            Utils.debug("Focus lost to another app");
            return;
        }
        pausedByLoss = false;
        reclaimDeadline = 0;
        if (null!=carConnection) {
            carConnection.markConnected();
        }
        Utils.debug("Focus lost as car connected (" + state + ") - reclaim");
        acquire();
        if (haveFocus) {
            lib.play();
        }
    }

    public void request() {
        pausedByLoss = false;
        suppressAutoResume = false;
        reclaimDeadline = 0;
        handler.removeCallbacks(reclaimTask);
        acquire();
    }

    public void cancelPendingResume() {
        pausedByLoss = false;
        suppressAutoResume = true;
        reclaimDeadline = 0;
        handler.removeCallbacks(reclaimTask);
    }

    private void acquire() {
        if (haveFocus || null==audioManager) {
            return;
        }
        int result;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (null==request) {
                request = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                        .setAudioAttributes(new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                                .build())
                        .setAcceptsDelayedFocusGain(false)
                        .setWillPauseWhenDucked(false)
                        .setOnAudioFocusChangeListener(listener, handler)
                        .build();
            }
            result = audioManager.requestAudioFocus(request);
        } else {
            result = audioManager.requestAudioFocus(listener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
        }
        haveFocus = AudioManager.AUDIOFOCUS_REQUEST_GRANTED==result;
        if (haveFocus) {
            Utils.debug("Audio focus granted");
        } else {
            Utils.warn("Audio focus request failed:" + result);
        }
    }

    public void abandon() {
        if (pausedByLoss) {
            // Our own pause, on losing focus - keep the request so focus can be regained
            return;
        }
        releaseFocus();
    }

    public void release() {
        pausedByLoss = false;
        reclaimDeadline = 0;
        handler.removeCallbacks(reclaimTask);
        releaseFocus();
    }

    private void releaseFocus() {
        if (!haveFocus || null==audioManager) {
            return;
        }
        haveFocus = false;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (null!=request) {
                audioManager.abandonAudioFocusRequest(request);
            }
        } else {
            audioManager.abandonAudioFocus(listener);
        }
        Utils.debug("Audio focus abandoned");
    }
}
