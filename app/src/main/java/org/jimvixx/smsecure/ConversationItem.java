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

package org.jimvixx.smsecure;

import static org.jimvixx.smsecure.util.ThemeUtil.resolveThemeColor;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.PorterDuff;
import android.graphics.drawable.Drawable;
import android.text.TextUtils;
import android.text.format.Formatter;
import android.text.util.Linkify;
import android.util.AttributeSet;
import android.util.Patterns;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.core.graphics.drawable.DrawableCompat;

import org.jimvixx.smsecure.components.AlertView;
import org.jimvixx.smsecure.components.AvatarImageView;
import org.jimvixx.smsecure.components.DeliveryStatusView;
import org.jimvixx.smsecure.crypto.KeyExchangeInitiator;
import org.jimvixx.smsecure.crypto.MasterSecret;
import org.jimvixx.smsecure.database.DatabaseFactory;
import org.jimvixx.smsecure.database.MessageDatabase;
import org.jimvixx.smsecure.database.SmsDatabase;
import org.jimvixx.smsecure.database.model.MessageRecord;
import org.jimvixx.smsecure.logging.Log;
import org.jimvixx.smsecure.protocol.AutoInitiate;
import org.jimvixx.smsecure.recipients.Recipient;
import org.jimvixx.smsecure.recipients.RecipientFactory;
import org.jimvixx.smsecure.recipients.Recipients;
import org.jimvixx.smsecure.search.SearchHighlightUtil;
import org.jimvixx.smsecure.util.DateUtils;
import org.jimvixx.smsecure.util.TelephonyUtil;
import org.jimvixx.smsecure.util.Util;
import org.jimvixx.smsecure.util.dualsim.SubscriptionInfoCompat;
import org.jimvixx.smsecure.util.dualsim.SubscriptionManagerCompat;
import org.whispersystems.libsignal.util.guava.Optional;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * A view that displays an individual conversation item within a conversation thread.
 */
public class ConversationItem extends LinearLayout
        implements Recipient.RecipientModifiedListener,
        Recipients.RecipientsModifiedListener,
        BindableConversationItem {
  private static final String TAG = ConversationItem.class.getSimpleName();

  private static final Pattern XMPP_PATTERN =
          Pattern.compile("xmpp:[^ \t\n\"':,<>]+", Pattern.CASE_INSENSITIVE);

  private static final Pattern GEO_URI_PATTERN =
          Pattern.compile("geo:[-0-9.]+,[-0-9.]+[^ \t\n\"':]*", Pattern.CASE_INSENSITIVE);

  private static final Linkify.TransformFilter WEBURL_TRANSFORM = (matcher, url) -> {
    if (url == null) return null;

    String[] split = url.split(":", 2);
    if (split.length == 2) {
      return split[0].toLowerCase(Locale.ROOT) + ":" + split[1];
    } else {
      return "http://" + url;
    }
  };

  private final @NonNull Context context;
  private final PassthroughClickListener passthroughClickListener = new PassthroughClickListener();
  private final List<Bitmap> displayedMmsBitmaps = new ArrayList<>();
  private final View.OnLongClickListener textSelectionLongClickListener = view -> false;
  protected @Nullable View bodyBubble;
  private @Nullable MessageRecord messageRecord;
  private @Nullable MasterSecret masterSecret;
  private @Nullable Locale locale;
  private boolean groupThread;
  private @Nullable Recipient recipient;
  private @Nullable TextView bodyText;
  private @Nullable TextView dateText;
  private @Nullable TextView simInfoText;
  private @Nullable TextView indicatorText;
  private @Nullable TextView groupStatusText;
  private @Nullable ImageView secureImage;
  private @Nullable AvatarImageView contactPhoto;
  private @Nullable DeliveryStatusView deliveryStatusIndicator;
  private @Nullable ImageView attachmentIndicator;
  private @Nullable LinearLayout mmsImagePreviews;
  private @Nullable LinearLayout mmsAttachmentRows;
  private @Nullable MmsImageThumbnailLoader mmsImageThumbnailLoader;
  private @Nullable MmsImageThumbnailLoader.Request mmsImageLoadRequest;
  private long mmsImageBindingGeneration;
  private boolean pendingMmsImageLoad;
  private @Nullable AlertView alertView;
  private @NonNull Set<MessageRecord> batchSelected = new HashSet<>();
  private @Nullable Recipients conversationRecipients;
  // These are inflated from ViewStubs and must be nullable in Java.
  private int defaultBubbleColor;
  private long highlightedMessageId = -1;
  private String searchQuery = "";

  public ConversationItem(Context context) {
    this(context, null);
  }

  public ConversationItem(@NonNull Context context, AttributeSet attrs) {
    super(context, attrs);
    this.context = context;
  }

  @Override
  public void setOnClickListener(OnClickListener l) {
    super.setOnClickListener(new ClickListener(l));
  }

  @Override
  protected void onFinishInflate() {
    super.onFinishInflate();

    initializeAttributes();

    bodyText = findViewById(R.id.conversation_item_body);
    dateText = findViewById(R.id.conversation_item_date);
    simInfoText = findViewById(R.id.sim_info);
    indicatorText = findViewById(R.id.indicator_text);
    groupStatusText = findViewById(R.id.group_message_status);
    secureImage = findViewById(R.id.secure_indicator);
    deliveryStatusIndicator = findViewById(R.id.delivery_status);
    attachmentIndicator = findViewById(R.id.attachment_indicator);
    mmsImagePreviews = findViewById(R.id.mms_image_previews);
    mmsAttachmentRows = findViewById(R.id.mms_attachment_rows);
    alertView = findViewById(R.id.indicators_parent);
    contactPhoto = findViewById(R.id.contact_photo);
    bodyBubble = findViewById(R.id.body_bubble);
    mmsImageThumbnailLoader = new MmsImageThumbnailLoader(
            DatabaseFactory.getAttachmentDatabase(context), getResources().getDisplayMetrics());

    // Ensure ConversationItem always has its internal click routing.
    super.setOnClickListener(new ClickListener(null));


    if (bodyText != null) {
      bodyText.setOnLongClickListener(passthroughClickListener);
      bodyText.setOnClickListener(passthroughClickListener);
    }
  }

  private void initializeAttributes() {

    defaultBubbleColor = resolveThemeColor(
            context,
            R.attr.conversation_item_bubble_background_color);
  }

  @Override
  public void bind(@NonNull MasterSecret masterSecret,
                   @NonNull MessageRecord messageRecord,
                   @NonNull Locale locale,
                   @NonNull Set<MessageRecord> batchSelected,
                   @NonNull Recipients conversationRecipients) {
    clearSensitiveAttachmentPreviews();
    this.masterSecret = masterSecret;
    this.messageRecord = messageRecord;
    this.locale = locale;
    this.batchSelected = batchSelected;
    this.conversationRecipients = conversationRecipients;
    this.groupThread = !conversationRecipients.isSingleRecipient() || conversationRecipients.isGroupRecipient();
    this.recipient = messageRecord.getIndividualRecipient();

    if (this.recipient != null) this.recipient.addListener(this);
    this.conversationRecipients.addListener(this);

    setInteractionState(messageRecord);
    setBodyText(messageRecord);

    Recipient r = this.recipient;
    if (r != null) {
      setBubbleState(messageRecord);
      setContactPhoto(r);
      setGroupMessageStatus(messageRecord, r);
    }

    setStatusIcons(messageRecord);
    loadMmsImagePreviews(messageRecord);
    checkForAutoInitiate(messageRecord);
    setMinimumWidth();
    setSimInfo(messageRecord);
  }

  @Override
  public void unbind() {
    clearSensitiveAttachmentPreviews();
    if (recipient != null) {
      recipient.removeListener(this);
    }
    if (conversationRecipients != null) {
      conversationRecipients.removeListener(this);
    }
  }

  private void loadMmsImagePreviews(@NonNull MessageRecord record) {
    if (mmsImagePreviews == null || mmsImageThumbnailLoader == null || !record.isMms() ||
            record.isMmsNotification() || !record.hasAttachments()) return;

    mmsImagePreviews.setVisibility(View.VISIBLE);
    addImagePreview(null, true, -1, -1, -1);
    pendingMmsImageLoad = true;
    startPendingMmsImageLoad();
  }

  private void startPendingMmsImageLoad() {
    if (!pendingMmsImageLoad || !isAttachedToWindow() || messageRecord == null ||
            mmsImageThumbnailLoader == null) return;
    pendingMmsImageLoad = false;
    final MessageRecord record = messageRecord;
    final long generation = mmsImageBindingGeneration;
    mmsImageLoadRequest = mmsImageThumbnailLoader.load(record.getId(), masterSecret, result -> {
      if (generation != mmsImageBindingGeneration || messageRecord != record ||
              mmsImagePreviews == null) {
        result.close();
        return;
      }

      try (result) {
        clearImagePreviewViews();
        renderMmsAttachmentRows(record.getId(), result.attachments,
                result.additionalAttachmentCount, record.isOutgoing());
        for (MmsImageThumbnailLoader.ImagePreview preview : result.previews) {
          Bitmap bitmap = preview.takeBitmap();
          addImagePreview(bitmap, false, record.getId(), preview.partId, preview.uniqueId);
        }

        if (mmsImagePreviews != null) {
          mmsImagePreviews.setVisibility(result.previews.isEmpty() ? View.GONE : View.VISIBLE);
        }
        if (attachmentIndicator != null) {
          attachmentIndicator.setVisibility(result.hasOtherAttachments ? View.VISIBLE : View.GONE);
        }
      }
      mmsImageLoadRequest = null;
    });
  }

  @Override
  protected void onAttachedToWindow() {
    super.onAttachedToWindow();
    if (messageRecord != null && messageRecord.isMms() && messageRecord.hasAttachments() &&
            mmsImagePreviews != null && mmsImagePreviews.getVisibility() != View.VISIBLE) {
      mmsImagePreviews.setVisibility(View.VISIBLE);
      addImagePreview(null, true, -1, -1, -1);
      pendingMmsImageLoad = true;
    }
    startPendingMmsImageLoad();
  }

  @Override
  protected void onDetachedFromWindow() {
    clearSensitiveAttachmentPreviews();
    super.onDetachedFromWindow();
  }

  private void addImagePreview(@Nullable Bitmap bitmap, boolean loading, long mmsId,
                               long partId, long uniqueId) {
    if (mmsImagePreviews == null) {
      MmsImageThumbnailLoader.eraseAndRecycle(bitmap);
      return;
    }
    ImageView preview = new ImageView(context);
    float density = getResources().getDisplayMetrics().density;
    int width = Math.min(640, Math.max(1, Math.round(220f * density)));
    int height = Math.min(480, Math.max(1, Math.round(160f * density)));
    preview.setLayoutParams(new LinearLayout.LayoutParams(width, height));
    preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
    preview.setBackgroundResource(R.drawable.bg_mms_image_preview_placeholder);
    preview.setContentDescription(getContext().getString(loading
            ? R.string.conversation_item__image_preview_loading
            : R.string.MmsImageViewer__open_image));
    preview.setClickable(bitmap != null && mmsId > 0 && partId > 0);
    preview.setFocusable(false);
    preview.setOnClickListener(bitmap == null ? null : view -> {
      Intent intent = new Intent(context, MmsImageViewerActivity.class);
      intent.putExtra(MmsImageViewerActivity.EXTRA_MMS_ID, mmsId);
      intent.putExtra(MmsImageViewerActivity.EXTRA_PART_ID, partId);
      intent.putExtra(MmsImageViewerActivity.EXTRA_UNIQUE_ID, uniqueId);
      context.startActivity(intent);
    });
    preview.setOnLongClickListener(null);
    if (bitmap != null) {
      preview.setImageBitmap(bitmap);
      displayedMmsBitmaps.add(bitmap);
    }
    mmsImagePreviews.addView(preview);
  }

  private void clearImagePreviewViews() {
    if (mmsImagePreviews != null) {
      for (int i = 0; i < mmsImagePreviews.getChildCount(); i++) {
        View child = mmsImagePreviews.getChildAt(i);
        if (child instanceof ImageView imageView) imageView.setImageDrawable(null);
      }
      mmsImagePreviews.removeAllViews();
    }
    for (Bitmap bitmap : displayedMmsBitmaps) {
      MmsImageThumbnailLoader.eraseAndRecycle(bitmap);
    }
    displayedMmsBitmaps.clear();
  }

  private void renderMmsAttachmentRows(
          long mmsId,
          @NonNull List<MmsImageThumbnailLoader.AttachmentPreview> attachments,
          int additionalAttachmentCount,
          boolean outgoing) {
    if (mmsAttachmentRows == null) return;
    mmsAttachmentRows.removeAllViews();
    if (attachments.isEmpty() && additionalAttachmentCount <= 0) {
      mmsAttachmentRows.setVisibility(View.GONE);
      return;
    }

    int primaryColor = resolveThemeColor(context, outgoing
            ? R.attr.conversation_item_sent_text_primary_color
            : R.attr.conversation_item_received_text_primary_color);
    int secondaryColor = resolveThemeColor(context, outgoing
            ? R.attr.conversation_item_sent_text_secondary_color
            : R.attr.conversation_item_received_text_secondary_color);
    for (MmsImageThumbnailLoader.AttachmentPreview attachment : attachments) {
      LinearLayout row = new LinearLayout(context);
      row.setOrientation(LinearLayout.HORIZONTAL);
      row.setGravity(android.view.Gravity.CENTER_VERTICAL);
      row.setPadding(dp(6), dp(5), dp(6), dp(5));
      boolean playable = attachment.kind == MmsImageThumbnailLoader.AttachmentKind.AUDIO &&
              attachment.partId > 0 && attachment.uniqueId > 0 &&
              MmsAudioPlaybackLoader.isSupportedAudioType(attachment.contentType);
      row.setClickable(playable);
      row.setFocusable(playable);
      row.setLongClickable(false);
      row.setContentDescription(context.getString(playable
              ? R.string.MmsAudioPlayer__play_attachment
              : R.string.conversation_item__mms_attachment_unavailable));
      if (playable) {
        row.setOnClickListener(view -> {
          Intent intent = new Intent(context, MmsAudioPlayerActivity.class);
          intent.putExtra(MmsAudioPlayerActivity.EXTRA_MMS_ID, mmsId);
          intent.putExtra(MmsAudioPlayerActivity.EXTRA_PART_ID, attachment.partId);
          intent.putExtra(MmsAudioPlayerActivity.EXTRA_UNIQUE_ID, attachment.uniqueId);
          context.startActivity(intent);
        });
      }

      ImageView icon = new ImageView(context);
      icon.setImageResource(attachment.kind == MmsImageThumbnailLoader.AttachmentKind.AUDIO
              ? R.drawable.ic_volume_high
              : attachment.kind == MmsImageThumbnailLoader.AttachmentKind.VIDEO
              ? R.drawable.ic_video : R.drawable.ic_file_document);
      icon.setColorFilter(secondaryColor, PorterDuff.Mode.SRC_IN);
      LinearLayout.LayoutParams iconParams = new LinearLayout.LayoutParams(dp(28), dp(28));
      iconParams.setMarginEnd(dp(10));
      row.addView(icon, iconParams);

      LinearLayout labels = new LinearLayout(context);
      labels.setOrientation(LinearLayout.VERTICAL);
      TextView title = new TextView(context);
      title.setText(attachment.name == null ? categoryLabel(attachment.kind) : attachment.name);
      title.setTextColor(primaryColor);
      title.setTextSize(14);
      title.setMaxLines(1);
      title.setMaxWidth(dp(240));
      title.setEllipsize(android.text.TextUtils.TruncateAt.END);
      labels.addView(title, new LinearLayout.LayoutParams(
              LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));

      TextView details = new TextView(context);
      details.setTextColor(secondaryColor);
      details.setTextSize(12);
      details.setMaxLines(2);
      details.setMaxWidth(dp(240));
      details.setEllipsize(android.text.TextUtils.TruncateAt.END);
      details.setText(formatAttachmentDetails(attachment));
      labels.addView(details, new LinearLayout.LayoutParams(
              LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
      row.addView(labels, new LinearLayout.LayoutParams(
              LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
      mmsAttachmentRows.addView(row, new LinearLayout.LayoutParams(
              LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
    }

    if (additionalAttachmentCount > 0) {
      TextView additional = new TextView(context);
      additional.setText(context.getResources().getQuantityString(
              R.plurals.conversation_item__mms_attachment_additional_count,
              additionalAttachmentCount, additionalAttachmentCount));
      additional.setTextColor(secondaryColor);
      additional.setTextSize(12);
      additional.setMaxLines(1);
      additional.setClickable(false);
      additional.setFocusable(false);
      additional.setLongClickable(false);
      additional.setContentDescription(additional.getText());
      additional.setPadding(dp(6), dp(4), dp(6), dp(4));
      mmsAttachmentRows.addView(additional, new LinearLayout.LayoutParams(
              LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
    }
    mmsAttachmentRows.setVisibility(View.VISIBLE);
  }

  private String categoryLabel(MmsImageThumbnailLoader.AttachmentKind kind) {
    return context.getString(kind == MmsImageThumbnailLoader.AttachmentKind.AUDIO
            ? R.string.conversation_item__mms_attachment_audio
            : kind == MmsImageThumbnailLoader.AttachmentKind.VIDEO
            ? R.string.conversation_item__mms_attachment_video : R.string.conversation_item__mms_attachment_file);
  }

  private String formatAttachmentDetails(MmsImageThumbnailLoader.AttachmentPreview attachment) {
    StringBuilder details = new StringBuilder(categoryLabel(attachment.kind));
    if (!TextUtils.isEmpty(attachment.contentType))
      details.append(" · ").append(attachment.contentType);
    if (attachment.sizeBytes > 0) {
      details.append(" · ").append(Formatter.formatFileSize(context, attachment.sizeBytes));
    }
    int availabilityText = attachment.kind == MmsImageThumbnailLoader.AttachmentKind.AUDIO &&
            MmsAudioPlaybackLoader.isSupportedAudioType(attachment.contentType)
            ? R.string.MmsAudioPlayer__tap_to_play
            : R.string.conversation_item__mms_attachment_unavailable;
    details.append(" · ").append(context.getString(availabilityText));
    return details.toString();
  }

  private int dp(int value) {
    return Math.round(value * getResources().getDisplayMetrics().density);
  }

  void clearSensitiveAttachmentPreviews() {
    mmsImageBindingGeneration++;
    pendingMmsImageLoad = false;
    if (mmsImageLoadRequest != null) {
      mmsImageLoadRequest.cancel();
      mmsImageLoadRequest = null;
    }
    clearImagePreviewViews();
    if (mmsAttachmentRows != null) {
      mmsAttachmentRows.removeAllViews();
      mmsAttachmentRows.setVisibility(View.GONE);
    }
    if (mmsImagePreviews != null) mmsImagePreviews.setVisibility(View.GONE);
  }


  public @Nullable MessageRecord getMessageRecord() {
    return messageRecord;
  }

  private void setBubbleState(@NonNull MessageRecord messageRecord) {
    if (bodyBubble == null) return;

    final int bubbleColor;

    if (messageRecord.isOutgoing()) {
      bubbleColor = defaultBubbleColor;
    } else {
      Recipients recipients = conversationRecipients;
      if (recipients != null) {
        bubbleColor = recipients.getColor().toConversationColor(context);
      } else {
        bubbleColor = defaultBubbleColor;
      }
    }

    Drawable bg = bodyBubble.getBackground();
    if (bg == null) return;

    bg = DrawableCompat.wrap(bg).mutate();
    DrawableCompat.setTint(bg, bubbleColor);
    DrawableCompat.setTintMode(bg, PorterDuff.Mode.SRC_IN);
    bodyBubble.setBackground(bg);
  }

  private void setInteractionState(@NonNull MessageRecord messageRecord) {
    setSelected(batchSelected.contains(messageRecord));
  }

  private void setBodyText(@NonNull MessageRecord messageRecord) {
    if (bodyText == null) return;

    bodyText.setTextIsSelectable(false);
    bodyText.setClickable(false);
    bodyText.setFocusable(false);

    CharSequence displayBody = messageRecord.getDisplayBody();
    if (messageRecord.getId() == highlightedMessageId && !TextUtils.isEmpty(searchQuery)) {
      int accent = resolveThemeColor(getContext(), R.attr.appColorAccent);
      bodyText.setText(SearchHighlightUtil.highlight(displayBody, searchQuery, accent));
    } else {
      bodyText.setText(displayBody);
    }
    bodyText.setVisibility(View.VISIBLE);
    linkifyBodyText();

    if (batchSelected.contains(messageRecord)) {
      bodyText.setOnClickListener(null);
      bodyText.setOnLongClickListener(textSelectionLongClickListener);
      bodyText.setTextIsSelectable(true);
    } else {
      bodyText.setOnClickListener(passthroughClickListener);
      bodyText.setOnLongClickListener(passthroughClickListener);
    }
  }

  private void linkifyBodyText() {
    if (bodyText == null) return;

    if (batchSelected.isEmpty()) {
      Linkify.addLinks(bodyText, XMPP_PATTERN, "xmpp:");
      Linkify.addLinks(bodyText, GEO_URI_PATTERN, "geo:");

      // Linkify.ALL conflicts with custom patterns; rebuild patterns manually.
      Linkify.addLinks(bodyText, Patterns.WEB_URL, null, Linkify.sUrlMatchFilter, WEBURL_TRANSFORM);
      Linkify.addLinks(bodyText, Patterns.EMAIL_ADDRESS, "mailto:");
      Linkify.addLinks(bodyText, Patterns.PHONE, "tel:");
    } else {
      bodyText.setAutoLinkMask(0);
    }
  }

  public void setSearchHighlight(long messageId, @NonNull String query) {
    this.highlightedMessageId = messageId;
    this.searchQuery = query;
  }

  private void setContactPhoto(@NonNull Recipient recipient) {
    if (messageRecord != null && !messageRecord.isOutgoing()) {
      setContactPhotoForRecipient(recipient);
    }
  }

  private void setStatusIcons(@NonNull MessageRecord messageRecord) {
    if (indicatorText != null) indicatorText.setVisibility(View.GONE);
    if (attachmentIndicator != null) {
      attachmentIndicator.setVisibility(messageRecord.hasAttachments() ? View.VISIBLE : View.GONE);
    }

    if (secureImage != null) {
      secureImage.setVisibility(messageRecord.isSecure() ? View.VISIBLE : View.GONE);
    }

    if (dateText != null && locale != null) {
      dateText.setText(DateUtils.getExtendedRelativeTimeSpanString(getContext(), locale, messageRecord.getTimestamp()));
    }

    if (messageRecord.isFailed()) {
      setFailedStatusIcons();
    } else {
      if (alertView != null) alertView.setNone();

      if (deliveryStatusIndicator != null) {
        if (!messageRecord.isOutgoing()) deliveryStatusIndicator.setNone();
        else if (messageRecord.isPending()) deliveryStatusIndicator.setPending();
        else if (messageRecord.isDelivered()) deliveryStatusIndicator.setDelivered();
        else deliveryStatusIndicator.setSent();
      }
    }
  }

  private void setSimInfo(@NonNull MessageRecord messageRecord) {
    if (simInfoText == null) return;

    SubscriptionManagerCompat subscriptionManager = SubscriptionManagerCompat.from(context);

    if (subscriptionManager.getActiveSubscriptionInfoList().size() < 2) {
      simInfoText.setVisibility(View.GONE);
    } else {
      Optional<SubscriptionInfoCompat> subscriptionInfo =
              subscriptionManager.getActiveSubscriptionInfo(messageRecord.getSubscriptionId());

      if (subscriptionInfo.isPresent()) {
        simInfoText.setText(getContext().getString(R.string.ConversationItem_via_s, subscriptionInfo.get().getDisplayName()));
        simInfoText.setVisibility(View.VISIBLE);
      } else {
        simInfoText.setVisibility(View.GONE);
      }
    }
  }

  public void hideClickForDetails() {
    if (indicatorText != null) indicatorText.setVisibility(View.GONE);
  }

  private void setFailedStatusIcons() {
    if (alertView != null) alertView.setFailed();
    if (deliveryStatusIndicator != null) deliveryStatusIndicator.setNone();
    if (dateText != null) dateText.setText(R.string.ConversationItem_error_not_delivered);

    if (messageRecord != null && !messageRecord.isMms() &&
            messageRecord.isOutgoing() && indicatorText != null) {
      indicatorText.setText(R.string.ConversationItem_click_for_details);
      indicatorText.setVisibility(View.VISIBLE);
    }
  }

  private void setMinimumWidth() {
    if (indicatorText == null || bodyBubble == null) return;

    if (indicatorText.getVisibility() == View.VISIBLE && indicatorText.getText() != null) {
      final float density = getResources().getDisplayMetrics().density;
      bodyBubble.setMinimumWidth(indicatorText.getText().length() * (int) (6.5f * density) + (int) (22.0f * density));
    } else {
      bodyBubble.setMinimumWidth(0);
    }
  }

  private boolean shouldInterceptClicks(@NonNull MessageRecord messageRecord) {
    return batchSelected.isEmpty() &&
            ((messageRecord.isFailed()) ||
                    shouldInterceptKeyExchangeMessage(messageRecord));
  }

  private boolean shouldInterceptKeyExchangeMessage(@NonNull MessageRecord keyExchangeMessage) {
    return keyExchangeMessage.isKeyExchange() &&
            !keyExchangeMessage.isProcessedKeyExchange() &&
            !keyExchangeMessage.isOutgoing();
  }

  private void setGroupMessageStatus(@NonNull MessageRecord messageRecord, @NonNull Recipient recipient) {
    if (groupStatusText == null) return;

    if (groupThread && !messageRecord.isOutgoing()) {
      groupStatusText.setText(recipient.toShortString());
      groupStatusText.setVisibility(View.VISIBLE);
    } else {
      groupStatusText.setVisibility(View.GONE);
    }
  }

  private void checkForAutoInitiate(@NonNull MessageRecord messageRecord) {
    if (!messageRecord.isMms() &&
            !messageRecord.isOutgoing() &&
            messageRecord.getRecipients().isSingleRecipient() &&
            !messageRecord.isSecure()) {
      final Recipients recipients = messageRecord.getRecipients();

      Recipient recipient = recipients.getPrimaryRecipient();
      String body = messageRecord.getBody().getBody();
      long threadId = messageRecord.getThreadId();

      if (!groupThread && !TelephonyUtil.isMyPhoneNumber(
              context, recipient.getNumber()) &&
              AutoInitiate.isValidAutoInitiateSituation(
                      context, masterSecret, recipient, body, threadId)) {
        AutoInitiate.exemptThread(context, threadId);

        AlertDialog.Builder builder = new AlertDialog.Builder(context);
        builder.setTitle(R.string.ConversationActivity_initiate_secure_session_question);
        builder.setMessage(R.string.ConversationActivity_detected_smsecure_initiate_session_question);
        builder.setIconAttribute(R.attr.dialog_info_icon);
        builder.setCancelable(true);
        builder.setNegativeButton(R.string.No, null);
        builder.setPositiveButton(R.string.Yes, (dialog, which) -> KeyExchangeInitiator.initiate(context, masterSecret, recipients, true));
        builder.show();
      }
    }
  }

  private void setContactPhotoForRecipient(@NonNull Recipient recipient) {
    if (contactPhoto == null) return;
    contactPhoto.setAvatar(recipient, true);
    contactPhoto.setVisibility(View.VISIBLE);
  }

  private void handleKeyExchangeClicked() {
    if (masterSecret == null || messageRecord == null) {
      Log.w(TAG, "handleKeyExchangeClicked() called with null state");
      return;
    }
    new ReceiveKeyDialog(context, masterSecret, messageRecord).show();
  }

  private void handleLegacyKeyExchangeClicked() {
    if (recipient == null || messageRecord == null) return;

    KeyExchangeInitiator.initiate(context,
            masterSecret,
            RecipientFactory.getRecipientsFor(context, recipient, false),
            false,
            messageRecord.getSubscriptionId());

    SmsDatabase smsDatabase = DatabaseFactory.getSmsDatabase(context);
    smsDatabase.markAsProcessedKeyExchange(messageRecord.getId());
  }

  @Override
  public void onModified(final Recipient recipient) {
    Util.runOnMain(() -> {
      MessageRecord mr = messageRecord;
      if (mr == null) return;

      setBubbleState(mr);
      setContactPhoto(recipient);
      setGroupMessageStatus(mr, recipient);
    });
  }

  @Override
  public void onModified(final Recipients recipients) {
  }


  private class PassthroughClickListener implements View.OnLongClickListener, View.OnClickListener {

    @Override
    public boolean onLongClick(View v) {
      performLongClick();
      return true;
    }

    @Override
    public void onClick(View v) {
      performClick();
    }
  }

  private class ClickListener implements View.OnClickListener {
    private final @Nullable OnClickListener parent;

    public ClickListener(@Nullable OnClickListener parent) {
      this.parent = parent;
    }

    @Override
    public void onClick(View v) {
      if (messageRecord == null || messageRecord.isMms()) return;

      if (!shouldInterceptClicks(messageRecord) && parent != null) {
        parent.onClick(v);
        return;
      }

      if (messageRecord.isFailed()) {
        Intent intent = new Intent(context, MessageDetailsActivity.class);
        intent.putExtra(MessageDetailsActivity.MASTER_SECRET_EXTRA, masterSecret);
        intent.putExtra(MessageDetailsActivity.MESSAGE_ID_EXTRA, messageRecord.getId());
        intent.putExtra(MessageDetailsActivity.THREAD_ID_EXTRA, messageRecord.getThreadId());
        intent.putExtra(MessageDetailsActivity.TYPE_EXTRA, MessageDatabase.SMS_TRANSPORT);

        Recipients recipients = conversationRecipients;
        if (recipients != null) {
          intent.putExtra(MessageDetailsActivity.RECIPIENTS_IDS_EXTRA, recipients.getIds());
        }

        context.startActivity(intent);

      } else if (messageRecord.isKeyExchange() &&
              !messageRecord.isOutgoing() &&
              !messageRecord.isProcessedKeyExchange() &&
              !messageRecord.isStaleKeyExchange() &&
              !messageRecord.isLegacyMessage()) {
        handleKeyExchangeClicked();

      } else if (shouldInterceptKeyExchangeMessage(messageRecord)) {
        handleLegacyKeyExchangeClicked();
      }
    }
  }
}
