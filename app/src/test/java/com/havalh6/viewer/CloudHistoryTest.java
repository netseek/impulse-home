package com.havalh6.viewer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.SharedPreferences;
import java.lang.reflect.Field;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

/** CloudCopy.tripSaved: a connected account gets the trips after each one, with video or without. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, manifest = Config.NONE)
public class CloudHistoryTest {
    private Context app;
    private SharedPreferences prefs;

    @Before
    @After
    public void fresh() throws Exception {
        Field f = CloudCopy.class.getDeclaredField("instance");
        f.setAccessible(true);
        f.set(null, null);
        app = RuntimeEnvironment.getApplication();
        prefs = app.getSharedPreferences("h6_cloud", Context.MODE_PRIVATE);
        prefs.edit().clear().commit();
    }

    private static JSONObject state(CloudCopy c) throws JSONException {
        JSONObject o = new JSONObject();
        c.putState(o);
        return o;
    }

    @Test
    public void aTripWithoutVideoMakesTheHistoryDue() throws Exception {
        long installed = app.getPackageManager().getPackageInfo(app.getPackageName(), 0).lastUpdateTime;
        prefs.edit().putString("refresh", "token").putString("provider", "dropbox").putLong("autoFrom", 1)
                .putString("site", "{}").putBoolean("siteDue", false).putLong("siteFor", installed).putLong("siteAt", 1234).commit();
        CloudCopy c = CloudCopy.get(app);
        assertFalse("all there", state(c).getBoolean("cloudHistoryDue"));
        assertEquals(1234, state(c).getLong("cloudHistoryAt"));
        c.tripSaved();
        assertTrue(state(c).getBoolean("cloudHistoryDue"));
        assertTrue("kept for the next start", prefs.getBoolean("siteDue", false));
        assertEquals("no video was queued", 0, state(c).getInt("cloudPending"));
    }

    @Test
    public void withoutAnAccountNothingIsDue() throws Exception {
        CloudCopy c = CloudCopy.get(app);
        c.tripSaved();
        assertFalse(prefs.getBoolean("siteDue", false));
        assertFalse(state(c).has("cloudHistoryDue"));
    }

    @Test
    public void aTripSavedDuringARunIsNotMissed() {
        assertTrue(CloudCopy.stillDue(3, 4, 0, false));
        assertFalse(CloudCopy.stillDue(3, 3, 0, true));
        assertTrue("more data files to make", CloudCopy.stillDue(3, 3, 2, true));
        assertFalse("none could be made: not again and again", CloudCopy.stillDue(3, 3, 2, false));
    }
}
