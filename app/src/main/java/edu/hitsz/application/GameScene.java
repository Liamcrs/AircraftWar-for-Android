package edu.hitsz.application;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Handler;
import edu.hitsz.aircraft.BossEnemy;
import edu.hitsz.basic.AbstractFlyingObject;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Consumer;

/** Shared renderer and round controller. The worker alone mutates GameWorld. */
public abstract class GameScene extends BaseGame {
    public static final int MSG_ROUND_UPDATE = 1;
    private final Difficulty difficulty;
    private final Handler resultHandler;
    private final AtomicBoolean restartRequested = new AtomicBoolean();
    private final AtomicBoolean reviveRequested=new AtomicBoolean();
    private boolean revived;
    private volatile String gameOverHint = "请选择重新开始或返回菜单";
    private volatile boolean shopHold;
    // 主线程提交操作，游戏线程 onTick 消费，避免并发修改敌机/子弹。
    private final ConcurrentLinkedQueue<ShopCommand> shopCommands=new ConcurrentLinkedQueue<>();
    private final Handler shopCallbacks=new Handler(android.os.Looper.getMainLooper());
    private static final class ShopCommand {
        final Runnable apply,cancel;
        ShopCommand(Runnable apply,Runnable cancel) { this.apply=apply; this.cancel=cancel; }
    }
    private final Set<String> appliedShopRequests=new HashSet<>();
    private GameWorld world;
    private int round;
    private volatile RoundUpdate roundState = new RoundUpdate(0, 0, false, false, List.of());
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint effect = new Paint(Paint.ANTI_ALIAS_FLAG);
    private volatile Snapshot snapshot = new Snapshot(300, 817, 300, 0, 0, 0, 0, false);
    protected GameScene(Context context, Difficulty difficulty, int backgroundId, Handler resultHandler) {
        super(context, backgroundId);
        this.difficulty = difficulty;
        this.resultHandler = resultHandler;
        world = new GameWorld(difficulty);
    }
    public final Difficulty difficulty() { return difficulty; }
    public final void requestRestart() { restartRequested.set(true); }
    public final void requestRevive() { reviveRequested.set(true); }
    public final void setGameOverHint(String hint) { gameOverHint = hint; }
    public final void setShopHold(boolean hold) { shopHold=hold; }
    // 记录提交时局数，防止旧请求作用到新一局；请求集合防止同一效果重复执行。
    // 执行结果经独立 shopCallbacks 回主线程，再由 PropBar 确认或取消预留。
    public final void usePurchasedProp(String request,String type,Consumer<Boolean> callback) {
        int requestedRound=roundState.round;
        // 记录提交时局数；请求迟到时若已切换新局就拒绝，避免旧一局的道具影响新一局。
        shopCommands.add(new ShopCommand(() -> {
            boolean used=requestedRound==round && !world.isGameOver()
                    && (appliedShopRequests.contains(request) || world.usePurchasedProp(type));
            if(used) appliedShopRequests.add(request);
            shopCallbacks.post(() -> callback.accept(used));
        },() -> shopCallbacks.post(() -> callback.accept(false))));
    }
    public final void cancelPendingShopUses() {
        ShopCommand command;
        while((command=shopCommands.poll())!=null) command.cancel.run();
    }

    // 先执行商城命令和复活请求，再推进世界；shopHold 只暂停世界推进，不阻止命令处理。
    @Override protected void onTick(TouchState input, Viewport viewport) {
        ShopCommand command;
        while((command=shopCommands.poll())!=null) command.apply.run();
        // 此处在游戏线程消费队列；HTTP 回调若直接修改敌机列表，可能与碰撞遍历同时发生，因此不能直接调用效果。
        if(reviveRequested.getAndSet(false) && !revived && world.revive()) revived=true;
        if (restartRequested.getAndSet(false) && world.isGameOver()) {
            world = new GameWorld(difficulty);
            revived=false;
            round++;
            input = TouchState.NONE;
        }
        if(!shopHold) world.tick(input, viewport);
        snapshot = new Snapshot(world.hero.getLocationX(), world.hero.getLocationY(), world.hero.getHp(),
                world.score(), world.ticks(), world.enemies().size(), world.heroBullets().size(), world.isGameOver());
        List<GameEvent> events = world.drainEvents();
        // 分数/死亡等变化时生成不可变快照，经 Handler 通知 Activity。
        // 联机 Activity 据此上报服务器；单人 Activity 据此处理复活或结算。
        RoundUpdate previous = roundState;
        boolean boss = world.isBossActive(), over = world.isGameOver();
        if (round != previous.round || world.score() != previous.score
                || boss != previous.boss || over != previous.gameOver || !events.isEmpty()) {
            RoundUpdate update = new RoundUpdate(round, world.score(), boss, over, events);
            roundState = update;
            resultHandler.obtainMessage(MSG_ROUND_UPDATE, update).sendToTarget();
            // 分数从 100 变 130 时，快照携带 130 交给主线程；联机页 acceptRound 再将该值交给 BattleClient。
        }
    }

    /** Immutable worker-to-main batch, also usable after the worker has been joined. */
    public final RoundUpdate roundState() { return roundState; }
    public static final class RoundUpdate {
        public final int round, score;
        public final boolean boss, gameOver;
        public final List<GameEvent> events;
        private RoundUpdate(int round, int score, boolean boss, boolean gameOver, List<GameEvent> events) {
            this.round = round; this.score = score; this.boss = boss; this.gameOver = gameOver;
            this.events = Collections.unmodifiableList(new ArrayList<>(events));
        }
    }
    @Override protected void onDrawWorld(Canvas canvas) {
        drawBackground(canvas, world.backgroundOffset());
        drawObjects(canvas, world.enemyBullets());
        drawObjects(canvas, world.heroBullets());
        drawObjects(canvas, world.enemies());
        drawObjects(canvas, world.props());
        drawSprite(canvas, Sprite.HERO, world.hero.getLocationX(), world.hero.getLocationY());
        // Match the original AbstractGame.paintScoreAndLife(): red text, same anchors and size.
        text.setTextAlign(Paint.Align.LEFT);
        text.setColor(Color.RED); text.setTextSize(22); text.setFakeBoldText(true);
        canvas.drawText("SCORE:" + world.score(), 10, 25, text);
        canvas.drawText("LIFE:" + world.hero.getHp(), 10, 50, text);
        canvas.drawText("DIFFICULTY:" + difficulty.hudName, 10, 75, text);
        if (world.difficultyTier() > 0) canvas.drawText("TIER:" + world.difficultyTier(), 10, 100, text);
        drawBossHpBar(canvas);
        if (world.isGameOver()) drawGameOver(canvas);
    }

    /** Original JavaFX Boss HUD translated to Canvas. */
    private void drawBossHpBar(Canvas canvas) {
        BossEnemy boss = world.activeBoss();
        if (boss == null) return;
        effect.setStyle(Paint.Style.FILL);
        effect.setColor(Color.rgb(50, 50, 50));
        canvas.drawRect(118, 28, 482, 52, effect);
        effect.setColor(Color.BLACK);
        canvas.drawRect(120, 30, 480, 50, effect);
        double ratio = boss.getHpRatio();
        int red = ratio > .5 ? (int)((ratio - .5) * 510) : 255;
        int green = ratio > .5 ? 255 : (int)(ratio * 510);
        effect.setColor(Color.rgb(red, green, 0));
        canvas.drawRect(120, 30, 120 + 360 * (float) ratio, 50, effect);
        text.setTextAlign(Paint.Align.CENTER);
        text.setTextSize(14); text.setFakeBoldText(true); text.setColor(Color.WHITE);
        canvas.drawText("BOSS  HP: " + boss.getHp() + " / " + boss.maxHp, 300, 45, text);
    }

    private void drawObjects(Canvas canvas, List<? extends AbstractFlyingObject> objects) {
        for (AbstractFlyingObject object : objects) {
            drawSprite(canvas, object.getSprite(), object.getLocationX(), object.getLocationY());
            if (object.isFrozen()) {
                drawFreezeOverlay(canvas, object.getLocationX() - object.getWidth() / 2f,
                        object.getLocationY() - object.getHeight() / 2f, object.getWidth(), object.getHeight());
            }
        }
    }

    /** Colors, line widths and geometry translated from the original JavaFX renderer. */
    private void drawFreezeOverlay(Canvas canvas, float x, float y, float w, float h) {
        effect.setStyle(Paint.Style.FILL);
        effect.setColor(Color.argb(89, 80, 180, 255));
        canvas.drawRect(x, y, x + w, y + h, effect);
        effect.setStyle(Paint.Style.STROKE);
        effect.setColor(Color.argb(230, 140, 210, 255)); effect.setStrokeWidth(2.5f);
        canvas.drawRoundRect(new RectF(x + 1, y + 1, x + w - 1, y + h - 1), 3, 3, effect);
        effect.setColor(Color.argb(128, 200, 235, 255)); effect.setStrokeWidth(1);
        canvas.drawRoundRect(new RectF(x + 3, y + 3, x + w - 3, y + h - 3), 2, 2, effect);
        float cx = x + w / 2, cy = y + h / 2;
        effect.setColor(Color.argb(115, 200, 230, 255)); effect.setStrokeWidth(1.2f);
        canvas.drawLine(cx, y + 4, cx, y + h - 4, effect);
        canvas.drawLine(x + 4, cy, x + w - 4, cy, effect);
        canvas.drawLine(x + 4, y + 4, x + w - 4, y + h - 4, effect);
        canvas.drawLine(x + w - 4, y + 4, x + 4, y + h - 4, effect);
        effect.setStyle(Paint.Style.FILL); effect.setColor(Color.argb(77, 255, 255, 255));
        canvas.drawOval(new RectF(cx - 3, cy - 3, cx + 3, cy + 3), effect);
        effect.setColor(Color.argb(51, 255, 255, 255));
        canvas.drawOval(new RectF(x + w * .25f, y + h * .3f, x + w * .25f + 3, y + h * .3f + 3), effect);
        canvas.drawOval(new RectF(x + w * .75f, y + h * .6f, x + w * .75f + 3, y + h * .6f + 3), effect);
    }

    private void drawGameOver(Canvas canvas) {
        text.setColor(Color.argb(153, 0, 0, 0));
        canvas.drawRect(0, 0, 600, 900, text);
        text.setTextAlign(Paint.Align.CENTER); text.setTextSize(60); text.setFakeBoldText(true);
        text.setColor(Color.argb(128, 150, 0, 0));
        canvas.drawText("GAME OVER", 303, 433, text);
        text.setColor(Color.rgb(255, 30, 30));
        canvas.drawText("GAME OVER", 300, 430, text);
        text.setTextSize(20); text.setFakeBoldText(false); text.setColor(Color.rgb(220, 220, 220));
        canvas.drawText(gameOverHint, 300, 490, text);
        text.setTextSize(24); text.setFakeBoldText(true); text.setColor(Color.rgb(255, 215, 0));
        canvas.drawText("最终得分: " + world.score(), 300, 380, text);
    }

    /** Immutable observation; device tests cannot modify the live world. */
    public Snapshot snapshot() { return snapshot; }
    public static final class Snapshot {
        public final int heroX, heroY, hp, score, ticks, enemies, bullets;
        public final boolean gameOver;
        Snapshot(int x, int y, int hp, int score, int ticks, int enemies, int bullets, boolean over) {
            heroX = x; heroY = y; this.hp = hp; this.score = score; this.ticks = ticks;
            this.enemies = enemies; this.bullets = bullets; gameOver = over;
        }
    }
}
