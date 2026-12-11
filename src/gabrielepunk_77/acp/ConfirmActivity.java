/*
 * Asks before the server widget stops or restarts Gabrielepunk 77 (it disconnects everyone playing): a dialog over
 * the home screen, nothing else.
 */
package gabrielepunk_77.acp;

import android.app.Activity;
import android.content.Context;
import android.os.Bundle;

public final class ConfirmActivity extends Activity {

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        String action = getIntent().getStringExtra(Widgets.EXTRA_ACTION);
        if (!"stop".equals(action) && !"restart".equals(action)) {
            finish();
            return;
        }
        boolean stop = "stop".equals(action);
        int players = Widgets.playersOnline(this);
        Context t = Lang.of(this); // texts in the site's language
        Ui.confirm(t, stop ? R.drawable.ic_w_stop : R.drawable.ic_w_restart,
                t.getString(stop ? R.string.confirm_stop : R.string.confirm_restart),
                players > 0 ? t.getResources().getQuantityString(R.plurals.confirm_players, players, players)
                        : t.getString(R.string.confirm_nobody),
                t.getString(stop ? R.string.widget_stop : R.string.widget_restart), stop,
                () -> Widgets.run(getApplicationContext(), action, null), this::finish);
    }
}
