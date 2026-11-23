/*
 * Copyright (C) 2026 Jimvixx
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
package org.jimvixx.smsecure;

import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.widget.Toolbar;

import org.jimvixx.smsecure.crypto.MasterSecret;
import org.jimvixx.smsecure.database.DatabaseFactory;

/** Plays one authenticated MMS audio part without creating a plaintext file. */
public final class MmsAudioPlayerActivity extends PassphraseRequiredActionBarActivity {
  public static final String EXTRA_MMS_ID = "mms_audio_mms_id";
  public static final String EXTRA_PART_ID = "mms_audio_part_id";
  public static final String EXTRA_UNIQUE_ID = "mms_audio_unique_id";

  private long mmsId = -1;
  private long partId = -1;
  private long uniqueId = -1;
  @Nullable private MasterSecret masterSecret;
  @Nullable private MmsAudioPlaybackLoader loader;
  @Nullable private MmsAudioPlaybackLoader.Request request;
  @Nullable private MmsAudioPlaybackLoader.AudioDataSource dataSource;
  @Nullable private MediaPlayer mediaPlayer;
  @Nullable private ProgressBar progress;
  @Nullable private TextView message;
  @Nullable private Button playbackButton;
  private long generation;
  private boolean resumed;
  private boolean reloadOnResume;

  @Override
  protected void onCreate(@Nullable Bundle state, @NonNull MasterSecret secret) {
    super.onCreate(state, secret);
    setContentView(R.layout.activity_mms_audio_player);
    masterSecret = secret;
    loader = new MmsAudioPlaybackLoader(DatabaseFactory.getAttachmentDatabase(this));
    readAttachmentIdentity(getIntent());

    Toolbar toolbar = findViewById(R.id.mms_audio_player_toolbar);
    toolbar.setTitle(R.string.MmsAudioPlayer__title);
    toolbar.setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material);
    toolbar.setNavigationContentDescription(R.string.Close);
    toolbar.setNavigationOnClickListener(view -> finish());
    progress = findViewById(R.id.mms_audio_player_progress);
    message = findViewById(R.id.mms_audio_player_message);
    playbackButton = findViewById(R.id.mms_audio_player_button);
    playbackButton.setEnabled(false);
    playbackButton.setOnClickListener(view -> togglePlayback());

    beginLoad();
  }

  private void readAttachmentIdentity(@NonNull android.content.Intent intent) {
    mmsId = intent.getLongExtra(EXTRA_MMS_ID, -1);
    partId = intent.getLongExtra(EXTRA_PART_ID, -1);
    uniqueId = intent.getLongExtra(EXTRA_UNIQUE_ID, -1);
  }

  private void beginLoad() {
    if (loader == null || masterSecret == null || isFinishing() || isDestroyed()) return;
    releasePlayback();
    long currentGeneration = ++generation;
    setLoading();
    request = loader.load(mmsId, partId, uniqueId, masterSecret, result -> {
      if (currentGeneration != generation || isFinishing() || isDestroyed() || masterSecret == null) {
        result.close();
        return;
      }
      request = null;
      if (result.status != MmsAudioPlaybackLoader.Status.READY) {
        result.close();
        showUnavailable();
        return;
      }
      dataSource = result.takeDataSource();
      result.close();
      if (dataSource == null) {
        showUnavailable();
        return;
      }
      preparePlayer(currentGeneration);
    });
  }

  private void preparePlayer(long currentGeneration) {
    if (dataSource == null || masterSecret == null) {
      showUnavailable();
      return;
    }
    MediaPlayer player = new MediaPlayer();
    mediaPlayer = player;
    player.setAudioAttributes(new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build());
    player.setOnPreparedListener(prepared -> {
      if (player != mediaPlayer) return;
      if (currentGeneration != generation || masterSecret == null ||
              isFinishing() || isDestroyed()) {
        releasePlayback();
        return;
      }
      if (progress != null) progress.setVisibility(View.GONE);
      if (message != null) {
        message.setText(R.string.MmsAudioPlayer__ready);
        message.setVisibility(View.VISIBLE);
      }
      if (playbackButton != null) {
        playbackButton.setText(R.string.MmsAudioPlayer__play);
        playbackButton.setEnabled(true);
      }
    });
    player.setOnCompletionListener(completed -> {
      if (player != mediaPlayer) return;
      if (message != null) {
        message.setText(R.string.MmsAudioPlayer__complete);
        message.setVisibility(View.VISIBLE);
      }
      if (playbackButton != null) playbackButton.setText(R.string.MmsAudioPlayer__play);
    });
    player.setOnErrorListener((failed, what, extra) -> {
      if (failed == mediaPlayer) {
        releasePlayback();
        showUnavailable();
      }
      return true;
    });
    try {
      player.setDataSource(dataSource);
      player.prepareAsync();
    } catch (IllegalArgumentException | IllegalStateException exception) {
      releasePlayback();
      showUnavailable();
    }
  }

  private void togglePlayback() {
    MediaPlayer player = mediaPlayer;
    if (player == null || masterSecret == null || !resumed) return;
    try {
      if (player.isPlaying()) {
        player.pause();
        if (playbackButton != null) playbackButton.setText(R.string.MmsAudioPlayer__play);
        if (message != null) message.setText(R.string.MmsAudioPlayer__paused);
      } else {
        player.start();
        if (playbackButton != null) playbackButton.setText(R.string.MmsAudioPlayer__pause);
        if (message != null) message.setText(R.string.MmsAudioPlayer__playing);
      }
      if (message != null) message.setVisibility(View.VISIBLE);
    } catch (IllegalStateException exception) {
      releasePlayback();
      showUnavailable();
    }
  }

  private void setLoading() {
    if (progress != null) progress.setVisibility(View.VISIBLE);
    if (message != null) {
      message.setText(R.string.MmsAudioPlayer__loading);
      message.setVisibility(View.VISIBLE);
    }
    if (playbackButton != null) playbackButton.setEnabled(false);
  }

  private void showUnavailable() {
    if (progress != null) progress.setVisibility(View.GONE);
    if (message != null) {
      message.setText(R.string.MmsAudioPlayer__unavailable);
      message.setVisibility(View.VISIBLE);
    }
    if (playbackButton != null) playbackButton.setEnabled(false);
  }

  private void releasePlayback() {
    generation++;
    if (request != null) {
      request.cancel();
      request = null;
    }
    MediaPlayer player = mediaPlayer;
    mediaPlayer = null;
    if (player != null) {
      player.setOnPreparedListener(null);
      player.setOnCompletionListener(null);
      player.setOnErrorListener(null);
      try {
        if (player.isPlaying()) player.stop();
      } catch (IllegalStateException ignored) {
      }
      player.release();
    }
    if (dataSource != null) {
      dataSource.close();
      dataSource = null;
    }
    if (playbackButton != null) {
      playbackButton.setEnabled(false);
      playbackButton.setText(R.string.MmsAudioPlayer__play);
    }
  }

  @Override
  protected void onNewIntent(@NonNull android.content.Intent intent) {
    super.onNewIntent(intent);
    setIntent(intent);
    readAttachmentIdentity(intent);
    if (resumed) beginLoad();
    else reloadOnResume = true;
  }

  @Override
  protected void onResume() {
    super.onResume();
    if (isFinishing() || isDestroyed()) return;
    resumed = true;
    if (reloadOnResume && masterSecret != null) {
      reloadOnResume = false;
      beginLoad();
    }
  }

  @Override
  protected void onPause() {
    resumed = false;
    reloadOnResume = masterSecret != null;
    releasePlayback();
    super.onPause();
  }

  @Override
  protected void onDestroy() {
    releasePlayback();
    masterSecret = null;
    super.onDestroy();
  }

  @Override
  public void onMasterSecretCleared() {
    masterSecret = null;
    reloadOnResume = false;
    releasePlayback();
    showUnavailable();
    super.onMasterSecretCleared();
  }
}
