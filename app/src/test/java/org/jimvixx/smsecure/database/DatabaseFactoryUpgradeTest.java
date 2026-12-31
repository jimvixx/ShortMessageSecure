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

package org.jimvixx.smsecure.database;

import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import org.junit.Test;

import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

public class DatabaseFactoryUpgradeTest {

  @Test
  public void onUpgradePropagatesSqlFailureWithoutManagingTransaction() throws Exception {
    Class<?> helperClass = Class.forName(DatabaseFactory.class.getName() + "$DatabaseHelper");
    SQLiteOpenHelper helper = mock(helperClass.asSubclass(SQLiteOpenHelper.class));
    SQLiteDatabase database = mock(SQLiteDatabase.class);
    RuntimeException failure = new IllegalStateException("Injected execSQL failure");
    doThrow(failure).when(database).execSQL(anyString());
    doCallRealMethod().when(helper).onUpgrade(database, 1, 35);

    assertSame(failure, assertThrows(IllegalStateException.class,
        () -> helper.onUpgrade(database, 1, 35)));

    verify(database, never()).beginTransaction();
    verify(database, never()).setTransactionSuccessful();
    verify(database, never()).endTransaction();
  }
}
