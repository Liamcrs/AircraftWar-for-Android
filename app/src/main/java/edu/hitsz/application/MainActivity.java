package edu.hitsz.application;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.WindowInsets;
import android.view.View;
import android.widget.Switch;
import edu.hitsz.aircraftwar.R;

/** Native difficulty-selection menu. */
public final class MainActivity extends Activity {
    private boolean launching;
    private GameSettings settings;
    private Switch soundSwitch;
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.activity_main);
        View root = findViewById(R.id.menu_root);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return WindowInsets.CONSUMED;
        });
        root.requestApplyInsets();

        settings = new GameSettings(this);
        soundSwitch = findViewById(R.id.sound_switch);
        soundSwitch.setChecked(settings.isSoundEnabled());
        soundSwitch.setOnCheckedChangeListener((button, enabled) -> settings.setSoundEnabled(enabled));

        findViewById(R.id.easy_button).setOnClickListener(view -> launch(Difficulty.EASY));
        findViewById(R.id.normal_button).setOnClickListener(view -> launch(Difficulty.NORMAL));
        findViewById(R.id.hard_button).setOnClickListener(view -> launch(Difficulty.HARD));
        // 三个难度按钮都调用 launch，传入不同 Difficulty；随后进入单人准备商城，不直接开局。
        // 双人入口交给 OnlineBattleActivity；连接、匹配、准备和本局结算由该页面管理。
        findViewById(R.id.battle_button).setOnClickListener(view -> {
            if (launching) return;
            launching = true;
            startActivity(new Intent(this, OnlineBattleActivity.class));
            // 这个显式 Intent 指定联机页面；此时只打开连接表单，尚未连接服务器。
        });
        findViewById(R.id.shop_button).setOnClickListener(view -> {
            if (launching) return;
            launching = true;
            startActivity(new Intent(this, ShopActivity.class));
            // 这里没有传 EXTRA_SOLO，ShopActivity 按默认 false 显示独立商城，底部按钮用于返回菜单。
        });
        // 打开排行榜页面
        findViewById(R.id.rank_button).setOnClickListener(view -> {
            if (launching) return;
            launching = true;
            startActivity(new Intent(this, RankActivity.class));
        });
    }

    /** 把难度和音效开关通过 Intent 传给游戏页面。 */
    // 单人先进入 ShopActivity 准备页，而非直接启动游戏。
    // EXTRA_SOLO 区分准备页与独立商城；难度和音效继续经 Intent 传给 GameActivity。
    private void launch(Difficulty difficulty) {
        if (launching) return;
        launching = true;
        startActivity(new Intent(this, ShopActivity.class)
                .putExtra(ShopActivity.EXTRA_SOLO, true)
                .putExtra(GameActivity.EXTRA_DIFFICULTY, difficulty.name())
                .putExtra(GameActivity.EXTRA_SOUND_ENABLED, soundSwitch.isChecked()));
                // 本次 Intent 的目标是 ShopActivity：EXTRA_SOLO=true 表示单人准备，difficulty.name() 是难度字符串，音效是布尔值。
                // ShopActivity 开始游戏时读取这两项并转交 GameActivity；putExtra 的键和值类型要与接收端一致。
    }

    @Override protected void onResume() {
        super.onResume();
        launching = false;
        soundSwitch.setChecked(settings.isSoundEnabled());
    }
}
