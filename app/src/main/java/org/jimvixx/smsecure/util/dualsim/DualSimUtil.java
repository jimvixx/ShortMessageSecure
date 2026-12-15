/*
 * Copyright (C) 2011 Whisper Systems
 * Copyright (C) 2013 Open Whisper Systems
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
 */

package org.jimvixx.smsecure.util.dualsim;

import static org.jimvixx.smsecure.util.ThemeUtil.resolveThemeColor;

import android.app.Notification;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

import androidx.annotation.NonNull;
import androidx.core.app.NotificationCompat;

import org.jimvixx.smsecure.R;
import org.jimvixx.smsecure.crypto.IdentityKeyUtil;
import org.jimvixx.smsecure.crypto.MasterSecret;
import org.jimvixx.smsecure.crypto.MasterSecretUtil;
import org.jimvixx.smsecure.crypto.storage.SMSecureSessionStore;
import org.jimvixx.smsecure.logging.Log;
import org.jimvixx.smsecure.notifications.NotificationChannels;
import org.jimvixx.smsecure.util.ServiceUtil;
import org.whispersystems.libsignal.util.guava.Optional;

import java.io.File;
import java.util.List;

public final class DualSimUtil {

  private static final String TAG = DualSimUtil.class.getSimpleName();

  private static final int NOTIFICATION_ID = 1340;
  private static final int INVALID_SUBSCRIPTION_ID = -1;

  private DualSimUtil() {
  }

  /**
   * Moves data to the caller-selected namespace; this does not establish SIM ownership.
   * Returns false for a conflict, failed preference commit, collision, or failed rename.
   * Preference and file operations are separate; callers must arrange sequential access.
   */
  public static boolean moveIdentityKeysAndSessionsToSubscriptionId(@NonNull Context context,
                                                                    int originalSubscriptionId,
                                                                    int subscriptionId) {
    if (originalSubscriptionId == subscriptionId) return true;
    if (subscriptionId < 0) return false;
    Context appContext = context.getApplicationContext();
    if (!moveIdentityKeysToSubscriptionId(appContext, originalSubscriptionId, subscriptionId)) {
      Log.w(TAG, "Identity migration blocked or failed; sessions preserved");
      return false;
    }
    return moveSessionsToSubscriptionId(appContext, originalSubscriptionId, subscriptionId);
  }

  private static boolean moveIdentityKeysToSubscriptionId(@NonNull Context context,
                                                           int source, int destination) {
    SharedPreferences preferences = context.getSharedPreferences(MasterSecretUtil.PREFERENCES_NAME, 0);
    String sourcePublic = IdentityKeyUtil.getIdentityPublicKeyDjbPref(source);
    String sourcePrivate = IdentityKeyUtil.getIdentityPrivateKeyDjbPref(source);
    String destinationPublic = IdentityKeyUtil.getIdentityPublicKeyDjbPref(destination);
    String destinationPrivate = IdentityKeyUtil.getIdentityPrivateKeyDjbPref(destination);
    String publicKey = preferences.getString(sourcePublic, null);
    String privateKey = preferences.getString(sourcePrivate, null);
    String targetPublic = preferences.getString(destinationPublic, null);
    String targetPrivate = preferences.getString(destinationPrivate, null);

    // No source pair permits session-only work, including retry after a successful identity move.
    if (publicKey == null && privateKey == null) {
      return (targetPublic == null && targetPrivate == null) ||
             (targetPublic != null && targetPrivate != null);
    }
    if (publicKey == null || privateKey == null) return false;
    if (targetPublic != null || targetPrivate != null) {
      if (!publicKey.equals(targetPublic) || !privateKey.equals(targetPrivate)) return false;
    }
    // A failed commit can still update the in-memory preference map. Keep the
    // source until a checked copy commit succeeds, even when both pairs match.
    if (!preferences.edit().putString(destinationPublic, publicKey)
            .putString(destinationPrivate, privateKey).commit()) return false;
    return preferences.edit().remove(sourcePublic).remove(sourcePrivate).commit();
  }

  private static boolean moveSessionsToSubscriptionId(@NonNull Context context, int source, int destination) {
    File directory = SMSecureSessionStore.getSessionDirectory(context);
    if (!directory.exists() || !directory.isDirectory()) return false;
    File[] files = directory.listFiles();
    if (files == null) return false;
    boolean success = true;
    String sourceSuffix = source == INVALID_SUBSCRIPTION_ID ? "" : "." + source;
    for (File file : files) {
      if (file == null || !file.isFile()) continue;
      String name = file.getName();
      String base = name;
      if (!sourceSuffix.isEmpty()) {
        if (!name.endsWith(sourceSuffix)) continue;
        base = name.substring(0, name.length() - sourceSuffix.length());
      }
      // Only canonical numeric recipient names are migration candidates.
      if (!base.matches("[1-9][0-9]*")) continue;
      try {
        if (Long.parseLong(base) <= 0) continue;
      } catch (NumberFormatException ignored) {
        continue;
      }
      File target = new File(file.getAbsolutePath().substring(0, file.getAbsolutePath().length() - name.length()) + base + "." + destination);
      if (target.exists() || !file.renameTo(target)) {
        Log.w(TAG, "Session migration collision or rename failure");
        success = false;
      }
    }
    return success;
  }

  public static void generateKeysIfDoNotExist(@NonNull Context context,
                                              @NonNull MasterSecret masterSecret,
                                              List<SubscriptionInfoCompat> activeSubscriptions) {
    generateKeysIfDoNotExist(context, masterSecret, activeSubscriptions, true);
  }

  public static void generateKeysIfDoNotExist(@NonNull Context context,
                                              @NonNull MasterSecret masterSecret,
                                              List<SubscriptionInfoCompat> activeSubscriptions,
                                              boolean displayNotification) {
    if (activeSubscriptions == null || activeSubscriptions.isEmpty()) {
      Log.w(TAG, "No active subscriptions available for key generation");
      return;
    }

    Context appContext = context.getApplicationContext();

    for (SubscriptionInfoCompat subscriptionInfo : activeSubscriptions) {
      if (subscriptionInfo == null) {
        continue;
      }

      int subscriptionId = subscriptionInfo.getSubscriptionId();

      if (subscriptionId < 0) {
        Log.w(TAG, "Skipping invalid app subscription ID: " + subscriptionId);
        continue;
      }

      SharedPreferences preferences = appContext.getSharedPreferences(MasterSecretUtil.PREFERENCES_NAME, 0);
      boolean hasPublic = preferences.contains(IdentityKeyUtil.getIdentityPublicKeyDjbPref(subscriptionId));
      boolean hasPrivate = preferences.contains(IdentityKeyUtil.getIdentityPrivateKeyDjbPref(subscriptionId));
      if (hasPublic != hasPrivate) {
        Log.w(TAG, "Skipping key generation for incomplete identity in app subscription ID " + subscriptionId);
      } else if (!hasPublic) {
        Log.w(TAG, "Generating identity keys for app subscription ID " + subscriptionId);
        IdentityKeyUtil.generateIdentityKeys(appContext, masterSecret, subscriptionId, displayNotification);
      }
    }
  }

  public static int getSubscriptionIdFromAppSubscriptionId(@NonNull Context context,
                                                           int appSubscriptionId) {
    Optional<SubscriptionInfoCompat> subscriptionInfo =
            SubscriptionManagerCompat.from(context)
                    .getActiveSubscriptionInfo(appSubscriptionId);

    return subscriptionInfo.isPresent()
            ? subscriptionInfo.get().getDeviceSubscriptionId()
            : INVALID_SUBSCRIPTION_ID;
  }

  public static int getSubscriptionIdFromDeviceSubscriptionId(@NonNull Context context,
                                                              int deviceSubscriptionId) {
    Optional<SubscriptionInfoCompat> subscriptionInfo =
            SubscriptionManagerCompat.from(context)
                    .getActiveSubscriptionInfoFromDeviceSubscriptionId(deviceSubscriptionId);

    return subscriptionInfo.isPresent()
            ? subscriptionInfo.get().getSubscriptionId()
            : INVALID_SUBSCRIPTION_ID;
  }

  public static void displayNotification(@NonNull Context context) {
    Context appContext = context.getApplicationContext();

    Intent targetIntent = appContext.getPackageManager()
            .getLaunchIntentForPackage(appContext.getPackageName());

    if (targetIntent == null) {
      Log.w(TAG, "Unable to create launch intent for notification");
      return;
    }

    PendingIntent contentIntent = PendingIntent.getActivity(
            appContext,
            0,
            targetIntent,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
    );

    Notification notification = new NotificationCompat.Builder(appContext, NotificationChannels.OTHER)
            .setSmallIcon(R.drawable.ic_smsecure)
            .setColor(resolveThemeColor(appContext, R.attr.appColorToolbarBackground))
            .setContentTitle(appContext.getString(R.string.DualSimUtil__new_sim_card_detected))
            .setContentText(appContext.getString(R.string.DualSimUtil__a_new_key_has_been_generated))
            .setStyle(new NotificationCompat.BigTextStyle()
                    .bigText(appContext.getString(
                            R.string.DualSimUtil__a_new_key_has_been_generated_for_that_new_sim_card)))
            .setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(contentIntent)
            .build();

    ServiceUtil.getNotificationManager(appContext).notify(NOTIFICATION_ID, notification);
  }
}
