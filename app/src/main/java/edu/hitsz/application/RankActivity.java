package edu.hitsz.application;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Bundle;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;
import edu.hitsz.aircraftwar.R;
import edu.hitsz.rank.RankAdapter;
import edu.hitsz.rank.RankRepository;
import edu.hitsz.rank.RankRecord;


public final class RankActivity extends Activity {

    private RankAdapter adapter;

    private RankRepository repository;

    private AlertDialog deleteDialog;

    private boolean deleting;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);

        // 加载排行榜布局
        setContentView(R.layout.activity_rank);

        // 设置状态栏和导航栏
        getWindow().getInsetsController().setSystemBarsAppearance(
                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);

        // 处理系统栏
        View root = findViewById(R.id.rank_root);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return WindowInsets.CONSUMED;
        });
        root.requestApplyInsets();

        // 初始化列表、适配器和数据仓库
        ListView list = findViewById(R.id.rank_list);
        adapter = new RankAdapter(this);
        repository = new RankRepository(this);

        // 行内删除按钮的点击事件交给 Activity 处理，由 Activity 弹确认框
        adapter.setOnDeleteListener(this::confirmDelete);

        // 绑定适配器
        list.setAdapter(adapter);
        list.setEmptyView(findViewById(R.id.rank_empty));

        findViewById(R.id.rank_back).setOnClickListener(view -> finish());
    }

    @Override protected void onResume() {
        super.onResume();
        // 每次回到排行榜页面都重新加载，保证能看到最新保存的成绩
        loadRecords();
    }


    private void loadRecords() {
        TextView empty = findViewById(R.id.rank_empty);
        empty.setText(R.string.rank_loading);

        repository.load(records -> {
            // 页面已关闭时不再更新 UI，避免无效操作
            if (isFinishing() || isDestroyed()) return;

            // 恢复空态文案，并清掉失败重试的点击监听
            empty.setText(R.string.rank_empty);
            empty.setOnClickListener(null);

            // 把最新数据交给 Adapter，内部会 notifyDataSetChanged 刷新列表
            adapter.submitList(records);
        }, failure -> {
            if (isFinishing() || isDestroyed()) return;

            // 读取失败：显示错误提示，并允许用户点击重试
            empty.setText(R.string.rank_load_error);
            empty.setOnClickListener(view -> loadRecords());
            Toast.makeText(this, R.string.rank_load_error, Toast.LENGTH_LONG).show();
        });
    }

    private void confirmDelete(RankRecord record) {
        // 防止重复弹窗，或删除过程中再次点击
        if (deleting || deleteDialog != null) return;

        deleteDialog = new AlertDialog.Builder(this)
                .setTitle(R.string.rank_delete_title)
                .setMessage(getString(R.string.rank_delete_message, record.name, record.score))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.rank_delete, (dialog, which) -> {
                    deleting = true;

                    // 按记录 ID 删除，删除成功后返回最新列表，避免按位置删除导致删错行
                    repository.delete(record.id, records -> {
                        if (isFinishing() || isDestroyed()) return;

                        deleting = false;
                        adapter.submitList(records);
                    }, failure -> {
                        if (isFinishing() || isDestroyed()) return;

                        deleting = false;
                        Toast.makeText(this, R.string.rank_delete_error, Toast.LENGTH_LONG).show();
                    });
                }).create();

        // 对话框关闭后清空引用，方便下次重新弹出
        deleteDialog.setOnDismissListener(dialog -> deleteDialog = null);
        deleteDialog.show();
    }

    @Override protected void onDestroy() {
        // 页面销毁时关闭可能还开着的删除确认框，避免窗口泄漏
        if (deleteDialog != null) deleteDialog.dismiss();
        super.onDestroy();
    }
}
