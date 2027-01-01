package com.qimu.guide.ui.tour;

import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.action.ViewActions.click;
import static androidx.test.espresso.assertion.ViewAssertions.doesNotExist;
import static androidx.test.espresso.assertion.ViewAssertions.matches;
import static androidx.test.espresso.matcher.ViewMatchers.isDisplayed;
import static androidx.test.espresso.matcher.ViewMatchers.withId;
import static androidx.test.espresso.matcher.ViewMatchers.withText;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import androidx.fragment.app.testing.FragmentScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import com.qimu.guide.R;
import com.qimu.guide.net.TourSessionManager;
import com.qimu.guide.service.TourReturnCoordinator;

import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class EndTourFragmentTest {
    @Test public void cancelDoesNotResetOrRequireAGalleryCheck() {
        TourSessionManager sessions = TourSessionManager.get();
        assertFalse(sessions.isActive());
        String sessionId = "end-tour-instrumentation";
        assertTrue(sessions.beginSession(sessions.beginSessionRequest(), sessionId, "", "venue", "场馆"));
        try (FragmentScenario<EndTourFragment> scenario = FragmentScenario.launchInContainer(
                EndTourFragment.class, null, R.style.AppTheme)) {
            onView(withText(R.string.export_start)).check(doesNotExist());
            onView(withText(R.string.export_share_select_first)).check(doesNotExist());
            onView(withId(R.id.btn_end_tour)).perform(click());
            onView(withText(R.string.cancel)).perform(click());
            assertTrue(sessions.isActive());
            assertFalse(TourReturnCoordinator.get().isInProgress());
            scenario.recreate();
            onView(withId(R.id.btn_end_tour)).check(matches(isDisplayed()));
        } finally {
            sessions.completeSession(sessionId, true);
        }
    }
}
