/*
 * Copyright (C) 2013 Open Whisper Systems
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

import android.os.Bundle;
import android.view.MenuItem;

import androidx.annotation.NonNull;
import androidx.appcompat.app.ActionBar;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.widget.Toolbar;
import androidx.fragment.app.Fragment;

import org.jimvixx.smsecure.logsubmit.SubmitLogFragment;

public class LogSubmitActivity extends BaseActionBarActivity {
  private static final String STATE_CONSENT = "diagnostic_consent";
  private boolean consentGranted;
  private AlertDialog consentDialog;

  /** Used only by the local instrumentation UI test to avoid any network upload. */
  public static final String EXTRA_SKIP_LOG_UPLOAD =
          "org.jimvixx.smsecure.extra.SKIP_LOG_UPLOAD";

  @Override
  protected void onCreate(Bundle icicle) {
    // Fragment restoration can advance during super.onCreate; establish the gate first.
    consentGranted=icicle != null && icicle.getBoolean(STATE_CONSENT,false);
    super.onCreate(icicle);
    setContentView(R.layout.log_submit_activity);

    initializeToolbar();

    Fragment restored=getSupportFragmentManager().findFragmentById(R.id.fragment_container);
    boolean skipUpload=getIntent().getBooleanExtra(EXTRA_SKIP_LOG_UPLOAD,false);
    Bundle arguments=restored == null ? null : restored.getArguments();
    // A skip-upload launch must not adopt a restored fragment that could auto-start.
    boolean restoredSafe=!skipUpload || (arguments != null && !arguments.getBoolean("auto_start",true));
    consentGranted=consentGranted && restored instanceof SubmitLogFragment && restoredSafe;
    if (!consentGranted) {
      // Remove an ambiguous restored fragment before it can create its view and start collection.
      if (restored != null) getSupportFragmentManager().beginTransaction().remove(restored).commitNow();
      consentDialog=new AlertDialog.Builder(this)
          .setTitle(R.string.AndroidManifest__log_submit)
          .setMessage(R.string.log_submit__consent_disclosure)
          .setPositiveButton(R.string.Send,(dialog,which) -> {
            if (getSupportFragmentManager().isStateSaved()) { finish(); return; }
            if (getSupportFragmentManager().findFragmentById(R.id.fragment_container) != null) return;
            consentGranted=true;
            try {
              getSupportFragmentManager().beginTransaction().replace(R.id.fragment_container,
                  SubmitLogFragment.newInstance(!skipUpload)).commitNow();
            } catch (RuntimeException e) {
              consentGranted=false;
              throw e;
            }
          })
          .setNegativeButton(R.string.Cancel,(dialog,which) -> finish())
          .setOnCancelListener(dialog -> finish()).show();
    }
  }

  /** Fragment lifecycle may run while activity state is being restored. */
  public boolean mayStartDiagnosticCollection() {
    return consentGranted && !getIntent().getBooleanExtra(EXTRA_SKIP_LOG_UPLOAD,false);
  }

  @Override protected void onSaveInstanceState(@NonNull Bundle outState) {
    outState.putBoolean(STATE_CONSENT,consentGranted &&
        getSupportFragmentManager().findFragmentById(R.id.fragment_container) instanceof SubmitLogFragment);
    super.onSaveInstanceState(outState);
  }

  private void initializeToolbar() {
    Toolbar toolbar = findViewById(R.id.toolbar);
    if (toolbar == null) return;

    setSupportActionBar(toolbar);

    ActionBar ab = getSupportActionBar();
    if (ab != null) {
      ab.setDisplayHomeAsUpEnabled(true);
      ab.setDisplayShowHomeEnabled(true);
    }
  }

  @Override
  public boolean onOptionsItemSelected(@NonNull MenuItem item) {
    if (item.getItemId() == android.R.id.home) {
      finish();
      return true;
    }
    return super.onOptionsItemSelected(item);
  }

}
