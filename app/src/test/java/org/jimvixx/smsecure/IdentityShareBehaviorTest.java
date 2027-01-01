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

import android.graphics.Bitmap;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.ImageButton;
import android.view.View;
import org.mockito.ArgumentCaptor;
import java.io.File;
import android.content.res.Resources;
import android.util.DisplayMetrics;
import com.google.zxing.WriterException;
import com.google.zxing.qrcode.QRCodeWriter;
import org.jimvixx.smsecure.util.ViewUtil;
import org.mockito.MockedConstruction;
import org.whispersystems.libsignal.IdentityKey;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.mockito.MockedStatic;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HexFormat;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

/** Characterizes missing-identity and repeated share actions without Android storage. */
public class IdentityShareBehaviorTest {
  @Rule public final TemporaryFolder temporaryFolder = new TemporaryFolder();

  @Test public void missingIdentityClearsQrAndShowsMissingIdentity() throws Exception {
    BaseIdentityActivity activity = mock(BaseIdentityActivity.class, CALLS_REAL_METHODS);
    activity.identityFingerprint = mock(TextView.class);
    activity.identityTextCode = mock(TextView.class);
    activity.identityQr = mock(ImageView.class);
    activity.qrBitmap = mock(Bitmap.class);
    activity.copyFingerprint = mock(ImageButton.class);
    activity.shareFingerprint = mock(ImageButton.class);
    activity.copyTextCode = mock(ImageButton.class);
    activity.shareTextCode = mock(ImageButton.class);
    activity.shareQrImage = mock(ImageButton.class);
    Method render = BaseIdentityActivity.class.getDeclaredMethod("renderAndPopulateLocal");
    render.setAccessible(true);
    render.invoke(activity);
    assertNull(activity.qrBitmap);
    verify(activity.identityFingerprint).setText(R.string.IdentityActivity__you_do_not_have_an_identity_key);
    verify(activity.identityQr).setImageDrawable(null);
    verify(activity.copyFingerprint).setEnabled(false); verify(activity.shareFingerprint).setEnabled(false);
    verify(activity.copyTextCode).setEnabled(false); verify(activity.shareTextCode).setEnabled(false);
    verify(activity.shareQrImage).setEnabled(false);
  }

  @Test public void repeatedShareWithoutBitmapReportsFailureForEachClick() throws Exception {
    BaseIdentityActivity activity = mock(BaseIdentityActivity.class, CALLS_REAL_METHODS);
    doReturn(temporaryFolder.newFolder()).when(activity).getCacheDir();
    Toast toast = mock(Toast.class);
    try (MockedStatic<Toast> toasts = mockStatic(Toast.class)) {
      toasts.when(() -> Toast.makeText(activity, R.string.IdentityActivity__share_failed, Toast.LENGTH_LONG)).thenReturn(toast);
      activity.shareQrImage(); activity.shareQrImage();
      verify(toast, times(2)).show();
    }
  }
  @Test public void validRenderEnablesActionsAndRenderFailureDisablesOnlyQr() throws Exception {
    BaseIdentityActivity activity = mock(BaseIdentityActivity.class, CALLS_REAL_METHODS);
    activity.identityFingerprint = mock(TextView.class); activity.identityTextCode = mock(TextView.class);
    activity.identityQr = mock(ImageView.class); activity.copyFingerprint = mock(ImageButton.class);
    activity.shareFingerprint = mock(ImageButton.class); activity.copyTextCode = mock(ImageButton.class);
    activity.shareTextCode = mock(ImageButton.class); activity.shareQrImage = mock(ImageButton.class);
    IdentityKey identity = mock(IdentityKey.class); when(identity.serialize()).thenReturn(new byte[]{1, 2, 3});
    activity.localIdentityKey = identity;
    Resources resources = mock(Resources.class); DisplayMetrics metrics = mock(DisplayMetrics.class);
    metrics.widthPixels = 600; metrics.heightPixels = 800;
    doReturn(resources).when(activity).getResources(); when(resources.getDisplayMetrics()).thenReturn(metrics);
    Method render = BaseIdentityActivity.class.getDeclaredMethod("renderAndPopulateLocal"); render.setAccessible(true);
    Bitmap bitmap = mock(Bitmap.class); Toast toast = mock(Toast.class);
    try (MockedStatic<ViewUtil> view = mockStatic(ViewUtil.class);
         MockedStatic<Bitmap> bitmaps = mockStatic(Bitmap.class);
         MockedStatic<Toast> toasts = mockStatic(Toast.class)) {
      view.when(() -> ViewUtil.dpToPx(eq(resources), anyInt())).thenAnswer(i -> i.getArgument(1));
      bitmaps.when(() -> Bitmap.createBitmap(anyInt(), anyInt(), eq(Bitmap.Config.ARGB_8888))).thenReturn(bitmap);
      toasts.when(() -> Toast.makeText(activity, R.string.IdentityActivity__failed_to_render, Toast.LENGTH_LONG)).thenReturn(toast);
      render.invoke(activity);
      verify(activity.copyFingerprint).setEnabled(true); verify(activity.shareFingerprint).setEnabled(true);
      verify(activity.copyTextCode).setEnabled(true); verify(activity.shareTextCode).setEnabled(true);
      verify(activity.shareQrImage).setEnabled(true); assertSame(bitmap, activity.qrBitmap);
      try (MockedConstruction<QRCodeWriter> writers = mockConstruction(QRCodeWriter.class,
              (writer, context) -> when(writer.encode(anyString(), any(), anyInt(), anyInt())).thenThrow(new WriterException()))) {
        render.invoke(activity);
      }
      assertNull(activity.qrBitmap); verify(activity.shareQrImage).setEnabled(false);
      verify(activity.copyFingerprint, times(2)).setEnabled(true);
      verify(activity.copyTextCode, times(2)).setEnabled(true); verify(toast).show();
      render.invoke(activity);
      verify(activity.shareQrImage, times(2)).setEnabled(true);
    }
  }

  @Test public void boundQrActionStillReportsCacheWriteFailure() throws Exception {
    BaseIdentityActivity activity = mock(BaseIdentityActivity.class, CALLS_REAL_METHODS);
    activity.shareQrImage = mock(ImageButton.class); activity.qrBitmap = mock(Bitmap.class);
    File root = temporaryFolder.newFolder(); assertTrue(new File(root, "shared_qr").createNewFile());
    doReturn(root).when(activity).getCacheDir();
    Method bind = BaseIdentityActivity.class.getDeclaredMethod("bindBaseActions"); bind.setAccessible(true);
    bind.invoke(activity);
    ArgumentCaptor<View.OnClickListener> listener = ArgumentCaptor.forClass(View.OnClickListener.class);
    verify(activity.shareQrImage).setOnClickListener(listener.capture());
    Toast toast = mock(Toast.class);
    try (MockedStatic<Toast> toasts = mockStatic(Toast.class)) {
      toasts.when(() -> Toast.makeText(activity, R.string.IdentityActivity__share_failed, Toast.LENGTH_LONG)).thenReturn(toast);
      listener.getValue().onClick(activity.shareQrImage);
      verify(toast).show();
    }
  }

  private static final byte[] MANUAL_IDENTITY = HexFormat.of().parseHex(
          "05ffff0102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d");

  @Test public void manualBase64AcceptsLegacyGroupingAndWhitespace() throws Exception {
    Object parsed = parseManualIdentity("Bf_/:AQIDBAUG\u2003BwgJ-CgsM\fDQ4P\013EBESExQVFhcYGRobHB0=");
    assertEquals("BASE64", manualIdentityField(parsed, "detected").toString());
    assertEquals(true, manualIdentityField(parsed, "ok"));
    assertArrayEquals(MANUAL_IDENTITY, (byte[]) manualIdentityField(parsed, "bytes"));
  }

  @Test public void manualIdentityDetectsHexBeforeBase64() throws Exception {
    Object parsed = parseManualIdentity(
            "05ff:ff01-02030405060708090a0b0c0d0e0f\u2003101112131415161718191a1b1c1d");
    assertEquals("HEX", manualIdentityField(parsed, "detected").toString());
    assertEquals(true, manualIdentityField(parsed, "ok"));
    assertArrayEquals(MANUAL_IDENTITY, (byte[]) manualIdentityField(parsed, "bytes"));
  }

  @Test public void manualBase64RejectsIncompletePadding() throws Exception {
    Object parsed = parseManualIdentity("Bf//AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHw=");
    assertEquals("BASE64", manualIdentityField(parsed, "detected").toString());
    assertEquals(false, manualIdentityField(parsed, "ok"));
    assertEquals(R.string.IdentityActivity__invalid_base64, manualIdentityField(parsed, "errorRes"));
    assertNull(manualIdentityField(parsed, "bytes"));
  }

  private static Object parseManualIdentity(String input) throws Exception {
    VerifyIdentityActivity activity = mock(VerifyIdentityActivity.class, CALLS_REAL_METHODS);
    Method parser = VerifyIdentityActivity.class.getDeclaredMethod("parseHexOrBase64Identity", String.class);
    parser.setAccessible(true);
    return parser.invoke(activity, input);
  }

  private static Object manualIdentityField(Object result, String name) throws Exception {
    Field field = result.getClass().getDeclaredField(name);
    field.setAccessible(true);
    return field.get(result);
  }

}
