package edu.hitsz.shop;

import android.app.*;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.util.UUID;
import java.util.function.Consumer;

/** Demo reward video, no seeking. Only actual playback completion can claim its HTTP task. */
public final class RewardAdDialog extends Dialog {
    private final Activity owner;
    private final ShopApi api;
    private final String kind,round;
    private final Consumer<String> result;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final String request=UUID.randomUUID().toString();
    private VideoView video;
    private TextView status;
    private Button retry,exit;
    private String token;
    private boolean finished,completed,prepared,foreground=true;
    private int duration;
    private final Runnable clock=new Runnable() {
        public void run() {
            if(finished || completed) return;
            if(prepared) {
                int remaining=Math.max(0,duration-video.getCurrentPosition());
                status.setText("广告剩余 "+((remaining+999)/1000)+" 秒"+(video.isPlaying()?"":" · 暂停/缓冲中"));
            }
            main.postDelayed(this,200);
        }
    };
    public RewardAdDialog(Activity owner,String kind,String round,Consumer<String> result) {
        super(owner); this.owner=owner; this.kind=kind; this.round=round; this.result=result;
        api=new ShopApi(ShopSettings.host(owner),ShopSettings.port(owner),ShopSettings.player(owner));
        setCancelable(false);
    }
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout layout=new LinearLayout(owner); layout.setOrientation(LinearLayout.VERTICAL); layout.setPadding(24,24,24,24); layout.setBackgroundColor(0xff101b27);
        TextView title=new TextView(owner); title.setText(kind.equals("coins")?"完整观看获得200点券 · 次数不限":"完整观看复活 · 本局仅一次"); title.setTextSize(20); title.setTextColor(0xffffffff); layout.addView(title);
        status=new TextView(owner); status.setTextColor(0xffffdf80); status.setText("正在加载随机广告…"); layout.addView(status);
        FrameLayout frame=new FrameLayout(owner); video=new VideoView(owner);
        frame.addView(video,new FrameLayout.LayoutParams(-1,-1,Gravity.CENTER)); layout.addView(frame,new LinearLayout.LayoutParams(-1,0,1));
        retry=new Button(owner); retry.setText("重试"); retry.setVisibility(View.GONE); layout.addView(retry);
        exit=new Button(owner); exit.setText("放弃观看（不领取）"); exit.setOnClickListener(view -> finish(null)); layout.addView(exit);
        setContentView(layout);
        getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.MATCH_PARENT);
        video.setOnPreparedListener(player -> {
            prepared=true; duration=player.getDuration(); player.setLooping(false);
            if(foreground) video.start();
            main.removeCallbacks(clock); main.post(clock);
        });
        video.setOnCompletionListener(player -> { if(!finished) { completed=true; claim(); } });
        video.setOnErrorListener((player,what,extra) -> {
            if(finished) return true;
            prepared=false; main.removeCallbacks(clock);
            status.setText("视频播放失败，未领取奖励。请检查网络后重新播放。");
            retry.setVisibility(View.VISIBLE); retry.setText("重新播放"); retry.setOnClickListener(view -> loadVideo()); return true;
        });
        startTask();
    }
    private void startTask() {
        api.startAd(request,kind,round,(data,error) -> {
            if(finished) return;
            if(error!=null) { failure(error.getMessage(),this::startTask); return; }
            token=data.optString("token");
            String filename=data.optString("video");
            video.setTag(filename); duration=data.optInt("durationMs"); loadVideo();
        });
    }
    private void loadVideo() {
        if(finished) return;
        retry.setVisibility(View.GONE); status.setText("正在缓冲广告…"); completed=false; prepared=false;
        video.stopPlayback();
        Uri uri=new Uri.Builder().scheme("http").encodedAuthority(api.host+":"+api.port)
                .appendPath("api").appendPath("shop").appendPath("video").appendPath(String.valueOf(video.getTag())).build();
        video.setVideoURI(uri);
    }
    private void claim() {
        if(finished) return;
        status.setText("观看完成，正在确认"+(kind.equals("coins")?"200点券奖励…":"复活资格…"));
        retry.setVisibility(View.GONE); exit.setEnabled(false);
        api.completeAd(token,(data,error) -> {
            if(finished) return;
            if(error!=null) { exit.setEnabled(true); failure(error.getMessage(),this::claim); return; }
            finish(token);
        });
    }
    private void failure(String message,Runnable action) {
        status.setText(message); retry.setVisibility(View.VISIBLE); retry.setText("重试"); retry.setOnClickListener(view -> { retry.setVisibility(View.GONE); action.run(); });
    }
    public void foreground(boolean active) {
        foreground=active;
        if(video==null || finished || completed) return;
        if(active && prepared) video.start(); else if(prepared) video.pause();
    }
    private void finish(String grant) {
        if(finished) return;
        finished=true; main.removeCallbacksAndMessages(null);
        if(video!=null) video.stopPlayback();
        super.dismiss(); result.accept(grant);
    }
    @Override public void dismiss() { finish(null); }
    @Override public void onBackPressed() {
        if(exit!=null && exit.isEnabled()) new AlertDialog.Builder(owner).setMessage("提前退出不会获得本次奖励，确定退出？")
                .setPositiveButton("退出",(dialog,which)->finish(null)).setNegativeButton("继续观看",null).show();
    }
}
