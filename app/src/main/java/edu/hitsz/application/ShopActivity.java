package edu.hitsz.application;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.WindowInsets;
import android.widget.*;
import edu.hitsz.shop.*;

/** Standalone catalog or pre-game solo preparation. */
// 先看 MainActivity.launch，再看本类，最后进入 ShopPanel。
// 同一页面通过 EXTRA_SOLO 切换独立商城与单人准备模式；余额、交易不由 Activity 计算。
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
        // 地址校验通过后保存 HTTP 设置，再创建 ShopPanel；更换服务器时旧组件先 dispose。
        Runnable load=() -> {
            String address=host.getText().toString().trim(); int number;
            if(address.isEmpty() || address.contains("/") || address.matches(".*\\s.*")) { host.setError("填写IP或域名"); return; }
            try { number=Integer.parseInt(port.getText().toString()); if(number<1 || number>65535) throw new NumberFormatException(); }
            catch(NumberFormatException error) { port.setError("端口应为1～65535"); return; }
            if(panel!=null && panel.isBusy()) return;
            ShopSettings.server(this,address,number);
            if(panel!=null) panel.dispose();
            content.removeAllViews(); panel=new ShopPanel(this); content.addView(panel);
            // ShopPanel 是可嵌入的 View，不是新 Activity；它也用于双人准备页面，所以查询、购买和广告不用写两套。
        };
        connect.setOnClickListener(view -> load.run());
        Button start=new Button(this);
        boolean solo=getIntent().getBooleanExtra(EXTRA_SOLO,false);
        // 从单人难度按钮进入会读到 true，显示开始游戏；从独立商城入口进入未传此项，取默认 false。
        start.setText(solo?"准备好了，开始游戏":"返回菜单");
        // 购买或广告仍在处理时不能开始；准备页把原难度、音效传给 GameActivity。
        start.setOnClickListener(view -> {
            if(panel!=null && panel.isBusy()) return;
            if(solo) startActivity(new Intent(this,GameActivity.class)
                    .putExtra(GameActivity.EXTRA_DIFFICULTY,getIntent().getStringExtra(GameActivity.EXTRA_DIFFICULTY))
                    .putExtra(GameActivity.EXTRA_SOUND_ENABLED,getIntent().getBooleanExtra(GameActivity.EXTRA_SOUND_ENABLED,true)));
                    // 这里把准备页收到的难度和音效再次装入新 Intent，目标变成 GameActivity；商城页不自行改变所选难度。
            finish();
        }); root.addView(start);
        setContentView(root);
        getWindow().getInsetsController().setSystemBarsAppearance(
                android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
                android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
        root.requestApplyInsets(); load.run();
    }
    // 离开前台暂停广告，回来继续；销毁时让旧组件停止更新页面。
    @Override protected void onDestroy() { if(panel!=null) panel.dispose(); super.onDestroy(); }
    @Override protected void onPause() { if(panel!=null) panel.foreground(false); super.onPause(); }
    @Override protected void onResume() { super.onResume(); if(panel!=null) panel.foreground(true); }
}
