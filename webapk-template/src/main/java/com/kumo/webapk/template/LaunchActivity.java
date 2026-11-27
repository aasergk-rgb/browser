package com.kumo.webapk.template;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Toast;

/** Opens this web app inside Kumo Browser and disappears. */
public class LaunchActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse("kumo-webapp://pkg/" + getPackageName()));
        i.setClassName("com.kumo.browser", "com.kumo.browser.WebAppActivity");
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NEW_DOCUMENT);
        try {
            startActivity(i);
        } catch (Exception e) {
            Toast.makeText(this, "Kumo Browser is not installed", Toast.LENGTH_LONG).show();
        }
        finish();
        overridePendingTransition(0, 0);
    }
}
