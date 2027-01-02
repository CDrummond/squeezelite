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

import android.content.Context;
import android.content.SharedPreferences;
import android.provider.Settings;

import androidx.preference.PreferenceManager;

import java.util.LinkedList;
import java.util.List;
import java.util.Random;

public class Prefs {
    public static final String INITIAL_KEY = "initial";
    public static final String SERVER_KEY = "server";
    public static final String PLAYER_NAME_KEY = "player_name";
    public static final String PLAYER_MAC_KEY = "mac";
    public static final String START_SERVICE_KEY = "start_service";
    public static final String USE_WAKE_LOCK_KEY = "use_wake_lock";
    public static final String USE_WIFI_LOCK_KEY = "use_wifi_lock";
    public static final String VOLUME_CONTROL_KEY = "volume_control";
    public static final String CONNECTION_LOST_TIMEOUT_KEY = "connection_lost_timeout";
    public static final String INITIAL_CONNECTION_TIMEOUT_KEY = "initial_connection_timeout";
    public static final String VOLUME_KEY = "volume";
    public static final String RESTORE_VOLUME_KEY = "restore_volume";
    public static final String MAX_BITRATE_KEY = "max_bitrate";
    public static final String MAX_BITRATE_WHEN_KEY = "max_bitrate_when";
    public static final String STREAM_BUFFER_KEY = "stream_buffer";
    public static final String LOOKAHEAD_MAX_KEY = "lookahead_max";
    // stream_buffer value: buffer the current and the next song in full, growing up to lookahead_max MB per song
    public static final String STREAM_BUFFER_DYNAMIC = "-1";
    public static final String USE_OPENSLES_KEY = "use_opensles";
    public static final String START_ON_BOOT_KEY = "start_on_boot";
    public static final String START_ON_BOOT_DELAY_KEY = "start_on_boot_delay";
    public static final String STOP_ON_POWER_OFF_KEY = "stop_on_power_off";
    public static final String AUTOSTART_BT_KEY = "autostart_bt";
    public static final String AUTOSTOP_BT_KEY = "autostop_bt";
    public static final String PAUSE_ON_OUTPUT_DISCONNECT_KEY = "pause_on_output_disconnect";
    public static final boolean DEFAULT_PAUSE_ON_OUTPUT_DISCONNECT = true;
    public static final String AUTOSTART_ANDROID_AUTO_KEY = "autostart_android_auto";
    public static final String PAUSE_ON_ANDROID_AUTO_DISCONNECT_KEY = "pause_on_android_auto_disconnect";
    public static final String BT_MAC_ADDRESSES_KEY = "bt_mac_addresses";
    public static final String USE_BT_ID_KEY = "use_bt_id";
    public static final String SEND_TRACK_DETAILS_KEY = "send_track_details";
    public static final String AUDIO_FOCUS_KEY = "audio_focus";
    public static int MAX_BITRATE_ALWAYS = 0;
    public static int MAX_BITRATE_WHEN_CELLULAR = 1;
    public static int MAX_BITRATE_WHEN_METERED = 2;
    public static int MAX_BITRATE_WHEN_EITHER = 3;
    public static final String VOLUME_CONTROL_SEPARATE = "separate";
    public static final String VOLUME_CONTROL_DEVICE = "device";
    public static final String VOLUME_CONTROL_SYNCHRONIZED = "synchronized";
    public static final String DEFAULT_PLAYER_NAME = "Squeezelite";
    public static final String DEFAULT_PLAYER_MAC = "01:02:03:04:05:06";
    public static final String DEFAULT_CONNECTION_LOST_TIMEOUT = "60";
    public static final String DEFAULT_INITIAL_CONNECTION_TIMEOUT = "0";
    public static boolean DEFAULT_START_SERVICE = false;
    public static boolean DEFAULT_USE_WAKE_LOCK = false;
    public static boolean DEFAULT_USE_WIFI_LOCK = false;
    public static String DEFAULT_VOLUME_CONTROL = VOLUME_CONTROL_SYNCHRONIZED;
    public static boolean DEFAULT_RESTORE_VOLUME = true;
    public static String DEFAULT_MAX_BITRATE = "-1";
    public static String DEFAULT_MAX_BITRATE_WHEN = String.valueOf(MAX_BITRATE_WHEN_EITHER);
    public static String DEFAULT_STREAM_BUFFER = "0";
    public static String DEFAULT_LOOKAHEAD_MAX = "256";
    public static boolean DEFAULT_USE_OPENSLES = false;
    public static boolean DEFAULT_START_ON_BOOT = false;
    public static String DEFAULT_START_ON_BOOT_DELAY = "0";
    public static boolean DEFAULT_STOP_ON_POWER_OFF = true;
    public static boolean DEFAULT_SEND_TRACK_DETAILS = true;
    public static boolean DEFAULT_AUDIO_FOCUS = true;

    static public SharedPreferences get(Context context) {
        SharedPreferences sharedPreferences = PreferenceManager.getDefaultSharedPreferences(context);
        SharedPreferences.Editor editor = null;

        if (!sharedPreferences.contains(PLAYER_MAC_KEY)) {
            List<String> parts = new LinkedList<>();
            Random rand = new Random();
            parts.add("cd");
            parts.add("ef");
            while (parts.size()<6) {
                parts.add(String.format("%02x", rand.nextInt(255)));
            }
            String newMac = String.join(":", parts).toLowerCase();
            editor = sharedPreferences.edit();
            editor.putString(PLAYER_MAC_KEY, newMac);
        }
        if (!sharedPreferences.contains(PLAYER_NAME_KEY)) {
            if (null==editor) {
                editor = sharedPreferences.edit();
            }
            editor.putString(PLAYER_NAME_KEY, Settings.Global.getString(context.getContentResolver(), "device_name"));
        }
        if (!sharedPreferences.contains(START_SERVICE_KEY)) {
            if (null==editor) {
                editor = sharedPreferences.edit();
            }
            editor.putBoolean(START_SERVICE_KEY, DEFAULT_START_SERVICE);
        }
        if (!sharedPreferences.contains(USE_WAKE_LOCK_KEY)) {
            if (null==editor) {
                editor = sharedPreferences.edit();
            }
            editor.putBoolean(USE_WAKE_LOCK_KEY, DEFAULT_USE_WAKE_LOCK);
        }
        if (!sharedPreferences.contains(USE_WIFI_LOCK_KEY)) {
            if (null==editor) {
                editor = sharedPreferences.edit();
            }
            editor.putBoolean(USE_WIFI_LOCK_KEY, Utils.isTvDevice(context) || DEFAULT_USE_WIFI_LOCK);
        }
        if (!sharedPreferences.contains(VOLUME_CONTROL_KEY)) {
            if (null==editor) {
                editor = sharedPreferences.edit();
            }
            editor.putString(VOLUME_CONTROL_KEY, DEFAULT_VOLUME_CONTROL);
        }
        if (!sharedPreferences.contains(CONNECTION_LOST_TIMEOUT_KEY)) {
            if (null==editor) {
                editor = sharedPreferences.edit();
            }
            editor.putString(CONNECTION_LOST_TIMEOUT_KEY, DEFAULT_CONNECTION_LOST_TIMEOUT);
        }
        if (!sharedPreferences.contains(INITIAL_CONNECTION_TIMEOUT_KEY)) {
            if (null==editor) {
                editor = sharedPreferences.edit();
            }
            editor.putString(INITIAL_CONNECTION_TIMEOUT_KEY, DEFAULT_INITIAL_CONNECTION_TIMEOUT);
        }
        if (!sharedPreferences.contains(RESTORE_VOLUME_KEY)) {
            if (null==editor) {
                editor = sharedPreferences.edit();
            }
            editor.putBoolean(RESTORE_VOLUME_KEY, DEFAULT_RESTORE_VOLUME);
        }
        if (!sharedPreferences.contains(MAX_BITRATE_KEY)) {
            if (null==editor) {
                editor = sharedPreferences.edit();
            }
            editor.putString(MAX_BITRATE_KEY, DEFAULT_MAX_BITRATE);
        }
        if (!sharedPreferences.contains(MAX_BITRATE_WHEN_KEY)) {
            if (null==editor) {
                editor = sharedPreferences.edit();
            }
            editor.putString(MAX_BITRATE_WHEN_KEY, DEFAULT_MAX_BITRATE_WHEN);
        }
        if (!sharedPreferences.contains(STREAM_BUFFER_KEY) ||
                Integer.parseInt(sharedPreferences.getString(STREAM_BUFFER_KEY, DEFAULT_STREAM_BUFFER)) > 32) {
            // 64 and 128 MB were removed: the dynamic buffer (STREAM_BUFFER_DYNAMIC) replaces them
            if (null==editor) {
                editor = sharedPreferences.edit();
            }
            editor.putString(STREAM_BUFFER_KEY, sharedPreferences.contains(STREAM_BUFFER_KEY) ? "32" : DEFAULT_STREAM_BUFFER);
        }
        if (!sharedPreferences.contains(LOOKAHEAD_MAX_KEY)) {
            if (null==editor) {
                editor = sharedPreferences.edit();
            }
            editor.putString(LOOKAHEAD_MAX_KEY, DEFAULT_LOOKAHEAD_MAX);
        }
        if (!sharedPreferences.contains(USE_OPENSLES_KEY)) {
            if (null==editor) {
                editor = sharedPreferences.edit();
            }
            editor.putBoolean(USE_OPENSLES_KEY, DEFAULT_USE_OPENSLES);
        }
        if (!sharedPreferences.contains(START_ON_BOOT_KEY)) {
            if (null==editor) {
                editor = sharedPreferences.edit();
            }
            editor.putBoolean(START_ON_BOOT_KEY, DEFAULT_START_ON_BOOT);
        }
        if (!sharedPreferences.contains(START_ON_BOOT_DELAY_KEY)) {
            if (null==editor) {
                editor = sharedPreferences.edit();
            }
            editor.putString(START_ON_BOOT_DELAY_KEY, DEFAULT_START_ON_BOOT_DELAY);
        }
        if (!sharedPreferences.contains(AUTOSTART_BT_KEY)) {
            if (null==editor) {
                editor = sharedPreferences.edit();
            }
            editor.putBoolean(AUTOSTART_BT_KEY, false);
        }
        if (!sharedPreferences.contains(AUTOSTART_ANDROID_AUTO_KEY)) {
            if (null==editor) {
                editor = sharedPreferences.edit();
            }
            editor.putBoolean(AUTOSTART_ANDROID_AUTO_KEY, false);
        }
        if (!sharedPreferences.contains(AUTOSTOP_BT_KEY)) {
            if (null==editor) {
                editor = sharedPreferences.edit();
            }
            editor.putBoolean(AUTOSTOP_BT_KEY, false);
        }
        if (!sharedPreferences.contains(PAUSE_ON_OUTPUT_DISCONNECT_KEY)) {
            if (null==editor) {
                editor = sharedPreferences.edit();
            }
            editor.putBoolean(PAUSE_ON_OUTPUT_DISCONNECT_KEY, DEFAULT_PAUSE_ON_OUTPUT_DISCONNECT);
        }
        if (!sharedPreferences.contains(STOP_ON_POWER_OFF_KEY)) {
            if (null==editor) {
                editor = sharedPreferences.edit();
            }
            editor.putBoolean(STOP_ON_POWER_OFF_KEY, DEFAULT_STOP_ON_POWER_OFF);
        }
        if (!sharedPreferences.contains(SEND_TRACK_DETAILS_KEY)) {
            if (null==editor) {
                editor = sharedPreferences.edit();
            }
            editor.putBoolean(SEND_TRACK_DETAILS_KEY, DEFAULT_SEND_TRACK_DETAILS);
        }
        if (!sharedPreferences.contains(AUDIO_FOCUS_KEY)) {
            if (null==editor) {
                editor = sharedPreferences.edit();
            }
            editor.putBoolean(AUDIO_FOCUS_KEY, DEFAULT_AUDIO_FOCUS);
        }
        if (editor!=null) {
            editor.apply();
        }
        return sharedPreferences;
    }

    public static boolean hasBeenConfigured(SharedPreferences prefs) {
        return prefs.contains(Prefs.SERVER_KEY) || !prefs.getBoolean(Prefs.INITIAL_KEY, true);
    }
}
