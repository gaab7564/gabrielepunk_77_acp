/*
 * The app's own dialogs, drawn like Gabrielepunk 77 WCP (same colors, borders, rounded cards and buttons, light and
 * dark): the "Photo or file?" bottom sheet asked before every upload, and the stop / restart confirmation of the
 * server widget. They take the activity in the site's language (Lang.of), so their texts follow the site.
 */
package gabrielepunk_77.acp;

import android.app.Dialog;
import android.content.Context;
import android.os.Build;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.widget.ImageView;
import android.widget.TextView;

final class Ui {

    private Ui() {
    }

    /** Asks "Photo or file?"; exactly one of photo, file or cancelled runs (closing it = cancelled). */
    static void chooseUpload(Context a, Runnable photo, Runnable file, Runnable cancelled) {
        Dialog d = new Dialog(a, R.style.Sheet);
        View sheet = LayoutInflater.from(d.getContext()).inflate(R.layout.sheet_upload, null);
        d.setContentView(sheet);
        Window w = d.getWindow();
        if (w != null) {
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            w.setGravity(Gravity.BOTTOM);
        }
        int bottom = sheet.getPaddingBottom();
        sheet.setOnApplyWindowInsetsListener((v, insets) -> { // stay above the navigation bar
            v.setPadding(v.getPaddingLeft(), v.getPaddingTop(), v.getPaddingRight(), bottom + navigationBar(insets));
            return insets;
        });
        boolean[] chosen = {false};
        sheet.findViewById(R.id.photo).setOnClickListener(v -> {
            chosen[0] = true;
            d.dismiss();
            photo.run();
        });
        sheet.findViewById(R.id.file).setOnClickListener(v -> {
            chosen[0] = true;
            d.dismiss();
            file.run();
        });
        d.setOnDismissListener(x -> {
            if (!chosen[0]) cancelled.run();
        });
        d.show();
    }

    /** A confirmation card: title, text, Cancel and the action (red when dangerous); done runs when it closes. */
    static void confirm(Context a, int icon, String title, String text, String action, boolean danger, Runnable yes, Runnable done) {
        Dialog d = new Dialog(a, R.style.Card);
        View card = LayoutInflater.from(d.getContext()).inflate(R.layout.dialog_confirm, null);
        d.setContentView(card);
        Window w = d.getWindow();
        if (w != null) w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ImageView iconView = card.findViewById(R.id.icon);
        iconView.setImageResource(icon);
        if (danger) iconView.setColorFilter(a.getColor(R.color.w_red));
        ((TextView) card.findViewById(R.id.title)).setText(title);
        ((TextView) card.findViewById(R.id.text)).setText(text);
        TextView ok = card.findViewById(R.id.ok);
        ok.setText(action);
        ok.setBackgroundResource(danger ? R.drawable.w_btn_danger : R.drawable.w_btn_primary);
        ok.setTextColor(danger ? 0xFFFFFFFF : a.getColor(R.color.w_on_primary));
        ok.setOnClickListener(v -> {
            d.dismiss();
            yes.run();
        });
        card.findViewById(R.id.cancel).setOnClickListener(v -> d.dismiss());
        d.setOnDismissListener(x -> done.run());
        d.show();
    }

    @SuppressWarnings("deprecation")
    private static int navigationBar(WindowInsets insets) {
        return Build.VERSION.SDK_INT >= 30 ? insets.getInsets(WindowInsets.Type.navigationBars()).bottom
                : insets.getSystemWindowInsetBottom();
    }
}
