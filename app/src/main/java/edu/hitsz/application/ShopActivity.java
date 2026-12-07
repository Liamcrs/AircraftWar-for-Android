package edu.hitsz.application;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.WindowInsets;
import android.widget.*;
import edu.hitsz.shop.*;

/** Standalone catalog or pre-game solo preparation. */
public final class ShopActivity extends Activity {
    public static final String EXTRA_SOLO="solo_preparation";
    private ShopPanel panel;
    private LinearLayout root;
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        root=new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL); root.setPadding(16,0,16,0);
        root.setBackgroundColor(0xfffafafa);
        root.setOnApplyWindowInsetsListener((view,insets) -> {
            android.graphics.Insets bars=insets.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());
            view.setPadding(16+bars.left,bars.top,16+bars.right,bars.bottom); return WindowInsets.CONSUMED;
        });
        TextView title=new TextView(this); title.setText(getIntent().getBooleanExtra(EXTRA_SOLO,false)?"单人准备 · 道具商城":"道具商城"); title.setTextColor(0xff173b58); title.setTextSize(24); root.addView(title);
        TextView label=new TextView(this); label.setText("商城服务器地址 / HTTP端口（默认8080）"); root.addView(label);
        EditText host=new EditText(this); host.setSingleLine(true); host.setText(ShopSettings.host(this)); root.addView(host);
        EditText port=new EditText(this); port.setInputType(2); port.setText(String.valueOf(ShopSettings.port(this))); root.addView(port);
        Button connect=new Button(this); connect.setText("连接 / 刷新商城"); root.addView(connect);
        FrameLayout content=new FrameLayout(this); root.addView(content,new LinearLayout.LayoutParams(-1,0,1));
        Runnable load=() -> {
            String address=host.getText().toString().trim(); int number;
            if(address.isEmpty() || address.contains("/") || address.matches(".*\\s.*")) { host.setError("填写IP或域名"); return; }
            try { number=Integer.parseInt(port.getText().toString()); if(number<1 || number>65535) throw new NumberFormatException(); }
            catch(NumberFormatException error) { port.setError("端口应为1～65535"); return; }
            if(panel!=null && panel.isBusy()) return;
            ShopSettings.server(this,address,number);
            if(panel!=null) panel.dispose();
            content.removeAllViews(); panel=new ShopPanel(this); content.addView(panel);
        };
        connect.setOnClickListener(view -> load.run());
        Button start=new Button(this);
        boolean solo=getIntent().getBooleanExtra(EXTRA_SOLO,false);
        start.setText(solo?"准备好了，开始游戏":"返回菜单");
        start.setOnClickListener(view -> {
            if(panel!=null && panel.isBusy()) return;
            if(solo) startActivity(new Intent(this,GameActivity.class)
                    .putExtra(GameActivity.EXTRA_DIFFICULTY,getIntent().getStringExtra(GameActivity.EXTRA_DIFFICULTY))
                    .putExtra(GameActivity.EXTRA_SOUND_ENABLED,getIntent().getBooleanExtra(GameActivity.EXTRA_SOUND_ENABLED,true)));
            finish();
        }); root.addView(start);
        setContentView(root);
        getWindow().getInsetsController().setSystemBarsAppearance(
                android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
                android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
        root.requestApplyInsets(); load.run();
    }
    @Override protected void onDestroy() { if(panel!=null) panel.dispose(); super.onDestroy(); }
    @Override protected void onPause() { if(panel!=null) panel.foreground(false); super.onPause(); }
    @Override protected void onResume() { super.onResume(); if(panel!=null) panel.foreground(true); }
}
