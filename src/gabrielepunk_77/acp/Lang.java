/*
 * The language of the app's own texts (notifications, widgets, dialogs, the offline screen): the one chosen in
 * Gabrielepunk 77 WCP, which MainActivity reads from the page (its <html lang>) and saves here; until the site has
 * told it, the phone's language.
 */
package gabrielepunk_77.acp;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.view.ContextThemeWrapper;

import java.util.Locale;

final class Lang {

    private static final String PREFS = "ui";
    private static final String KEY = "lang";
    private static final String[] SUPPORTED = {"en", "it"};

    private static final Object lock = new Object();
    private static Context cached;      // Lang.of(application context) for the language and theme mode below
    private static String cachedKey;

    private Lang() {
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** The language chosen in the site ("en", "it"), or null when it has not told yet. */
    static String get(Context c) {
        return prefs(c).getString(KEY, null);
    }

    /** Saves the language of the site; true if it changed (unsupported values are ignored). */
    static boolean set(Context c, String lang) {
        boolean known = false;
        for (String s : SUPPORTED) known |= s.equals(lang);
        if (!known || lang.equals(get(c))) return false;
        prefs(c).edit().putString(KEY, lang).apply();
        return true;
    }

    /**
     * A context whose texts (getString, plurals, layouts inflated from it) are in the site's language; the context
     * itself when no language was chosen yet. For an activity it keeps the activity (dialogs can be shown with it).
     */
    static Context of(Context base) {
        String lang = get(base);
        if (lang == null) return base;
        boolean shared = base == base.getApplicationContext();
        String key = lang + "|" + base.getResources().getConfiguration().uiMode; // dark mode changes the colors
        if (shared) {
            synchronized (lock) {
                if (key.equals(cachedKey)) return cached;
            }
        }
        Configuration override = new Configuration();
        override.setLocale(Locale.forLanguageTag(lang));
        ContextThemeWrapper wrapper = new ContextThemeWrapper(base, R.style.AppTheme);
        wrapper.applyOverrideConfiguration(override);
        if (shared) {
            synchronized (lock) {
                cached = wrapper;
                cachedKey = key;
            }
        }
        return wrapper;
    }
}
