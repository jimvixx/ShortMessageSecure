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

import android.media.MediaDataSource;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.jimvixx.smsecure.crypto.MasterSecret;
import org.jimvixx.smsecure.database.AttachmentDatabase;

import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** Prepares authenticated, bounded MMS audio in wipeable memory for in-app playback. */
public final class MmsAudioPlaybackLoader {
  public static final int MAX_AUDIO_BYTES = 8 * 1024 * 1024;
  private static final int READ_BUFFER_BYTES = 32 * 1024;
  private static final Handler MAIN = new Handler(Looper.getMainLooper());
  private static final Set<String> SUPPORTED_AUDIO_TYPES = new HashSet<>(Arrays.asList(
          "audio/aac", "audio/amr", "audio/amr-wb", "audio/flac", "audio/midi",
          "audio/mp3", "audio/mp4", "audio/mpeg", "audio/ogg", "audio/opus",
          "audio/3gpp", "audio/wav", "audio/webm", "audio/x-midi", "audio/x-wav"));
  private static final ThreadPoolExecutor EXECUTOR = new ThreadPoolExecutor(
          1, 1, 30L, TimeUnit.SECONDS, new ArrayBlockingQueue<>(1), runnable -> {
            Thread thread = new Thread(runnable, "mms-audio-authentication");
            thread.setPriority(Thread.NORM_PRIORITY - 1);
            return thread;
          }, new ThreadPoolExecutor.AbortPolicy());

  private final AttachmentDatabase attachmentDatabase;

  public MmsAudioPlaybackLoader(@NonNull AttachmentDatabase attachmentDatabase) {
    this.attachmentDatabase = attachmentDatabase;
  }

  @NonNull public Request load(long mmsId, long partId, long uniqueId,
                               @Nullable MasterSecret masterSecret,
                               @NonNull Callback callback) {
    Request request = new Request();
    FutureTask<Void> task = new FutureTask<>(() -> {
      Result result = loadOnWorker(mmsId, partId, uniqueId, masterSecret, request);
      request.deliverWhenReady(result, callback);
      return null;
    });
    request.setFuture(task);
    try {
      EXECUTOR.execute(task);
    } catch (RejectedExecutionException exception) {
      request.deliverWhenReady(new Result(Status.LOAD_UNAVAILABLE, null), callback);
    }
    return request;
  }

  private Result loadOnWorker(long mmsId, long partId, long uniqueId,
                              @Nullable MasterSecret masterSecret, Request request) {
    if (request.isCancelled() || Thread.currentThread().isInterrupted()) {
      return new Result(Status.CANCELLED, null);
    }
    if (mmsId <= 0 || partId <= 0 || uniqueId <= 0) {
      return new Result(Status.NOT_FOUND, null);
    }

    AttachmentDatabase.PartMetadata metadata;
    try {
      metadata = attachmentDatabase.getPartMetadata(mmsId, partId, uniqueId);
    } catch (RuntimeException exception) {
      return new Result(Status.LOAD_UNAVAILABLE, null);
    }
    if (metadata == null) return new Result(Status.NOT_FOUND, null);
    if (!isSupportedAudioType(metadata.contentType)) {
      return new Result(Status.UNSUPPORTED_TYPE, null);
    }
    if (metadata.dataSize > MAX_AUDIO_BYTES) {
      return new Result(Status.RESOURCE_LIMIT_EXCEEDED, null);
    }
    if (masterSecret == null) return new Result(Status.MISSING_MASTER_KEY, null);

    AttachmentDatabase.AttachmentAccessResult access = attachmentDatabase.openPart(mmsId,
            partId, uniqueId, AttachmentDatabase.FileKind.DATA, masterSecret, MAX_AUDIO_BYTES);
    if (!access.isSuccess() || access.attachment == null) {
      return new Result(mapStatus(access.status), null);
    }

    byte[] plaintext = null;
    boolean transferred = false;
    try (AttachmentDatabase.OpenedAttachment attachment = access.attachment;
         InputStream input = attachment.openStream()) {
      if (!isSupportedAudioType(attachment.contentType)) {
        return new Result(Status.UNSUPPORTED_TYPE, null);
      }
      plaintext = new byte[MAX_AUDIO_BYTES];
      int length = 0;
      while (length < plaintext.length) {
        if (request.isCancelled() || Thread.currentThread().isInterrupted()) {
          return new Result(Status.CANCELLED, null);
        }
        int count = input.read(plaintext, length,
                Math.min(READ_BUFFER_BYTES, plaintext.length - length));
        if (count == -1) break;
        if (count == 0) continue;
        length += count;
      }
      if (length == plaintext.length && input.read() != -1) {
        return new Result(Status.RESOURCE_LIMIT_EXCEEDED, null);
      }
      if (length == 0) return new Result(Status.MALFORMED_AUDIO, null);
      if (request.isCancelled()) return new Result(Status.CANCELLED, null);

      AudioDataSource source = new AudioDataSource(plaintext, length);
      transferred = true;
      return new Result(Status.READY, source);
    } catch (IOException | RuntimeException exception) {
      return new Result(Status.AUTHENTICATION_FAILED, null);
    } catch (OutOfMemoryError error) {
      return new Result(Status.RESOURCE_LIMIT_EXCEEDED, null);
    } finally {
      if (!transferred && plaintext != null) Arrays.fill(plaintext, (byte) 0);
    }
  }

  public static boolean isSupportedAudioType(@Nullable String contentType) {
    if (contentType == null || contentType.length() > 255) return false;
    String normalized = contentType.trim().toLowerCase(Locale.ROOT);
    int parameter = normalized.indexOf(';');
    if (parameter >= 0) normalized = normalized.substring(0, parameter).trim();
    return SUPPORTED_AUDIO_TYPES.contains(normalized);
  }

  private static Status mapStatus(AttachmentDatabase.AccessStatus status) {
    switch (status) {
      case NOT_FOUND: return Status.NOT_FOUND;
      case MISSING_MASTER_KEY: return Status.MISSING_MASTER_KEY;
      case RESOURCE_LIMIT_EXCEEDED: return Status.RESOURCE_LIMIT_EXCEEDED;
      case UNSUPPORTED_METADATA: return Status.UNSUPPORTED_TYPE;
      case AUTHENTICATION_FAILED: return Status.AUTHENTICATION_FAILED;
      case MISSING_FILE:
      case INVALID_PATH:
      case IO_FAILURE:
      default: return Status.UNAVAILABLE;
    }
  }

  public enum Status {
    READY,
    CANCELLED,
    NOT_FOUND,
    UNAVAILABLE,
    MISSING_MASTER_KEY,
    AUTHENTICATION_FAILED,
    UNSUPPORTED_TYPE,
    RESOURCE_LIMIT_EXCEEDED,
    MALFORMED_AUDIO,
    LOAD_UNAVAILABLE
  }

  public interface Callback {
    void onLoaded(@NonNull Result result);
  }

  public static final class Result implements AutoCloseable {
    @NonNull public final Status status;
    @Nullable private AudioDataSource source;

    private Result(@NonNull Status status, @Nullable AudioDataSource source) {
      this.status = status;
      this.source = source;
    }

    @Nullable public synchronized AudioDataSource takeDataSource() {
      AudioDataSource result = source;
      source = null;
      return result;
    }

    @Override public synchronized void close() {
      if (source == null) return;
      source.close();
      source = null;
    }
  }

  /** MediaPlayer reads only this authenticated plaintext buffer; close wipes all bytes. */
  public static final class AudioDataSource extends MediaDataSource {
    @Nullable private byte[] bytes;
    private final int length;

    private AudioDataSource(@NonNull byte[] bytes, int length) {
      this.bytes = bytes;
      this.length = length;
    }

    @Override public synchronized int readAt(long position, @NonNull byte[] buffer,
                                             int offset, int size) throws IOException {
      if (bytes == null) throw new IOException("Audio data source is closed");
      if (position < 0 || offset < 0 || size < 0 || offset > buffer.length - size) {
        throw new IllegalArgumentException("Invalid audio read range");
      }
      if (size == 0) return 0;
      if (position >= length) return -1;
      int count = (int) Math.min((long) size, length - position);
      System.arraycopy(bytes, (int) position, buffer, offset, count);
      return count;
    }

    @Override public synchronized long getSize() {
      return bytes == null ? -1 : length;
    }

    @Override public synchronized void close() {
      if (bytes == null) return;
      Arrays.fill(bytes, (byte) 0);
      bytes = null;
    }
  }

  public static final class Request {
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private final AtomicReference<Result> pendingResult = new AtomicReference<>();
    @Nullable private volatile Future<?> future;
    @Nullable private volatile Runnable delivery;

    private void setFuture(@NonNull Future<?> future) {
      this.future = future;
      if (cancelled.get()) future.cancel(true);
    }

    private void deliverWhenReady(@NonNull Result result, @NonNull Callback callback) {
      if (cancelled.get()) {
        result.close();
        return;
      }
      pendingResult.set(result);
      if (cancelled.get() && pendingResult.compareAndSet(result, null)) {
        result.close();
        return;
      }
      Runnable runnable = () -> {
        delivery = null;
        if (cancelled.get()) {
          if (pendingResult.compareAndSet(result, null)) result.close();
        } else if (pendingResult.compareAndSet(result, null)) {
          callback.onLoaded(result);
        }
      };
      delivery = runnable;
      MAIN.post(runnable);
      if (cancelled.get()) cancel();
    }

    public boolean isCancelled() { return cancelled.get(); }

    public void cancel() {
      if (!cancelled.compareAndSet(false, true)) return;
      Future<?> current = future;
      if (current != null) {
        current.cancel(true);
        if (current instanceof Runnable) EXECUTOR.remove((Runnable) current);
      }
      Runnable pendingDelivery = delivery;
      if (pendingDelivery != null) MAIN.removeCallbacks(pendingDelivery);
      Result result = pendingResult.getAndSet(null);
      if (result != null) result.close();
    }
  }
}
