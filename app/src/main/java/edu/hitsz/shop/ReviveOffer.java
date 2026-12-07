package edu.hitsz.shop;

import android.app.*;
import java.util.function.Consumer;

/** One death decision owned by its game Activity; keeps sockets alive while the dialog plays. */
public final class ReviveOffer {
    private final Activity activity;
    private final String round;
    private final Consumer<String> decision;
    private AlertDialog prompt;
    private RewardAdDialog ad;
    private boolean done;
    public ReviveOffer(Activity activity,String round,Consumer<String> decision) {
        this.activity=activity; this.round=round; this.decision=decision;
    }
    public void show() {
        if(done || prompt!=null || ad!=null || activity.isFinishing()) return;
        prompt=new AlertDialog.Builder(activity).setTitle("本局一次复活机会")
                .setMessage("完整看完随机广告可满血复活，保留当前分数。复活后有2秒保护。放弃或提前退出后，本局不能再次复活。")
                .setPositiveButton("看广告复活",(dialog,which)->{
                    prompt=null;
                    ad=new RewardAdDialog(activity,"revive",round,token->{ ad=null; finish(token); }); ad.show();
                }).setNegativeButton("放弃复活",(dialog,which)->finish(null)).setCancelable(false).create();
        prompt.show();
    }
    private void finish(String token) { if(done) return; done=true; decision.accept(token); }
    public void foreground(boolean active) { if(ad!=null) ad.foreground(active); if(active) show(); }
    public void close() {
        done=true;
        if(prompt!=null) prompt.dismiss();
        if(ad!=null) ad.dismiss();
    }
}
