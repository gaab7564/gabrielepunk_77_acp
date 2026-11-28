/*
 * Asks before the server widget stops or restarts Gabrielepunk 77 (it disconnects everyone playing): a dialog over
 * the home screen, nothing else.
 */
package gabrielepunk_77.acp;

import android.app.Activity;
import android.app.AlertDialog;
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
        new AlertDialog.Builder(this, R.style.ConfirmDialog)
                .setTitle(stop ? R.string.confirm_stop : R.string.confirm_restart)
                .setMessage(players > 0 ? getResources().getQuantityString(R.plurals.confirm_players, players, players)
                        : getString(R.string.confirm_nobody))
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(stop ? R.string.widget_stop : R.string.widget_restart,
                        (dialog, which) -> Widgets.run(getApplicationContext(), action, null))
                .setOnDismissListener(dialog -> finish())
                .show();
    }
}
