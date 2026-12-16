package edu.hitsz.application;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.WindowInsets;
import android.widget.*;
import edu.hitsz.aircraftwar.R;
import edu.hitsz.music.GameAudioManager;
import edu.hitsz.network.BattleClient;
import edu.hitsz.shop.*;
import java.util.List;

/** Online controller is separate from single-player results and local leaderboard storage. */
// 本类连接网络客户端与本地游戏，不计算服务端胜负。
// 第一遍：connect→onMatched→onStart→acceptRound→onState→onResult。
// 第二遍再读复活：HOLD→广告 token→REVIVE→onRevived；双方游戏世界各自运行。
public final class OnlineBattleActivity extends Activity implements BattleClient.Listener {
    private BattleClient client;
    private GameScene game;
    private GameAudioManager audio;
    private Difficulty difficulty;
    private int player;
    private boolean resumed, ended;
    private TextView status, scores;
    private AlertDialog resultDialog;
    private LinearLayout preparation;
    private ShopPanel shop;
    private Button ready;
    private boolean readySent;
    private PropBar propBar;
    private String roundId;
    // reviveUsed：机会已给出；pendingRevival：等待选择/授权；awaitingRevive：等待游戏线程恢复。
    // 其余 Pending 字段用于按玩家 1/2 映射显示双方正在选择复活的状态。
    private boolean reviveUsed,pendingRevival,awaitingRevive,rivalPending,firstPending,secondPending;
    private ReviveOffer reviveOffer;
    private BattleClient.State state = new BattleClient.State(0, 0, false, false);
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Handler updates = new Handler(Looper.getMainLooper(), message -> {
        if (message.what != GameScene.MSG_ROUND_UPDATE) return false;
        acceptRound((GameScene.RoundUpdate) message.obj, resumed);
        return true;
    });

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        setContentView(R.layout.activity_battle);
        if (android.os.Build.VERSION.SDK_INT >= 33)
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::requestExit);
        View root = findViewById(R.id.battle_root);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return WindowInsets.CONSUMED;
        });
        root.requestApplyInsets();
        status = findViewById(R.id.battle_status);
        scores = findViewById(R.id.battle_scores);
        android.content.SharedPreferences prefs = getSharedPreferences("battle_settings", MODE_PRIVATE);
        ((EditText) findViewById(R.id.battle_host)).setText(prefs.getString("host", "10.0.2.2"));
        ((EditText) findViewById(R.id.battle_port)).setText(String.valueOf(prefs.getInt("port", 8888)));
        ((EditText) findViewById(R.id.battle_shop_port)).setText(String.valueOf(ShopSettings.port(this)));
        ((Spinner) findViewById(R.id.battle_difficulty)).setSelection(prefs.getInt("difficulty", 0));
        // onCreate 从本地设置回填地址、端口和难度，方便再次连接；这些设置不是服务端对局状态。
        findViewById(R.id.battle_connect).setOnClickListener(view -> connect());
        findViewById(R.id.battle_exit).setOnClickListener(view -> requestExit());
        // 连接按钮调用 connect 做校验并建立连接，退出按钮调用 requestExit；初始化页面不会自动加入匹配。
        if (saved != null) status.setText(R.string.battle_recreated);
    }

    // 读取两个端口：Socket 用于对战，HTTP 用于商城和广告；两条链路共用同一玩家 UUID。
    private void connect() {
        if (client != null) return;
        EditText hostInput = findViewById(R.id.battle_host), portInput = findViewById(R.id.battle_port);
        String host = hostInput.getText().toString().trim();
        if (host.isEmpty() || host.contains("/") || host.matches(".*\\s.*")) {
            hostInput.setError(getString(R.string.battle_invalid_host)); return;
        }
        int port;
        try {
            port = Integer.parseInt(portInput.getText().toString());
            if (port < 1 || port > 65535) throw new NumberFormatException();
        } catch (NumberFormatException failure) { portInput.setError(getString(R.string.battle_invalid_port)); return; }
        int mode = ((Spinner) findViewById(R.id.battle_difficulty)).getSelectedItemPosition();
        EditText httpInput=findViewById(R.id.battle_shop_port);
        int httpPort;
        try { httpPort=Integer.parseInt(httpInput.getText().toString()); if(httpPort<1 || httpPort>65535) throw new NumberFormatException(); }
        catch(NumberFormatException error) { httpInput.setError("HTTP端口应为1～65535"); return; }
        ShopSettings.server(this,host,httpPort);
        readySent=false;
        difficulty = Difficulty.values()[mode];
        getSharedPreferences("battle_settings", MODE_PRIVATE).edit().putString("host", host)
                .putInt("port", port).putInt("difficulty", mode).apply();
        setFormEnabled(false);
        status.setText(R.string.battle_connecting);
        ended = false;
        client = new BattleClient(command -> main.post(command), this);
        // this 是实现 Listener 的当前页面；传入 main.post 后，网络通知经主线程执行，不在接收线程直接改界面。
        client.identify(ShopSettings.player(this));
        // 这里是长期设备 UUID，与服务端本场分配的玩家 1/2 不同；同一个 UUID 关联商城账户和复活任务。
        client.connect(host, port, difficulty.name());
    }

    @Override public void onWaiting() { if (!ended) status.setText(R.string.battle_waiting); }

    // MATCH 只表示配对成功；先显示可复用商城，双方 READY 后才开局。
    @Override public void onMatched(int player) {
        if(ended || isFinishing()) return;
        this.player=player;
        findViewById(R.id.battle_form).setVisibility(View.GONE);
        preparation=findViewById(R.id.battle_preparation); preparation.setVisibility(View.VISIBLE);
        status.setText("匹配成功，购买道具后点击准备；双方准备后开局");
        shop=new ShopPanel(this); preparation.addView(shop,new LinearLayout.LayoutParams(-1,0,1));
        ready=new Button(this); ready.setText("准备好了"); preparation.addView(ready);
        shop.onAvailabilityChanged(() -> ready.setEnabled(!readySent && !shop.isBusy()));
        // 购买或广告进行中，shop.isBusy() 为 true，准备按钮被禁用，避免操作尚未完成就开始对局。
        ready.setOnClickListener(view -> {
            if(readySent || shop.isBusy()) return;
            readySent=true; shop.setPurchasingEnabled(false); ready.setEnabled(false);
            ready.setText("已准备，等待对方"); client.ready();
            // 这里只提交本方 READY 并锁定购买，不能直接创建游戏；必须等服务端确认双方准备并发送 START。
        });
    }
    @Override public void onReady(boolean first,boolean second) {
        if(ended || game!=null) return;
        status.setText("我方："+((player==1?first:second)?"已准备":"未准备")
                +"　对方："+((player==1?second:first)?"已准备":"未准备"));
    }

    // 只在服务端 START 到达后创建对应难度的本地场景，并加入共用的局内道具栏。
    @Override public void onStart(int player) {
        if (ended || isFinishing() || game != null) return;
        this.player = player;
        audio = new GameAudioManager(this, new GameSettings(this).isSoundEnabled());
        audio.setForeground(resumed);
        switch (difficulty) {
        // 下面选择自己的 EasyGame/NormalGame/HardGame；双方各自计算敌机、子弹和碰撞，网络只共享比分等对局状态。
            case NORMAL: game = new NormalGame(this, updates); break;
            case HARD: game = new HardGame(this, updates); break;
            default: game = new EasyGame(this, updates);
        }
        game.setGameOverHint(getString(R.string.battle_canvas_wait));
        if(preparation!=null) preparation.setVisibility(View.GONE);
        if(shop!=null) shop.dispose();
        findViewById(R.id.battle_form).setVisibility(View.GONE);
        FrameLayout container = findViewById(R.id.battle_game);
        container.setVisibility(View.VISIBLE);
        LinearLayout content=new LinearLayout(this); content.setOrientation(LinearLayout.VERTICAL);
        propBar=new PropBar(this,game,() -> resumed && !ended && game!=null && !game.snapshot().gameOver);
        content.addView(propBar,new LinearLayout.LayoutParams(-1,-2));
        content.addView(game,new LinearLayout.LayoutParams(-1,0,1));
        container.addView(content, new FrameLayout.LayoutParams(-1, -1));
        scores.setVisibility(View.VISIBLE);
        renderState();
        if (resumed) game.resumeGame();
    }

    // 游戏线程经 Handler 传来 RoundUpdate，再交 BattleClient 发送。
    // 基础分支在末尾 client.update；首次死亡被复活拓展拦截为 HOLD，避免过早结算。
    private void acceptRound(GameScene.RoundUpdate update, boolean playEvents) {
        if (ended || client == null || game == null) return;
        // 游戏线程还可能有复活前的死亡快照排队；见到首个存活更新后才恢复正常处理。
        if(awaitingRevive) { if(update.gameOver) return; awaitingRevive=false; }
        audio.updateRound(update.boss, update.gameOver, playEvents ? update.events : List.of());
        if(update.gameOver && !reviveUsed && roundId!=null) {
            reviveUsed=true; pendingRevival=true;
            client.hold(update.score);
            // 首次死亡还可能复活，先通知服务器挂起最终死亡判定；否则双方同时死亡时可能提前收到 RESULT。
            reviveOffer=new ReviveOffer(this,roundId,token -> {
                reviveOffer=null;
                if(ended || isFinishing() || isDestroyed()) return;
                if(token==null) { pendingRevival=false; client.giveUp(); }
                else { client.revive(token); status.setText("广告完成，等待服务端确认复活…"); }
            });
            if(resumed) reviveOffer.show();
        }
        // 选择/观看期间不发普通 UPDATE，服务端继续保留 pending 状态，对手仍可继续游戏。
        if(pendingRevival) { if(propBar!=null) propBar.stateChanged(); return; }
        client.update(update.score, update.gameOver);
        // 这是本地 RoundUpdate 到网络的出口；BattleClient 合并最新状态后发送 UPDATE，服务端再向双方广播 STATE。
        if(propBar!=null) propBar.stateChanged();
    }
    @Override public void onRound(String round) { roundId=round; }
    @Override public void onPending(boolean first,boolean second) {
        firstPending=first; secondPending=second;
        rivalPending=player==1?second:first;
        if(!ended && game!=null) renderState();
    }
    // 广告完成不等于已复活；收到 REVIVED 后才请求游戏线程恢复。
    @Override public void onRevived(boolean allowed) {
        if(ended || !pendingRevival) return;
        pendingRevival=false;
        if(allowed) {
            awaitingRevive=true; game.requestRevive(); audio.startRound();
            // 执行到这里说明服务器已回 REVIVED；requestRevive 只提交标记，实际恢复由游戏线程下一次 onTick 完成。
            if(resumed) game.resumeGame();
            status.setText("复活成功，继续对战");
        } else { client.giveUp(); status.setText("复活资格无效，本局结束等待对手"); }
    }
    @Override public void onReviveExpired() {
        pendingRevival=false;
        if(reviveOffer!=null) { reviveOffer.close(); reviveOffer=null; }
        if(!ended) status.setText("复活选择已超时，等待对手结束");
    }

    @Override public void onState(BattleClient.State state) {
        if (ended) return;
        this.state = state;
        renderState();
    }

    // STATE 固定按玩家 1、2 排列；当前设备可能是玩家 2，显示我方/对方时必须转换。
    private void renderState() {
        int mine = player == 1 ? state.firstScore : state.secondScore;
        int rival = player == 1 ? state.secondScore : state.firstScore;
        // 服务器固定按玩家 1/2 排列；本机若是玩家 2，自己的分数是 secondScore，对手是 firstScore。
        boolean mineDead = player == 1 ? state.firstDead : state.secondDead;
        boolean rivalDead = player == 1 ? state.secondDead : state.firstDead;
        scores.setText(getString(R.string.battle_scoreboard, mine,
                (player==1?firstPending:secondPending)?"选择复活":getString(mineDead ? R.string.battle_dead : R.string.battle_alive), rival,
                rivalPending?"选择复活":getString(rivalDead ? R.string.battle_dead : R.string.battle_alive)));
        if(pendingRevival) status.setText("你已阵亡，请选择观看广告复活或放弃");
        else if(rivalPending) status.setText("对手正在选择广告复活，对战尚未结算");
        else status.setText(mineDead ? R.string.battle_wait_result : R.string.battle_playing);
    }

    // 胜负来自服务端 RESULT；本地只根据自己的玩家编号显示胜、负或平局。
    @Override public void onResult(BattleClient.State state, int winner) {
        if (ended) return;
        this.state = state;
        renderState();
        stopRound();
        game.setGameOverHint(getString(R.string.battle_canvas_end));
        String verdict = getString(winner == 0 ? R.string.battle_draw : winner == player ? R.string.battle_win : R.string.battle_lose);
        status.setText(getString(R.string.battle_result, verdict, state.firstScore, state.secondScore));
        showTerminalIfReady();
    }

    // 断线与正常结算分开处理，不把对手退出伪装成比分获胜。
    @Override public void onDisconnected(boolean peerLeft) {
        if (ended) return;
        boolean hadGame = game != null;
        stopRound();
        status.setText(peerLeft ? R.string.battle_peer_left : R.string.battle_connection_lost);
        if (!hadGame && preparation==null) {
            client.close();
            client = null;
            setFormEnabled(true);
        } else showTerminalIfReady();
    }

    private void stopRound() {
        ended = true;
        if(reviveOffer!=null) { reviveOffer.close(); reviveOffer=null; }
        if(propBar!=null) propBar.stateChanged();
        if (game != null) game.pauseGame();
        if (audio != null) audio.setForeground(false);
        updates.removeCallbacksAndMessages(null);
    }

    private void showTerminalIfReady() {
        if (!ended || (game == null && preparation==null) || !resumed || resultDialog != null || isFinishing()) return;
        resultDialog = new AlertDialog.Builder(this).setTitle(R.string.battle_title)
                .setMessage(status.getText())
                .setPositiveButton(R.string.return_menu, (dialog, which) -> finish())
                .setCancelable(false).create();
        resultDialog.show();
    }

    private void setFormEnabled(boolean enabled) {
        for (int id : new int[] {R.id.battle_host, R.id.battle_port, R.id.battle_shop_port, R.id.battle_difficulty, R.id.battle_connect})
            findViewById(id).setEnabled(enabled);
    }

    private void requestExit() {
        if (client == null || ended) { finish(); return; }
        new AlertDialog.Builder(this).setMessage(R.string.battle_exit_confirm)
                .setPositiveButton(R.string.battle_leave, (dialog, which) -> finish())
                .setNegativeButton(android.R.string.cancel, null).show();
    }

    @Override public void onBackPressed() { requestExit(); }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        if(shop!=null) shop.foreground(true);
        if(reviveOffer!=null) reviveOffer.foreground(true);
        if (audio != null) audio.setForeground(!ended);
        if (game != null && !ended) game.resumeGame();
        showTerminalIfReady();
    }

    // 后台暂停游戏/视频；此处不关闭 Socket，网络心跳仍可继续。
    @Override protected void onPause() {
        resumed = false;
        if(shop!=null) shop.foreground(false);
        if(reviveOffer!=null) reviveOffer.foreground(false);
        if (audio != null) audio.setForeground(false);
        if (game != null) {
            game.pauseGame();
            updates.removeCallbacksAndMessages(null);
            acceptRound(game.roundState(), false);
            // 暂停并等待游戏线程结束后读取最终快照，补交最新分数/死亡状态；false 表示不重播这一批瞬时音效。
        }
        super.onPause();
    }

    // 最终销毁才释放连接、道具栏、广告、游戏与音频，防止后台线程或回调持有旧页面。
    @Override protected void onDestroy() {
        if(reviveOffer!=null) reviveOffer.close();
        if(shop!=null) shop.dispose();
        if(propBar!=null) propBar.close();
        if (client != null) client.close();
        if (game != null) game.pauseGame();
        updates.removeCallbacksAndMessages(null);
        main.removeCallbacksAndMessages(null);
        if (audio != null) audio.release();
        if (resultDialog != null) resultDialog.dismiss();
        super.onDestroy();
    }
}
