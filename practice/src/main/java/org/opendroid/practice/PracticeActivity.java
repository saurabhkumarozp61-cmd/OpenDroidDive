package org.opendroid.practice;

import android.app.Activity;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.*;

/** A separate, permission-free target. Nothing leaves this process. */
public final class PracticeActivity extends Activity {
    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density);
    }
    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(0xff09141f);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setGravity(Gravity.CENTER_HORIZONTAL);
        body.setPadding(dp(32), dp(210), dp(32), dp(70));
        scroll.addView(body);
        TextView title = new TextView(this);
        title.setText("Dive Practice");
        title.setTextSize(32);
        title.setTextColor(0xff77f2c6);
        body.addView(title);
        TextView result = new TextView(this);
        result.setText("Choose a color");
        result.setTextSize(20);
        result.setPadding(0,dp(12),0,dp(24));
        body.addView(result);
        for (String label : new String[]{"Blue", "Green", "Amber"}) {
            Button button = new Button(this);
            button.setText(label);
            button.setAllCaps(false);
            button.setOnClickListener(v -> result.setText(label + " selected"));
            button.setOnLongClickListener(v -> { result.setText(label + " held"); return true; });
            body.addView(button, -1, dp(64));
        }
        EditText input = new EditText(this);
        input.setSingleLine();
        input.setHint("Practice note");
        body.addView(input, -1, dp(64));
        TextView footer = new TextView(this);
        footer.setPadding(0,dp(440),0,0);
        footer.setText("End of practice · no permissions or network");
        body.addView(footer);
        setContentView(scroll);
    }
}
