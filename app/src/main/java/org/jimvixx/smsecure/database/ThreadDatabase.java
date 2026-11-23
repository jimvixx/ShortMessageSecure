/*
 * Copyright (C) 2015 Open Whisper Systems
 * Copyright (C) 2025 Jimvixx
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

package org.jimvixx.smsecure.database;

import static org.jimvixx.smsecure.util.Util.partition;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.database.MergeCursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.net.Uri;
import android.text.TextUtils;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.jimvixx.smsecure.R;
import org.jimvixx.smsecure.crypto.MasterCipher;
import org.jimvixx.smsecure.crypto.MasterSecret;
import org.jimvixx.smsecure.database.model.DisplayRecord;
import org.jimvixx.smsecure.database.model.MessageRecord;
import org.jimvixx.smsecure.database.model.ThreadRecord;
import org.jimvixx.smsecure.logging.Log;
import org.jimvixx.smsecure.recipients.Recipient;
import org.jimvixx.smsecure.recipients.RecipientFactory;
import org.jimvixx.smsecure.recipients.Recipients;
import org.jimvixx.smsecure.search.GlobalSearchResult;
import org.whispersystems.libsignal.InvalidMessageException;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public class ThreadDatabase extends Database {

  public static final String ID = "_id";
  public static final String DATE = "date";
  public static final String MESSAGE_COUNT = "message_count";
  public static final String RECIPIENT_IDS = "recipient_ids";
  public static final String SNIPPET = "snippet";
  public static final String READ = "read";
  public static final String TYPE = "type";
  public static final String SNIPPET_TYPE = "snippet_type";
  public static final String SNIPPET_URI = "snippet_uri";
  public static final String ARCHIVED = "archived";
  public static final String STATUS = "status";
  public static final String LAST_SEEN = "last_seen";
  public static final String PINNED_ORDER = "pinned_order";
  static final String TABLE_NAME = "thread";
  public static final String[] CREATE_INDEXS = {
          "CREATE INDEX IF NOT EXISTS thread_recipient_ids_index ON " + TABLE_NAME + " (" + RECIPIENT_IDS + ");",
          "CREATE INDEX IF NOT EXISTS archived_index ON " + TABLE_NAME + " (" + ARCHIVED + ");",
  };
  private static final String TAG = ThreadDatabase.class.getSimpleName();
  private static final String SNIPPET_CHARSET = "snippet_cs";
  private static final String ERROR = "error";
  public static final String CREATE_TABLE = "CREATE TABLE " + TABLE_NAME + " (" +
          ID + " INTEGER PRIMARY KEY, " + DATE + " INTEGER DEFAULT 0, " +
          MESSAGE_COUNT + " INTEGER DEFAULT 0, " + RECIPIENT_IDS + " TEXT, " + SNIPPET + " TEXT, " +
          SNIPPET_CHARSET + " INTEGER DEFAULT 0, " + READ + " INTEGER DEFAULT 1, " +
          TYPE + " INTEGER DEFAULT 0, " + ERROR + " INTEGER DEFAULT 0, " +
          SNIPPET_TYPE + " INTEGER DEFAULT 0, " + SNIPPET_URI + " TEXT DEFAULT NULL, " +
          ARCHIVED + " INTEGER DEFAULT 0, " + STATUS + " INTEGER DEFAULT 0, " +
          LAST_SEEN + " INTEGER DEFAULT 0, " + PINNED_ORDER + " INTEGER DEFAULT 0);";

  private static final String CONVERSATION_LIST_SORT_ORDER =
          "CASE WHEN " + PINNED_ORDER + " > 0 THEN 0 ELSE 1 END, " +
                  PINNED_ORDER + " DESC, " + DATE + " DESC";

  public ThreadDatabase(Context context, SQLiteOpenHelper databaseHelper) {
    super(context, databaseHelper);
  }

  /**
   * Creates transport database views over this thread database's helper. This keeps isolated
   * database instances isolated from DatabaseFactory's application-wide messages.db.
   */
  private SmsDatabase getSmsDatabaseForCurrentHelper() {
    return new SmsDatabase(context, databaseHelper);
  }

  private MmsDatabase getMmsDatabaseForCurrentHelper() {
    return new MmsDatabase(context, databaseHelper);
  }

  private static boolean containsNormalized(@Nullable String candidate, @NonNull String normalizedQuery) {
    if (TextUtils.isEmpty(candidate) || normalizedQuery.isEmpty()) {
      return false;
    }

    return normalizeSearchText(candidate).contains(normalizedQuery);
  }

  private static String normalizeSearchText(@Nullable String value) {
    if (value == null) {
      return "";
    }

    String normalized = value
            .toLowerCase(Locale.ROOT)
            .replace('\u00A0', ' ')
            .trim();

    return normalized.replaceAll("\\s+", " ");
  }

  private long[] getRecipientIds(Recipients recipients) {
    Set<Long> recipientSet = new HashSet<>();
    List<Recipient> recipientList = recipients.getRecipientsList();

    for (Recipient recipient : recipientList) {
      recipientSet.add(recipient.getRecipientId());
    }

    long[] recipientArray = new long[recipientSet.size()];
    int i = 0;

    for (Long recipientId : recipientSet) {
      recipientArray[i++] = recipientId;
    }

    Arrays.sort(recipientArray);

    return recipientArray;
  }

  private String getRecipientsAsString(long[] recipientIds) {
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i < recipientIds.length; i++) {
      if (i != 0) sb.append(' ');
      sb.append(recipientIds[i]);
    }

    return sb.toString();
  }

  private long createThreadForRecipients(String recipients, int recipientCount, int distributionType) {
    ContentValues contentValues = new ContentValues(4);
    long date = System.currentTimeMillis();

    contentValues.put(DATE, date - date % 1000);
    contentValues.put(RECIPIENT_IDS, recipients);

    if (recipientCount > 1) {
      contentValues.put(TYPE, distributionType);
    }

    contentValues.put(MESSAGE_COUNT, 0);

    SQLiteDatabase db = databaseHelper.getWritableDatabase();
    return db.insert(TABLE_NAME, null, contentValues);
  }

  private void updateThread(long threadId, @NonNull MessageDatabase.UnifiedConversationMetadata metadata,
                            boolean unarchive) {
    updateThread(databaseHelper.getWritableDatabase(), threadId, metadata, unarchive);
    notifyConversationListListeners();
  }

  private void updateThread(SQLiteDatabase db, long threadId,
                            @NonNull MessageDatabase.UnifiedConversationMetadata metadata,
                            boolean unarchive) {
    ContentValues contentValues = new ContentValues(6);
    contentValues.put(DATE, metadata.getDate() - metadata.getDate() % 1000);
    contentValues.put(MESSAGE_COUNT, metadata.getMessageCount());
    contentValues.put(STATUS, metadata.getStatus());

    if (MessageDatabase.SMS_TRANSPORT.equals(metadata.getTransport()) ||
            MessageDatabase.MMS_TRANSPORT.equals(metadata.getTransport())) {
      contentValues.put(SNIPPET, metadata.getSnippet());
      contentValues.put(SNIPPET_URI, (byte[]) null);
      contentValues.put(SNIPPET_TYPE, metadata.getType());
    }

    if (unarchive) {
      contentValues.put(ARCHIVED, 0);
    }

    db.update(TABLE_NAME, contentValues, ID + " = ?", new String[]{threadId + ""});
  }

  void updateAfterMmsDeletion(SQLiteDatabase db, long threadId) {
    MessageDatabase.UnifiedConversationMetadata metadata =
        new MessageDatabase(context, databaseHelper).getUnifiedConversationMetadata(threadId);
    if (!metadata.hasMessages()) {
      db.delete(TABLE_NAME, ID + " = ?", new String[]{String.valueOf(threadId)});
      return;
    }
    updateThread(db, threadId, metadata, false);
    updateThreadReadState(db, threadId);
  }

  void notifyMmsDeletionCommitted(long threadId) {
    notifyConversationListeners(threadId);
    notifyConversationListListeners();
  }

  void notifyMmsDeletionCommitted(Set<Long> threadIds) {
    notifyConversationListeners(threadIds);
    notifyConversationListListeners();
  }

  public void updateSnippet(long threadId, String snippet, @Nullable Uri attachment, long date, long type, boolean unarchive) {
    ContentValues contentValues = new ContentValues(4);

    contentValues.put(DATE, date - date % 1000);
    contentValues.put(SNIPPET, snippet);
    contentValues.put(SNIPPET_TYPE, type);
    contentValues.put(SNIPPET_URI, attachment == null ? null : attachment.toString());

    if (unarchive) {
      contentValues.put(ARCHIVED, 0);
    }

    SQLiteDatabase db = databaseHelper.getWritableDatabase();
    db.update(TABLE_NAME, contentValues, ID + " = ?", new String[]{threadId + ""});
    notifyConversationListListeners();
  }

  private void deleteThread(long threadId) {
    SQLiteDatabase db = databaseHelper.getWritableDatabase();
    db.delete(TABLE_NAME, ID_WHERE, new String[]{threadId + ""});
    notifyConversationListListeners();
  }

  @NonNull public TrimAllResult trimAllThreads(int length, @NonNull ProgressListener listener) {
    List<Long> threadIds = new ArrayList<>();
    SQLiteDatabase db = databaseHelper.getReadableDatabase();
    try (Cursor cursor = db.query(TABLE_NAME, new String[]{ID}, null, null, null, null,
            CONVERSATION_LIST_SORT_ORDER)) {
      while (cursor.moveToNext()) {
        threadIds.add(cursor.getLong(cursor.getColumnIndexOrThrow(ID)));
      }
    }

    int failed = 0;
    int trimmed = 0;
    int complete = 0;
    for (long threadId : threadIds) {
      MessageTrimmingDatabase.TrimResult result;
      try {
        result = trimThread(threadId, length);
      } catch (RuntimeException exception) {
        result = null;
      }

      if (result == null || result.status == MessageTrimmingDatabase.Status.FAILED) {
        failed++;
      } else if (result.status == MessageTrimmingDatabase.Status.TRIMMED) {
        trimmed++;
      }
      listener.onProgress(++complete, threadIds.size());
    }

    return new TrimAllResult(threadIds.size(), trimmed, failed);
  }

  @NonNull public MessageTrimmingDatabase.TrimResult trimThread(long threadId, int length) {
    return new MessageTrimmingDatabase(context, databaseHelper).trimThread(threadId, length);
  }

  public static final class TrimAllResult {
    public final int threadCount;
    public final int trimmedThreadCount;
    public final int failedThreadCount;

    private TrimAllResult(int threadCount, int trimmedThreadCount, int failedThreadCount) {
      this.threadCount = threadCount;
      this.trimmedThreadCount = trimmedThreadCount;
      this.failedThreadCount = failedThreadCount;
    }

    public boolean isSuccessful() {
      return failedThreadCount == 0;
    }
  }

  public void setAllThreadsRead() {
    SQLiteDatabase db = databaseHelper.getWritableDatabase();
    db.beginTransaction();
    try {
      getSmsDatabaseForCurrentHelper().setAllMessagesRead();
      getMmsDatabaseForCurrentHelper().setAllMessagesRead(db);
      updateAllThreadReadStates(db);
      db.setTransactionSuccessful();
    } finally {
      db.endTransaction();
    }
    notifyConversationListListeners();
  }

  public void setRead(long threadId) {
    SQLiteDatabase db = databaseHelper.getWritableDatabase();
    db.beginTransaction();
    try {
      getSmsDatabaseForCurrentHelper().setMessagesRead(threadId);
      updateThreadReadState(db, threadId);
      db.setTransactionSuccessful();
    } finally {
      db.endTransaction();
    }
    notifyConversationListListeners();
  }

  /**
   * Marks only MMS messages in a thread as read. Existing SMS-only callers use setRead(long),
   * which deliberately does not write MMS rows.
   */
  public void setMmsRead(long threadId) {
    SQLiteDatabase db = databaseHelper.getWritableDatabase();
    db.beginTransaction();
    try {
      getMmsDatabaseForCurrentHelper().setMessagesRead(db, threadId);
      updateThreadReadState(db, threadId);
      db.setTransactionSuccessful();
    } finally {
      db.endTransaction();
    }
    notifyConversationListeners(threadId);
    notifyConversationListListeners();
  }

  /** Marks all MMS messages as read and recalculates every thread's aggregate read state. */
  public void setAllMmsRead() {
    SQLiteDatabase db = databaseHelper.getWritableDatabase();
    db.beginTransaction();
    try {
      getMmsDatabaseForCurrentHelper().setAllMessagesRead(db);
      updateAllThreadReadStates(db);
      db.setTransactionSuccessful();
    } finally {
      db.endTransaction();
    }
    notifyConversationListListeners();
  }

  /**
   * Opt-in read operation for a future UI that renders both transports. Existing UI and
   * notification callers intentionally continue to use the SMS-only setRead(long) method.
   */
  public void setReadForAllTransports(long threadId) {
    SQLiteDatabase db = databaseHelper.getWritableDatabase();
    db.beginTransaction();
    try {
      markMessagesReadForAllTransports(db, threadId);
      db.setTransactionSuccessful();
    } finally {
      db.endTransaction();
    }
    notifyConversationListeners(threadId);
    notifyConversationListListeners();
  }

  private void markMessagesReadForAllTransports(SQLiteDatabase db, long threadId) {
    getSmsDatabaseForCurrentHelper().setMessagesRead(threadId);
    getMmsDatabaseForCurrentHelper().setMessagesRead(db, threadId);
    updateThreadReadState(db, threadId);
  }

  private void updateThreadReadState(SQLiteDatabase db, long threadId) {
    ContentValues contentValues = new ContentValues(1);
    contentValues.put(READ, hasUnreadMessage(db, threadId) ? 0 : 1);
    db.update(TABLE_NAME, contentValues, ID_WHERE, new String[]{String.valueOf(threadId)});
  }

  private void updateAllThreadReadStates(SQLiteDatabase db) {
    db.execSQL("UPDATE " + TABLE_NAME + " SET " + READ + " = CASE " +
        "WHEN EXISTS (SELECT 1 FROM sms WHERE sms.thread_id = " + TABLE_NAME + "." + ID +
        " AND sms.read = 0) OR EXISTS (SELECT 1 FROM mms WHERE mms.thread_id = " + TABLE_NAME +
        "." + ID + " AND mms.read = 0) THEN 0 ELSE 1 END");
  }

  private boolean hasUnreadMessage(SQLiteDatabase db, long threadId) {
    try (Cursor cursor = db.rawQuery(
        "SELECT EXISTS (SELECT 1 FROM sms WHERE thread_id = ? AND read = 0) OR " +
            "EXISTS (SELECT 1 FROM mms WHERE thread_id = ? AND read = 0)",
        new String[]{String.valueOf(threadId), String.valueOf(threadId)})) {
      return cursor.moveToFirst() && cursor.getInt(0) != 0;
    }
  }

  public void setUnread(long threadId) {
    ContentValues contentValues = new ContentValues(1);
    contentValues.put(READ, 0);

    SQLiteDatabase db = databaseHelper.getWritableDatabase();
    db.update(TABLE_NAME, contentValues, ID_WHERE, new String[]{threadId + ""});
    notifyConversationListListeners();
  }

  /**
   * Returns an empty cursor with the same projection as thread table queries used by the UI.
   * Returning an empty cursor is preferred over null because null can keep stale adapter data.
   */
  private Cursor createEmptyThreadCursor() {
    return new MatrixCursor(new String[]{
            ID, DATE, MESSAGE_COUNT, RECIPIENT_IDS, SNIPPET, READ,
            TYPE, SNIPPET_TYPE, SNIPPET_URI, ARCHIVED, STATUS, LAST_SEEN, PINNED_ORDER
    }, 0);
  }

  /**
   * Thread-centric search for the current view.
   * <p>
   * Search sources:
   * - app-resolved participant labels for each thread
   * - thread snippet
   * - full conversation message bodies through MessageDatabase.Reader
   * <p>
   * This intentionally does not use Android contacts.
   */
  public Cursor getFilteredConversationList(@NonNull String rawQuery,
                                            boolean archivedView,
                                            @Nullable MasterSecret masterSecret) {
    final String normalizedQuery = normalizeSearchText(rawQuery);

    if (normalizedQuery.isEmpty()) {
      return createEmptyThreadCursor();
    }

    SQLiteDatabase db = databaseHelper.getReadableDatabase();
    Set<Long> matchingThreadIds = new HashSet<>();

    try (Cursor threadCursor = db.query(
            TABLE_NAME,
            new String[]{ID, RECIPIENT_IDS, SNIPPET},
            ARCHIVED + " = ?",
            new String[]{archivedView ? "1" : "0"},
            null,
            null,
            CONVERSATION_LIST_SORT_ORDER
    )) {
      while (threadCursor.moveToNext()) {
        long threadId = threadCursor.getLong(threadCursor.getColumnIndexOrThrow(ID));
        String recipientIds = threadCursor.getString(threadCursor.getColumnIndexOrThrow(RECIPIENT_IDS));
        String snippet = threadCursor.getString(threadCursor.getColumnIndexOrThrow(SNIPPET));

        if (matchesParticipants(recipientIds, normalizedQuery)) {
          matchingThreadIds.add(threadId);
          continue;
        }

        if (containsNormalized(snippet, normalizedQuery)) {
          matchingThreadIds.add(threadId);
          continue;
        }

        if (matchesConversationBody(threadId, normalizedQuery, masterSecret)) {
          matchingThreadIds.add(threadId);
        }
      }
    }

    if (matchingThreadIds.isEmpty()) {
      return createEmptyThreadCursor();
    }

    return getThreadsByIds(matchingThreadIds, archivedView);
  }

  public @NonNull List<GlobalSearchResult> getGlobalSearchResults(
          @NonNull String rawQuery,
          boolean archivedView,
          @NonNull MasterSecret masterSecret) {
    String normalizedQuery = normalizeSearchText(rawQuery);
    List<GlobalSearchResult> chats = new ArrayList<>();
    List<GlobalSearchResult> messages = new ArrayList<>();
    if (normalizedQuery.isEmpty()) return chats;

    SQLiteDatabase db = databaseHelper.getReadableDatabase();
    MasterCipher masterCipher = new MasterCipher(masterSecret);

    String selection = archivedView ? ARCHIVED + " = ?" : null;
    String[] selectionArgs = archivedView ? new String[]{"1"} : null;
    try (Cursor threadCursor = db.query(
            TABLE_NAME, null, selection, selectionArgs, null, null,
            CONVERSATION_LIST_SORT_ORDER)) {
      Reader threadReader = readerFor(threadCursor, masterCipher);

      while (threadCursor.moveToNext()) {
        ThreadRecord thread = threadReader.getCurrent();
        if (matchesParticipants(
                threadCursor.getString(threadCursor.getColumnIndexOrThrow(RECIPIENT_IDS)),
                normalizedQuery)) {
          chats.add(GlobalSearchResult.chat(thread));
        }

        Cursor messageCursor = DatabaseFactory.getMessageDatabase(context)
                .getConversation(thread.getThreadId());
        MessageDatabase.Reader messageReader = null;
        try {
          messageReader = DatabaseFactory.getMessageDatabase(context)
                  .readerFor(messageCursor, masterSecret);
          MessageRecord record;
          while ((record = messageReader.getNext()) != null) {
            CharSequence displayBody = record.getDisplayBody();
            String body = displayBody == null ? "" : displayBody.toString();
            if (containsNormalized(body, normalizedQuery)) {
              messages.add(GlobalSearchResult.message(
                      thread, record.getId(), body, record.getDateReceived()));
            }
          }
        } finally {
          if (messageReader != null) messageReader.close();
          else if (messageCursor != null) messageCursor.close();
        }
      }
    }

    messages.sort(Comparator.comparingLong(GlobalSearchResult::getMessageDate).reversed());

    List<GlobalSearchResult> results = new ArrayList<>(chats.size() + messages.size() + 2);
    if (!chats.isEmpty()) {
      results.add(GlobalSearchResult.header(context.getString(R.string.Chats)));
      results.addAll(chats);
    }
    if (!messages.isEmpty()) {
      results.add(GlobalSearchResult.header(context.getString(R.string.Messages)));
      results.addAll(messages);
    }
    return results;
  }

  private boolean matchesParticipants(@Nullable String recipientIds, @NonNull String normalizedQuery) {
    if (TextUtils.isEmpty(recipientIds)) {
      return false;
    }

    Recipients recipients = RecipientFactory.getRecipientsForIds(context, recipientIds, true);
    if (recipients == null) return false;

    try {
      if (containsNormalized(recipients.toShortString(), normalizedQuery)) return true;
    } catch (Throwable t) {
      Log.w(TAG, "Unable to read recipients short string for search", t);
    }

    List<Recipient> recipientList = recipients.getRecipientsList();
    if (recipientList == null) return false;

    for (Recipient recipient : recipientList) {
      if (recipient == null) continue;

      try {
        if (containsNormalized(recipient.getName(), normalizedQuery)) return true;
      } catch (Throwable t) {
        Log.w(TAG, "Unable to read recipient name for search", t);
      }

      try {
        if (containsNormalized(recipient.getNumber(), normalizedQuery)) return true;
      } catch (Throwable t) {
        Log.w(TAG, "Unable to read recipient number for search", t);
      }

      try {
        if (containsNormalized(recipient.toShortString(), normalizedQuery)) return true;
      } catch (Throwable t) {
        Log.w(TAG, "Unable to read recipient short string for search", t);
      }
    }

    return false;
  }

  private boolean matchesConversationBody(long threadId,
                                          @NonNull String normalizedQuery,
                                          @Nullable MasterSecret masterSecret) {
    Cursor cursor = DatabaseFactory.getMessageDatabase(context).getConversation(threadId);
    if (cursor == null) {
      return false;
    }

    MessageDatabase.Reader reader = null;

    try {
      reader = DatabaseFactory.getMessageDatabase(context).readerFor(cursor, masterSecret);
      MessageRecord record;

      while ((record = reader.getNext()) != null) {
        if (record.getBody() != null && containsNormalized(record.getBody().getBody(), normalizedQuery)) {
          return true;
        }
      }

      return false;
    } finally {
      if (reader != null) {
        reader.close();
      } else {
        cursor.close();
      }
    }
  }

  private Cursor getThreadsByIds(@NonNull Set<Long> threadIds, boolean archivedView) {
    if (threadIds.isEmpty()) {
      return createEmptyThreadCursor();
    }

    SQLiteDatabase db = databaseHelper.getReadableDatabase();
    List<Long> ids = new ArrayList<>(threadIds);
    List<List<Long>> partitionedIds = partition(ids, 900);
    List<Cursor> cursors = new LinkedList<>();

    for (List<Long> chunk : partitionedIds) {
      StringBuilder selection = new StringBuilder();
      List<String> args = new LinkedList<>();

      selection.append(ARCHIVED).append(" = ?");
      args.add(archivedView ? "1" : "0");

      selection.append(" AND ").append(ID).append(" IN (");
      for (int i = 0; i < chunk.size(); i++) {
        if (i > 0) {
          selection.append(", ");
        }
        selection.append("?");
        args.add(String.valueOf(chunk.get(i)));
      }
      selection.append(")");

      Cursor cursor = db.query(
              TABLE_NAME,
              null,
              selection.toString(),
              args.toArray(new String[0]),
              null,
              null,
              CONVERSATION_LIST_SORT_ORDER
      );

      cursors.add(cursor);
    }

    Cursor cursor = cursors.size() > 1
            ? new MergeCursor(cursors.toArray(new Cursor[0]))
            : cursors.get(0);

    setNotifyConverationListListeners(cursor);
    return cursor;
  }

  public Cursor getConversationList() {
    SQLiteDatabase db = databaseHelper.getReadableDatabase();
    Cursor cursor = db.query(TABLE_NAME, null, ARCHIVED + " = ?", new String[]{"0"}, null, null,
            CONVERSATION_LIST_SORT_ORDER);

    setNotifyConverationListListeners(cursor);

    return cursor;
  }

  public Cursor getArchivedConversationList() {
    SQLiteDatabase db = databaseHelper.getReadableDatabase();
    Cursor cursor = db.query(TABLE_NAME, null, ARCHIVED + " = ?", new String[]{"1"}, null, null, DATE + " DESC");

    setNotifyConverationListListeners(cursor);

    return cursor;
  }

  public Cursor getDirectShareList() {
    SQLiteDatabase db = databaseHelper.getReadableDatabase();
    return db.query(TABLE_NAME, null, null, null, null, null, CONVERSATION_LIST_SORT_ORDER);
  }

  public int getArchivedConversationListCount() {
    SQLiteDatabase db = databaseHelper.getReadableDatabase();

    try (Cursor cursor = db.query(
            TABLE_NAME,
            new String[]{"COUNT(*)"},
            ARCHIVED + " = ?",
            new String[]{"1"},
            null,
            null,
            null
    )) {
      return cursor.moveToFirst() ? cursor.getInt(0) : 0;
    }
  }

  public void archiveConversation(long threadId) {
    SQLiteDatabase db = databaseHelper.getWritableDatabase();
    ContentValues contentValues = new ContentValues(2);
    contentValues.put(ARCHIVED, 1);
    contentValues.put(PINNED_ORDER, 0);

    db.update(TABLE_NAME, contentValues, ID_WHERE, new String[]{threadId + ""});
    notifyConversationListListeners();
  }

  public void archiveConversationAndMarkReadForAllTransports(long threadId) {
    SQLiteDatabase db = databaseHelper.getWritableDatabase();
    db.beginTransaction();
    try {
      ContentValues contentValues = new ContentValues(2);
      contentValues.put(ARCHIVED, 1);
      contentValues.put(PINNED_ORDER, 0);
      db.update(TABLE_NAME, contentValues, ID_WHERE, new String[]{String.valueOf(threadId)});

      markMessagesReadForAllTransports(db, threadId);
      db.setTransactionSuccessful();
    } finally {
      db.endTransaction();
    }

    notifyConversationListeners(threadId);
    notifyConversationListListeners();
  }

  public void pinConversations(@NonNull List<Long> threadIdsInDisplayOrder) {
    if (threadIdsInDisplayOrder.isEmpty()) return;

    SQLiteDatabase db = databaseHelper.getWritableDatabase();
    boolean changed = false;

    db.beginTransaction();
    try {
      Set<Long> unpinnedIds = getUnpinnedThreadIds(db, threadIdsInDisplayOrder);
      List<Long> orderedUnpinnedIds = new ArrayList<>();

      for (long threadId : threadIdsInDisplayOrder) {
        if (unpinnedIds.contains(threadId)) orderedUnpinnedIds.add(threadId);
      }

      if (!orderedUnpinnedIds.isEmpty()) {
        long maxPinnedOrder = getMaxPinnedOrder(db);
        int newPinnedCount = orderedUnpinnedIds.size();

        for (int i = 0; i < newPinnedCount; i++) {
          ContentValues values = new ContentValues(1);
          values.put(PINNED_ORDER, maxPinnedOrder + newPinnedCount - i);

          changed |= db.update(
                  TABLE_NAME,
                  values,
                  ID + " = ? AND " + ARCHIVED + " = 0 AND " + PINNED_ORDER + " = 0",
                  new String[]{String.valueOf(orderedUnpinnedIds.get(i))}
          ) > 0;
        }
      }

      db.setTransactionSuccessful();
    } finally {
      db.endTransaction();
    }

    if (changed) notifyConversationListListeners();
  }

  public void unpinConversations(@NonNull List<Long> threadIds) {
    if (threadIds.isEmpty()) return;

    SQLiteDatabase db = databaseHelper.getWritableDatabase();
    ContentValues values = new ContentValues(1);
    values.put(PINNED_ORDER, 0);
    boolean changed = false;

    db.beginTransaction();
    try {
      for (List<Long> chunk : partition(threadIds, 900)) {
        changed |= db.update(
                TABLE_NAME,
                values,
                buildIdSelection(chunk.size()) + " AND " + PINNED_ORDER + " > 0",
                toStringArray(chunk)
        ) > 0;
      }
      db.setTransactionSuccessful();
    } finally {
      db.endTransaction();
    }

    if (changed) notifyConversationListListeners();
  }

  private Set<Long> getUnpinnedThreadIds(@NonNull SQLiteDatabase db,
                                         @NonNull List<Long> threadIds) {
    Set<Long> result = new HashSet<>();

    for (List<Long> chunk : partition(threadIds, 900)) {
      try (Cursor cursor = db.query(
              TABLE_NAME,
              new String[]{ID},
              buildIdSelection(chunk.size()) + " AND " + ARCHIVED + " = 0 AND " + PINNED_ORDER + " = 0",
              toStringArray(chunk),
              null,
              null,
              null
      )) {
        while (cursor.moveToNext()) {
          result.add(cursor.getLong(cursor.getColumnIndexOrThrow(ID)));
        }
      }
    }

    return result;
  }

  private long getMaxPinnedOrder(@NonNull SQLiteDatabase db) {
    try (Cursor cursor = db.rawQuery(
            "SELECT MAX(" + PINNED_ORDER + ") FROM " + TABLE_NAME,
            null
    )) {
      return cursor.moveToFirst() && !cursor.isNull(0) ? cursor.getLong(0) : 0;
    }
  }

  private static String buildIdSelection(int count) {
    StringBuilder selection = new StringBuilder(ID).append(" IN (");
    for (int i = 0; i < count; i++) {
      if (i > 0) selection.append(", ");
      selection.append('?');
    }
    return selection.append(')').toString();
  }

  private static String[] toStringArray(@NonNull List<Long> values) {
    String[] result = new String[values.size()];
    for (int i = 0; i < values.size(); i++) {
      result[i] = String.valueOf(values.get(i));
    }
    return result;
  }

  public void unarchiveConversation(long threadId) {
    SQLiteDatabase db = databaseHelper.getWritableDatabase();
    ContentValues contentValues = new ContentValues(1);
    contentValues.put(ARCHIVED, 0);

    db.update(TABLE_NAME, contentValues, ID_WHERE, new String[]{threadId + ""});
    notifyConversationListListeners();
  }

  public void setLastSeen(long threadId) {
    SQLiteDatabase db = databaseHelper.getWritableDatabase();
    ContentValues contentValues = new ContentValues(1);
    contentValues.put(LAST_SEEN, System.currentTimeMillis());

    db.update(TABLE_NAME, contentValues, ID_WHERE, new String[]{String.valueOf(threadId)});
    notifyConversationListListeners();
  }

  public long getLastSeen(long threadId) {
    SQLiteDatabase db = databaseHelper.getReadableDatabase();

    try (Cursor cursor = db.query(
            TABLE_NAME,
            new String[]{LAST_SEEN},
            ID_WHERE,
            new String[]{String.valueOf(threadId)},
            null,
            null,
            null
    )) {
      return cursor.moveToFirst() ? cursor.getLong(0) : -1;
    }
  }

  public ConversationDeletionResult deleteConversation(long threadId) {
    return deleteConversations(Collections.singleton(threadId));
  }

  /** Deletes every transport and draft for the selected conversations as one database unit. */
  public ConversationDeletionResult deleteConversations(Set<Long> selectedConversations) {
    Set<Long> threadIds = new LinkedHashSet<>(selectedConversations);
    SQLiteDatabase db = databaseHelper.getWritableDatabase();
    db.beginTransaction();
    MmsDatabase.DeletionBatch mmsBatch;
    try {
      getSmsDatabaseForCurrentHelper().deleteThreads(db, threadIds);
      mmsBatch = getMmsDatabaseForCurrentHelper().deleteMessagesInThreads(db, threadIds);
      new DraftDatabase(context, databaseHelper).clearDrafts(db, threadIds);
      deleteThreads(db, threadIds);
      db.setTransactionSuccessful();
    } finally {
      db.endTransaction();
    }
    if (mmsBatch.deletedCount > 0) {
      DatabaseFactory.scheduleAttachmentCleanupIfOwned(context, databaseHelper);
    }
    notifyConversationListeners(threadIds);
    notifyConversationListListeners();
    return ConversationDeletionResult.DELETED;
  }

  /** Deletes all conversations and orphaned transport rows atomically. */
  public ConversationDeletionResult deleteAllConversations() {
    SQLiteDatabase db = databaseHelper.getWritableDatabase();
    db.beginTransaction();
    Set<Long> threadIds;
    MmsDatabase.DeletionBatch mmsBatch;
    try {
      threadIds = getAllConversationThreadIds(db);
      getSmsDatabaseForCurrentHelper().deleteAllThreads(db);
      mmsBatch = getMmsDatabaseForCurrentHelper().deleteAllMessages(db);
      new DraftDatabase(context, databaseHelper).clearAllDrafts(db);
      deleteAllThreads(db);
      db.setTransactionSuccessful();
    } finally {
      db.endTransaction();
    }
    if (mmsBatch.deletedCount > 0) {
      DatabaseFactory.scheduleAttachmentCleanupIfOwned(context, databaseHelper);
    }
    notifyConversationListeners(threadIds);
    notifyConversationListListeners();
    return ConversationDeletionResult.DELETED;
  }

  private Set<Long> getAllConversationThreadIds(SQLiteDatabase db) {
    Set<Long> threadIds = new LinkedHashSet<>();
    try (Cursor cursor = db.rawQuery("SELECT _id FROM thread UNION SELECT thread_id FROM sms " +
            "UNION SELECT thread_id FROM mms UNION SELECT thread_id FROM drafts", null)) {
      while (cursor.moveToNext()) threadIds.add(cursor.getLong(0));
    }
    return threadIds;
  }

  private void deleteThreads(SQLiteDatabase db, Set<Long> threadIds) {
    for (long threadId : threadIds) {
      db.delete(TABLE_NAME, ID_WHERE, new String[]{String.valueOf(threadId)});
    }
  }

  private void deleteAllThreads(SQLiteDatabase db) {
    db.delete(TABLE_NAME, null, null);
  }

  public enum ConversationDeletionResult {
    DELETED,
    BLOCKED_BY_MMS
  }

  public long getThreadIdIfExistsFor(Recipients recipients) {
    long[] recipientIds = getRecipientIds(recipients);
    String recipientsList = getRecipientsAsString(recipientIds);

    SQLiteDatabase db = databaseHelper.getReadableDatabase();
    String where = RECIPIENT_IDS + " = ?";
    String[] recipientsArg = new String[]{recipientsList};

    try (Cursor cursor = db.query(TABLE_NAME, new String[]{ID}, where, recipientsArg, null, null, null)) {
      return cursor.moveToFirst()
              ? cursor.getLong(cursor.getColumnIndexOrThrow(ID))
              : -1L;
    }
  }

  public long getThreadIdFor(Recipients recipients) {
    return getThreadIdFor(recipients, DistributionTypes.DEFAULT);
  }

  public long getThreadIdFor(Recipients recipients, int distributionType) {
    long[] recipientIds = getRecipientIds(recipients);
    String recipientsList = getRecipientsAsString(recipientIds);

    SQLiteDatabase db = databaseHelper.getReadableDatabase();
    String where = RECIPIENT_IDS + " = ?";
    String[] recipientsArg = new String[]{recipientsList};

    try (Cursor cursor = db.query(
            TABLE_NAME,
            new String[]{ID},
            where,
            recipientsArg,
            null,
            null,
            null
    )) {
      if (cursor.moveToFirst()) {
        return cursor.getLong(0);
      }
    }

    return createThreadForRecipients(
            recipientsList,
            recipientIds.length,
            distributionType
    );
  }

  @Nullable
  public Recipients getRecipientsForThreadId(long threadId) {
    SQLiteDatabase db = databaseHelper.getReadableDatabase();

    try (Cursor cursor = db.query(
            TABLE_NAME,
            null,
            ID + " = ?",
            new String[]{String.valueOf(threadId)},
            null,
            null,
            null
    )) {
      if (!cursor.moveToFirst()) {
        return null;
      }

      String recipientIds = cursor.getString(
              cursor.getColumnIndexOrThrow(RECIPIENT_IDS)
      );

      return RecipientFactory.getRecipientsForIds(
              context,
              recipientIds,
              false
      );
    }
  }

  public boolean update(long threadId, boolean unarchive) {
    MessageDatabase messageDatabase = new MessageDatabase(context, databaseHelper);
    MessageDatabase.UnifiedConversationMetadata metadata =
        messageDatabase.getUnifiedConversationMetadata(threadId);

    if (!metadata.hasMessages()) {
      deleteThread(threadId);
      notifyConversationListListeners();
      return true;
    }

    updateThread(threadId, metadata, unarchive);
    notifyConversationListListeners();
    return false;
  }

  public Reader readerFor(Cursor cursor, MasterCipher masterCipher) {
    return new Reader(cursor, masterCipher);
  }

  public interface ProgressListener {
    void onProgress(int complete, int total);
  }

  public static class DistributionTypes {
    public static final int BROADCAST = 1;
    public static final int DEFAULT = BROADCAST;
    public static final int ARCHIVE = 3;
  }

  public class Reader {

    private final Cursor cursor;
    private final MasterCipher masterCipher;

    public Reader(Cursor cursor, MasterCipher masterCipher) {
      this.cursor = cursor;
      this.masterCipher = masterCipher;
    }

    public ThreadRecord getNext() {
      if (cursor == null || !cursor.moveToNext()) {
        return null;
      }

      return getCurrent();
    }

    public ThreadRecord getCurrent() {
      long threadId = cursor.getLong(cursor.getColumnIndexOrThrow(ThreadDatabase.ID));
      String recipientId = cursor.getString(cursor.getColumnIndexOrThrow(ThreadDatabase.RECIPIENT_IDS));
      Recipients recipients = RecipientFactory.getRecipientsForIds(context, recipientId, true);

      DisplayRecord.Body body = getPlaintextBody(cursor);
      long date = cursor.getLong(cursor.getColumnIndexOrThrow(ThreadDatabase.DATE));
      long count = cursor.getLong(cursor.getColumnIndexOrThrow(ThreadDatabase.MESSAGE_COUNT));
      long read = cursor.getLong(cursor.getColumnIndexOrThrow(ThreadDatabase.READ));
      long type = cursor.getLong(cursor.getColumnIndexOrThrow(ThreadDatabase.SNIPPET_TYPE));
      int distributionType = cursor.getInt(cursor.getColumnIndexOrThrow(ThreadDatabase.TYPE));
      int archived = cursor.getInt(cursor.getColumnIndexOrThrow(ThreadDatabase.ARCHIVED));
      int status = cursor.getInt(cursor.getColumnIndexOrThrow(ThreadDatabase.STATUS));
      long lastSeen = cursor.getLong(cursor.getColumnIndexOrThrow(ThreadDatabase.LAST_SEEN));
      long pinnedOrder = cursor.getLong(cursor.getColumnIndexOrThrow(ThreadDatabase.PINNED_ORDER));
      Uri snippetUri = getSnippetUri(cursor);

      return new ThreadRecord(context, body, snippetUri, recipients, date, count, read == 1,
              threadId, status, type, distributionType, (archived != 0), lastSeen, pinnedOrder);
    }

    private DisplayRecord.Body getPlaintextBody(Cursor cursor) {
      try {
        long type = cursor.getLong(cursor.getColumnIndexOrThrow(ThreadDatabase.SNIPPET_TYPE));
        String body = cursor.getString(cursor.getColumnIndexOrThrow(SNIPPET));

        if (!TextUtils.isEmpty(body) && masterCipher != null && MessageColumns.Types.isSymmetricEncryption(type)) {
          return new DisplayRecord.Body(masterCipher.decryptBody(body), true);
        } else if (!TextUtils.isEmpty(body) && masterCipher == null && MessageColumns.Types.isSymmetricEncryption(type)) {
          return new DisplayRecord.Body(body, false);
        } else {
          return new DisplayRecord.Body(body, true);
        }
      } catch (InvalidMessageException e) {
        Log.w("ThreadDatabase", e);
        return new DisplayRecord.Body(context.getString(R.string.EncryptingSmsDatabase_error_decrypting_message), true);
      }
    }

    private @Nullable Uri getSnippetUri(Cursor cursor) {
      if (cursor.isNull(cursor.getColumnIndexOrThrow(ThreadDatabase.SNIPPET_URI))) {
        return null;
      }

      try {
        return Uri.parse(cursor.getString(cursor.getColumnIndexOrThrow(ThreadDatabase.SNIPPET_URI)));
      } catch (IllegalArgumentException e) {
        Log.w(TAG, e);
        return null;
      }
    }

    public void close() {
      cursor.close();
    }
  }
}
