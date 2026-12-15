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

package org.jimvixx.smsecure.logsubmit;

import android.content.Intent;
import android.widget.TextView;
import android.widget.EditText;
import android.view.View;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.appcompat.app.AlertDialog;
import org.jimvixx.smsecure.LogSubmitActivity;
import org.jimvixx.smsecure.R;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

/** UI instrumentation uses synthetic collection and upload callbacks, never real diagnostics or network upload. */
@RunWith(AndroidJUnit4.class)
public class SubmitLogDeviceTest {
  private static final AtomicInteger restoredCollections=new AtomicInteger(), restoredUploads=new AtomicInteger();
  private static final java.util.concurrent.atomic.AtomicBoolean restoredStarted=new java.util.concurrent.atomic.AtomicBoolean();

  public static class CompletionProbeFragment extends SubmitLogFragment {
    final java.util.concurrent.CountDownLatch viewCreated=new java.util.concurrent.CountDownLatch(1);
    @Override public void onViewCreated(View view, android.os.Bundle state) {
      super.onViewCreated(view,state);
      viewCreated.countDown();
    }
  }

  /** Reinstalls a synthetic model even if FragmentManager recreates this fragment. */
  public static class FakeRestoredFragment extends SubmitLogFragment {
    @Override public void onViewCreated(View view, android.os.Bundle state) {
      SubmitLogViewModel model=new androidx.lifecycle.ViewModelProvider(this,new androidx.lifecycle.ViewModelProvider.Factory() {
        @Override public <T extends androidx.lifecycle.ViewModel> T create(Class<T> type) {
          return type.cast(new SubmitLogViewModel(requireActivity().getApplication(),new androidx.lifecycle.SavedStateHandle(),
              () -> { restoredCollections.incrementAndGet(); return "synthetic"; },
              value -> { restoredUploads.incrementAndGet(); return LogUploadResult.success("synthetic","id","key",1); },
              () -> true));
        }
      }).get(SubmitLogViewModel.class);
      super.onViewCreated(view,state);
      try {
        java.lang.reflect.Field started=SubmitLogViewModel.class.getDeclaredField("started");
        started.setAccessible(true);
        if (started.getBoolean(model)) restoredStarted.set(true);
      } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
    }
  }
  private static AlertDialog consentDialog(LogSubmitActivity activity) {
    try {
      java.lang.reflect.Field field=LogSubmitActivity.class.getDeclaredField("consentDialog");
      field.setAccessible(true);
      return (AlertDialog)field.get(activity);
    } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
  }

  private static java.util.concurrent.CountDownLatch observeDestruction(ActivityScenario<LogSubmitActivity> scenario) {
    java.util.concurrent.CountDownLatch destroyed=new java.util.concurrent.CountDownLatch(1);
    scenario.onActivity(activity -> activity.getLifecycle().addObserver((androidx.lifecycle.LifecycleEventObserver)
        (source,event) -> {
          // Allow the enclosing onDestroy dispatch and ActivityScenario's lifecycle update to finish.
          if (event == androidx.lifecycle.Lifecycle.Event.ON_DESTROY)
            new android.os.Handler(android.os.Looper.getMainLooper()).post(destroyed::countDown);
        }));
    return destroyed;
  }

  private static void assertDestroyed(ActivityScenario<LogSubmitActivity> scenario,
                                      java.util.concurrent.CountDownLatch destroyed) throws InterruptedException {
    assertTrue("Activity did not reach onDestroy",destroyed.await(10,java.util.concurrent.TimeUnit.SECONDS));
    assertEquals(androidx.lifecycle.Lifecycle.State.DESTROYED,scenario.getState());
  }

  private static void awaitSignal(String label, java.util.concurrent.CountDownLatch latch,
                                  AtomicReference<Throwable> error) throws Exception {
    assertTrue(label,latch.await(5,java.util.concurrent.TimeUnit.SECONDS));
    if (error.get() != null) throw new AssertionError(label,error.get());
  }

  private static void unregister(androidx.fragment.app.FragmentManager manager,
                                 androidx.fragment.app.FragmentManager.FragmentLifecycleCallbacks callback) throws Exception {
    if (manager == null || callback == null) return;
    java.util.concurrent.CountDownLatch done=new java.util.concurrent.CountDownLatch(1);
    AtomicReference<Throwable> error=new AtomicReference<>();
    assertTrue(new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
      try { manager.unregisterFragmentLifecycleCallbacks(callback); }
      catch (Throwable t) { error.set(t); } finally { done.countDown(); }
    }));
    awaitSignal("Unregister callback",done,error);
  }

  @Test public void autoStartFragmentCannotCollectWithoutConsentOrInSkipMode() throws Exception {
    for (boolean skip : new boolean[]{false,true}) {
      AtomicInteger collections=new AtomicInteger(), uploads=new AtomicInteger();
      Intent intent=new Intent(InstrumentationRegistry.getInstrumentation().getTargetContext(),LogSubmitActivity.class)
          .putExtra(LogSubmitActivity.EXTRA_SKIP_LOG_UPLOAD,skip);
      ActivityScenario<LogSubmitActivity> scenario=ActivityScenario.launch(intent);
      AtomicReference<LogSubmitActivity> activity=new AtomicReference<>();
      AtomicReference<AlertDialog> consent=new AtomicReference<>();
      AtomicReference<CompletionProbeFragment> observed=new AtomicReference<>();
      java.util.concurrent.CountDownLatch destroyed=new java.util.concurrent.CountDownLatch(1);
      Throwable failure=null;
      try {
        scenario.onActivity(a -> {
          activity.set(a);
          consent.set(consentDialog(a));
          a.getLifecycle().addObserver((androidx.lifecycle.LifecycleEventObserver) (source,event) -> {
            if (event == androidx.lifecycle.Lifecycle.Event.ON_DESTROY)
              new android.os.Handler(android.os.Looper.getMainLooper()).post(destroyed::countDown);
          });
          if (skip) {
            try {
              java.lang.reflect.Field field=LogSubmitActivity.class.getDeclaredField("consentGranted");
              field.setAccessible(true); field.setBoolean(a,true);
            } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
          }
          CompletionProbeFragment fragment=new CompletionProbeFragment();
          android.os.Bundle arguments=new android.os.Bundle(); arguments.putBoolean("auto_start",true);
          fragment.setArguments(arguments); observed.set(fragment);
          a.getSupportFragmentManager().beginTransaction().add(R.id.fragment_container,fragment)
              .setMaxLifecycle(fragment,androidx.lifecycle.Lifecycle.State.CREATED).commitNow();
          SubmitLogViewModel fake=new SubmitLogViewModel(a.getApplication(),new androidx.lifecycle.SavedStateHandle(),
              () -> { collections.incrementAndGet(); return "synthetic"; },
              value -> { uploads.incrementAndGet(); return LogUploadResult.success("synthetic","id","key",1); },
              () -> true);
          new androidx.lifecycle.ViewModelProvider(fragment,new androidx.lifecycle.ViewModelProvider.Factory() {
            @Override public <T extends androidx.lifecycle.ViewModel> T create(Class<T> type) { return type.cast(fake); }
          }).get(SubmitLogViewModel.class);
          a.getSupportFragmentManager().beginTransaction()
              .setMaxLifecycle(fragment,androidx.lifecycle.Lifecycle.State.RESUMED).commitNow();
          assertSame(fake,new androidx.lifecycle.ViewModelProvider(fragment).get(SubmitLogViewModel.class));
          try {
            java.lang.reflect.Field started=SubmitLogViewModel.class.getDeclaredField("started");
            started.setAccessible(true); assertFalse(started.getBoolean(fake));
          } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
        });
        assertTrue("Fragment view did not complete",observed.get().viewCreated.await(5,java.util.concurrent.TimeUnit.SECONDS));
        assertEquals(0,collections.get()); assertEquals(0,uploads.get());
      } catch (Throwable error) { failure=error; }
      try {
        java.util.concurrent.CountDownLatch cleanupDone=new java.util.concurrent.CountDownLatch(1);
        AtomicReference<Throwable> cleanupError=new AtomicReference<>();
        boolean posted=new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
          try {
            LogSubmitActivity a=activity.get(); CompletionProbeFragment fragment=observed.get();
            assertNotNull("Activity unavailable for cleanup",a);
            assertFalse("Activity already finishing",a.isFinishing());
            if (fragment != null && fragment.isAdded()) {
              assertSame(fragment,a.getSupportFragmentManager().findFragmentById(R.id.fragment_container));
              a.getSupportFragmentManager().beginTransaction().remove(fragment).commitNow();
            }
            AlertDialog dialog=consent.get();
            assertNotNull("Consent dialog unavailable",dialog); assertTrue("Consent dialog not showing",dialog.isShowing());
            android.widget.Button cancel=dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
            assertNotNull("Cancel button unavailable",cancel); assertTrue("Cancel button disabled",cancel.isEnabled());
            assertTrue("Cancel button rejected click",cancel.performClick());
          } catch (Throwable error) { cleanupError.set(error); }
          finally { cleanupDone.countDown(); }
        });
        assertTrue("Cleanup was not posted",posted);
        assertTrue("Main-thread cleanup did not complete",cleanupDone.await(5,java.util.concurrent.TimeUnit.SECONDS));
        if (cleanupError.get() != null) throw new AssertionError("Main-thread cleanup failed",cleanupError.get());
        assertTrue("Activity did not reach onDestroy",destroyed.await(10,java.util.concurrent.TimeUnit.SECONDS));
        assertEquals(androidx.lifecycle.Lifecycle.State.DESTROYED,scenario.getState());
      } catch (Throwable error) {
        if (failure == null) failure=error; else failure.addSuppressed(error);
      }
      try {
        scenario.close();
      } catch (Throwable error) {
        if (failure == null) failure=error; else failure.addSuppressed(error);
      }
      if (failure instanceof Exception) throw (Exception)failure;
      if (failure instanceof Error) throw (Error)failure;
      if (failure != null) throw new AssertionError(failure);
    }
  }

  @Test public void consentIsRequiredAcrossRecreationAndCancellation() throws Exception {
    Intent intent=new Intent(InstrumentationRegistry.getInstrumentation().getTargetContext(),LogSubmitActivity.class)
        .putExtra(LogSubmitActivity.EXTRA_SKIP_LOG_UPLOAD,true);
    try (ActivityScenario<LogSubmitActivity> scenario=ActivityScenario.launch(intent)) {
      scenario.onActivity(a -> {
        assertNull(a.getSupportFragmentManager().findFragmentById(R.id.fragment_container));
        assertTrue(consentDialog(a).isShowing());
        assertEquals(a.getString(R.string.log_submit__consent_disclosure),
            ((TextView)consentDialog(a).findViewById(android.R.id.message)).getText().toString());
      });
      scenario.recreate();
      java.util.concurrent.CountDownLatch destroyed=observeDestruction(scenario);
      scenario.onActivity(a -> {
        assertNull(a.getSupportFragmentManager().findFragmentById(R.id.fragment_container));
        assertTrue(consentDialog(a).isShowing());
        consentDialog(a).cancel();
        assertNull(a.getSupportFragmentManager().findFragmentById(R.id.fragment_container));
      });
      assertDestroyed(scenario,destroyed);
    }
  }

  @Test public void missingRestoredFragmentRequiresConsentAgain() throws Exception {
    Intent intent=new Intent(InstrumentationRegistry.getInstrumentation().getTargetContext(),LogSubmitActivity.class)
        .putExtra(LogSubmitActivity.EXTRA_SKIP_LOG_UPLOAD,true);
    try (ActivityScenario<LogSubmitActivity> scenario=ActivityScenario.launch(intent)) {
      java.util.concurrent.CountDownLatch removed=new java.util.concurrent.CountDownLatch(1);
      AtomicReference<Throwable> error=new AtomicReference<>();
      AtomicReference<androidx.fragment.app.FragmentManager> managerRef=new AtomicReference<>();
      AtomicReference<androidx.fragment.app.FragmentManager.FragmentLifecycleCallbacks> callbackRef=new AtomicReference<>();
      try (AutoCloseable cleanup=() -> unregister(managerRef.get(),callbackRef.get())) {
        scenario.onActivity(a -> {
          androidx.fragment.app.FragmentManager manager=a.getSupportFragmentManager(); managerRef.set(manager);
          androidx.fragment.app.FragmentManager.FragmentLifecycleCallbacks callback=new androidx.fragment.app.FragmentManager.FragmentLifecycleCallbacks() {
            @Override public void onFragmentViewCreated(androidx.fragment.app.FragmentManager fm, androidx.fragment.app.Fragment fragment, View view, android.os.Bundle state) {
              if (!(fragment instanceof SubmitLogFragment)) return;
              new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                try {
                  assertSame(fragment,fm.findFragmentById(R.id.fragment_container));
                  assertTrue(fragment.isAdded()); fm.beginTransaction().remove(fragment).commitNow();
                  assertNull(fm.findFragmentById(R.id.fragment_container));
                } catch (Throwable t) { error.set(t); } finally { removed.countDown(); }
              });
            }
          };
          callbackRef.set(callback); manager.registerFragmentLifecycleCallbacks(callback,false);
          assertNull(manager.findFragmentById(R.id.fragment_container));
          consentDialog(a).getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        });
        awaitSignal("Created fragment was not removed",removed,error);
      }
      scenario.recreate();
      java.util.concurrent.CountDownLatch destroyed=observeDestruction(scenario);
      scenario.onActivity(a -> {
        assertNull(a.getSupportFragmentManager().findFragmentById(R.id.fragment_container));
        assertTrue(consentDialog(a).isShowing());
        consentDialog(a).getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
      });
      assertDestroyed(scenario,destroyed);
    }
  }

  @Test public void backDismissesConsentWithoutCreatingFragment() throws Exception {
    Intent intent=new Intent(InstrumentationRegistry.getInstrumentation().getTargetContext(),LogSubmitActivity.class)
        .putExtra(LogSubmitActivity.EXTRA_SKIP_LOG_UPLOAD,true);
    try (ActivityScenario<LogSubmitActivity> scenario=ActivityScenario.launch(intent)) {
      java.util.concurrent.CountDownLatch destroyed=observeDestruction(scenario);
      scenario.onActivity(a -> {
        assertNull(a.getSupportFragmentManager().findFragmentById(R.id.fragment_container));
        consentDialog(a).onBackPressed();
      });
      assertDestroyed(scenario,destroyed);
    }
  }

  @Test public void outsideTouchDoesNotCreateFragment() throws Exception {
    Intent intent=new Intent(InstrumentationRegistry.getInstrumentation().getTargetContext(),LogSubmitActivity.class)
        .putExtra(LogSubmitActivity.EXTRA_SKIP_LOG_UPLOAD,true);
    try (ActivityScenario<LogSubmitActivity> scenario=ActivityScenario.launch(intent)) {
      java.util.concurrent.CountDownLatch destroyed=observeDestruction(scenario);
      AtomicReference<android.graphics.Point> tap=new AtomicReference<>();
      AtomicReference<androidx.fragment.app.FragmentManager> fragments=new AtomicReference<>();
      scenario.onActivity(a -> {
        assertNull(a.getSupportFragmentManager().findFragmentById(R.id.fragment_container));
        fragments.set(a.getSupportFragmentManager());
        android.graphics.Rect visible=new android.graphics.Rect(), dialog=new android.graphics.Rect();
        a.getWindow().getDecorView().getWindowVisibleDisplayFrame(visible);
        assertTrue("Dialog bounds unavailable",consentDialog(a).getWindow().getDecorView().getGlobalVisibleRect(dialog));
        int[] xs={visible.left+2,visible.right-3,(visible.left+visible.right)/2};
        int[] ys={visible.top+2,visible.bottom-3,(visible.top+visible.bottom)/2};
        for (int x : xs) for (int y : ys)
          if (visible.contains(x,y) && !dialog.contains(x,y) && tap.get() == null) tap.set(new android.graphics.Point(x,y));
        assertNotNull("No visible point outside dialog",tap.get());
      });
      android.graphics.Point point=tap.get();
      long now=android.os.SystemClock.uptimeMillis();
      android.view.MotionEvent down=android.view.MotionEvent.obtain(now,now,android.view.MotionEvent.ACTION_DOWN,point.x,point.y,0);
      android.view.MotionEvent up=android.view.MotionEvent.obtain(now,now,android.view.MotionEvent.ACTION_UP,point.x,point.y,0);
      try {
        InstrumentationRegistry.getInstrumentation().sendPointerSync(down);
        InstrumentationRegistry.getInstrumentation().sendPointerSync(up);
      } finally { down.recycle(); up.recycle(); }
      InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
          assertNull(fragments.get().findFragmentById(R.id.fragment_container)));
      assertDestroyed(scenario,destroyed);
    }
  }

  @Test public void positiveConsentStartsOneSyntheticReportAcrossViewRecreation() throws Exception {
    AtomicInteger collections=new AtomicInteger(), uploads=new AtomicInteger(), views=new AtomicInteger();
    java.util.concurrent.CountDownLatch uploaded=new java.util.concurrent.CountDownLatch(1);
    java.util.concurrent.CountDownLatch firstRender=new java.util.concurrent.CountDownLatch(1), secondRender=new java.util.concurrent.CountDownLatch(1);
    AtomicReference<Throwable> error=new AtomicReference<>();
    AtomicReference<SubmitLogViewModel> fakeRef=new AtomicReference<>();
    AtomicReference<androidx.fragment.app.FragmentManager> managerRef=new AtomicReference<>();
    AtomicReference<androidx.fragment.app.FragmentManager.FragmentLifecycleCallbacks> callbackRef=new AtomicReference<>();
    Intent intent=new Intent(InstrumentationRegistry.getInstrumentation().getTargetContext(),LogSubmitActivity.class);
    try (ActivityScenario<LogSubmitActivity> scenario=ActivityScenario.launch(intent)) {
      try (AutoCloseable cleanup=() -> unregister(managerRef.get(),callbackRef.get())) {
        scenario.onActivity(a -> {
          androidx.fragment.app.FragmentManager manager=a.getSupportFragmentManager(); managerRef.set(manager);
          androidx.fragment.app.FragmentManager.FragmentLifecycleCallbacks callback=new androidx.fragment.app.FragmentManager.FragmentLifecycleCallbacks() {
            @Override public void onFragmentCreated(androidx.fragment.app.FragmentManager fm, androidx.fragment.app.Fragment fragment, android.os.Bundle state) {
              if (!(fragment instanceof SubmitLogFragment)) return;
              SubmitLogViewModel fake=new androidx.lifecycle.ViewModelProvider(fragment,new androidx.lifecycle.ViewModelProvider.Factory() {
                @Override public <T extends androidx.lifecycle.ViewModel> T create(Class<T> type) {
                  return type.cast(new SubmitLogViewModel(a.getApplication(),new androidx.lifecycle.SavedStateHandle(),
                      () -> { collections.incrementAndGet(); return "synthetic"; },
                      value -> { uploads.incrementAndGet(); uploaded.countDown(); return LogUploadResult.success("synthetic","id","key",1); },
                      () -> true));
                }
              }).get(SubmitLogViewModel.class);
              fakeRef.set(fake);
              assertSame(fake,new androidx.lifecycle.ViewModelProvider(fragment).get(SubmitLogViewModel.class));
            }
            @Override public void onFragmentViewCreated(androidx.fragment.app.FragmentManager fm, androidx.fragment.app.Fragment fragment, View view, android.os.Bundle state) {
              if (!(fragment instanceof SubmitLogFragment)) return;
              int viewNumber=views.incrementAndGet();
              java.util.concurrent.CountDownLatch target=viewNumber == 1 ? firstRender : secondRender;
              try {
                SubmitLogViewModel model=new androidx.lifecycle.ViewModelProvider(fragment).get(SubmitLogViewModel.class);
                assertSame(fakeRef.get(),model);
                model.state.observe(fragment.getViewLifecycleOwner(),value -> {
                  if (value == null || value.busy || value.info == null) return;
                  new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                    try { assertEquals(View.GONE,view.findViewById(R.id.log_submit_progress).getVisibility()); }
                    catch (Throwable t) { error.set(t); } finally { target.countDown(); }
                  });
                });
              } catch (Throwable t) { error.set(t); target.countDown(); }
            }
          };
          callbackRef.set(callback); manager.registerFragmentLifecycleCallbacks(callback,false);
          assertNull(manager.findFragmentById(R.id.fragment_container));
          consentDialog(a).getButton(AlertDialog.BUTTON_POSITIVE).performClick();
          consentDialog(a).getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        });
        assertTrue(uploaded.await(5,java.util.concurrent.TimeUnit.SECONDS));
        awaitSignal("First nonbusy render",firstRender,error);
        scenario.onActivity(a -> {
          androidx.fragment.app.Fragment fragment=a.getSupportFragmentManager().findFragmentById(R.id.fragment_container);
          assertNotNull(fragment); assertSame(fakeRef.get(),new androidx.lifecycle.ViewModelProvider(fragment).get(SubmitLogViewModel.class));
          a.getSupportFragmentManager().beginTransaction().detach(fragment).commitNow();
          a.getSupportFragmentManager().beginTransaction().attach(fragment).commitNow();
          assertEquals(1,a.getSupportFragmentManager().getFragments().size());
        });
        awaitSignal("Reattached nonbusy render",secondRender,error);
        assertEquals(1,collections.get()); assertEquals(1,uploads.get());
      }
    }
  }

  @Test public void restoredFragmentWithoutConsentIsRemoved() {
    for (boolean skip : new boolean[]{false,true}) {
      restoredCollections.set(0); restoredUploads.set(0); restoredStarted.set(false);
      Intent intent=new Intent(InstrumentationRegistry.getInstrumentation().getTargetContext(),LogSubmitActivity.class)
          .putExtra(LogSubmitActivity.EXTRA_SKIP_LOG_UPLOAD,skip);
      try (ActivityScenario<LogSubmitActivity> scenario=ActivityScenario.launch(intent)) {
        scenario.onActivity(a -> {
          if (skip) {
            try {
              java.lang.reflect.Field consent=LogSubmitActivity.class.getDeclaredField("consentGranted");
              consent.setAccessible(true); consent.setBoolean(a,true);
            } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
          }
          FakeRestoredFragment fragment=new FakeRestoredFragment();
          android.os.Bundle arguments=new android.os.Bundle(); arguments.putBoolean("auto_start",true);
          fragment.setArguments(arguments);
          a.getSupportFragmentManager().beginTransaction().replace(R.id.fragment_container,fragment).commitNow();
          assertFalse(restoredStarted.get()); assertEquals(0,restoredCollections.get()); assertEquals(0,restoredUploads.get());
          // Keep the fragment for real restoration; suppress only its test-induced spinner.
          fragment.requireView().findViewById(R.id.log_submit_progress).setVisibility(View.GONE);
        });
        scenario.recreate();
        scenario.onActivity(a -> {
          assertNull(a.getSupportFragmentManager().findFragmentById(R.id.fragment_container));
          assertTrue(consentDialog(a).isShowing());
        });
        assertFalse(restoredStarted.get()); assertEquals(0,restoredCollections.get()); assertEquals(0,restoredUploads.get());
      }
    }
  }

  @Test public void messageFormSurvivesRecreationWithoutNetwork() throws Exception {
    Intent intent = new Intent(InstrumentationRegistry.getInstrumentation().getTargetContext(),
            LogSubmitActivity.class)
            .putExtra(LogSubmitActivity.EXTRA_SKIP_LOG_UPLOAD, true);
    try (ActivityScenario<LogSubmitActivity> scenario = ActivityScenario.launch(intent)) {
      AtomicReference<String> previousInfo = new AtomicReference<>();
      java.util.concurrent.CountDownLatch ready=new java.util.concurrent.CountDownLatch(1);
      AtomicReference<Throwable> error=new AtomicReference<>();
      AtomicReference<androidx.fragment.app.FragmentManager> managerRef=new AtomicReference<>();
      AtomicReference<androidx.fragment.app.FragmentManager.FragmentLifecycleCallbacks> callbackRef=new AtomicReference<>();
      try (AutoCloseable cleanup=() -> unregister(managerRef.get(),callbackRef.get())) {
      scenario.onActivity(a -> {
        assertNull(a.getSupportFragmentManager().findFragmentById(R.id.fragment_container));
        androidx.fragment.app.FragmentManager manager=a.getSupportFragmentManager(); managerRef.set(manager);
        androidx.fragment.app.FragmentManager.FragmentLifecycleCallbacks callback=new androidx.fragment.app.FragmentManager.FragmentLifecycleCallbacks() {
          @Override public void onFragmentViewCreated(androidx.fragment.app.FragmentManager fm, androidx.fragment.app.Fragment fragment, View view, android.os.Bundle state) {
            if (!(fragment instanceof SubmitLogFragment)) return;
            try {
              SubmitLogViewModel model=new androidx.lifecycle.ViewModelProvider(fragment).get(SubmitLogViewModel.class);
              java.lang.reflect.Field started=SubmitLogViewModel.class.getDeclaredField("started");
              started.setAccessible(true); assertFalse(started.getBoolean(model));
              String sample=LogUploadResult.success("test server","test-id","test-key",42).message;
              model.logs="test log";
              model.state.observe(fragment.getViewLifecycleOwner(),value -> {
                if (value == null || value.busy || value.info == null) return;
                new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                  try { assertEquals(View.GONE,view.findViewById(R.id.log_submit_progress).getVisibility()); }
                  catch (Throwable t) { error.set(t); } finally { ready.countDown(); }
                });
              });
              model.state.setValue(new SubmitLogViewModel.State(R.string.log_submit__log_uploaded_status,sample,false,
                  true,false,false,0));
            } catch (Throwable t) { error.set(t); ready.countDown(); }
          }
        };
        callbackRef.set(callback); manager.registerFragmentLifecycleCallbacks(callback,false);
        consentDialog(a).getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        consentDialog(a).getButton(AlertDialog.BUTTON_POSITIVE).performClick();
      });
      awaitSignal("Synthetic form did not render",ready,error);
      unregister(managerRef.get(),callbackRef.get()); callbackRef.set(null);
      scenario.onActivity(a -> {
        SubmitLogFragment fragment = (SubmitLogFragment)a.getSupportFragmentManager()
                .findFragmentById(R.id.fragment_container);

        if (fragment == null) {
          throw new AssertionError("SubmitLogFragment not found");
        }

        SubmitLogViewModel model = new androidx.lifecycle.ViewModelProvider(fragment)
                .get(SubmitLogViewModel.class);
        try {
          java.lang.reflect.Field started=SubmitLogViewModel.class.getDeclaredField("started");
          started.setAccessible(true);
          assertFalse(started.getBoolean(model));
        } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
        String sample = LogUploadResult.success("test server", "test-id", "test-key", 42).message;
        String displayed = ((TextView)a.findViewById(R.id.log_submit_preview)).getText().toString();
        previousInfo.set(displayed);
        assertEquals(sample + "\n\n" + a.getString(R.string.log_submit__thanks), displayed);
        assertTrue(a.findViewById(R.id.log_submit_share_link_button).isEnabled());
        assertEquals(View.VISIBLE, a.findViewById(R.id.log_submit_message_form).getVisibility());
        assertEquals(a.getString(R.string.log_submit__message_heading),
                ((TextView)a.findViewById(R.id.log_submit_message_heading)).getText().toString());
        assertFalse(a.findViewById(R.id.log_submit_message_button).isEnabled());
        ((EditText)a.findViewById(R.id.log_submit_message_input)).setText("Additional context");
        assertTrue(a.findViewById(R.id.log_submit_message_button).isEnabled());
        assertFalse(displayed.contains("clipboard"));
      });
      scenario.onActivity(a -> {
        assertFalse(consentDialog(a) != null && consentDialog(a).isShowing());
        assertEquals(1,a.getSupportFragmentManager().getFragments().size());
        assertTrue(a.findViewById(R.id.log_submit_save_button).isEnabled());
        assertTrue(a.findViewById(R.id.log_submit_share_logs_button).isEnabled());
      });
      scenario.recreate();
      scenario.onActivity(a -> {
        assertFalse(consentDialog(a) != null && consentDialog(a).isShowing());
        assertEquals(1,a.getSupportFragmentManager().getFragments().size());
        assertEquals(previousInfo.get(), ((TextView)a.findViewById(R.id.log_submit_preview)).getText().toString());
        assertEquals(View.VISIBLE, a.findViewById(R.id.log_submit_message_form).getVisibility());
        assertEquals("Additional context",
                ((EditText)a.findViewById(R.id.log_submit_message_input)).getText().toString());
      });
      }
    }
  }
}
