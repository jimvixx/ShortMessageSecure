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

import org.junit.Test;
import static org.junit.Assert.assertEquals;

public class SilenceRestoreConfirmationTest {
  @Test public void unchangedAssociationDoesNotPromiseClearedRoutes() {
    assertEquals(R.string.silence_restore_association_unchanged_confirmation,
        ImportExportFragment.silenceConfirmationMessage(false,false));
    assertEquals(R.string.silence_restore_association_confirmation,
        ImportExportFragment.silenceConfirmationMessage(false,true));
    assertEquals(R.string.silence_restore_ambiguous_warning,
        ImportExportFragment.silenceConfirmationMessage(true,false));
  }
  @Test public void lifecycleCancellationDoesNotUndoCommittedRestore() {
    java.util.concurrent.atomic.AtomicBoolean cancelled=new java.util.concurrent.atomic.AtomicBoolean();
    java.util.concurrent.atomic.AtomicBoolean committed=new java.util.concurrent.atomic.AtomicBoolean();
    org.junit.Assert.assertFalse(ImportExportFragment.cancelUnlessCommitted(cancelled,committed));
    org.junit.Assert.assertTrue(cancelled.get());
    cancelled.set(false); committed.set(true);
    org.junit.Assert.assertTrue(ImportExportFragment.cancelUnlessCommitted(cancelled,committed));
    org.junit.Assert.assertFalse(cancelled.get());
  }
}
