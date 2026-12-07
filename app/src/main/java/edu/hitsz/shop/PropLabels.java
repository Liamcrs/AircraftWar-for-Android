package edu.hitsz.shop;

import edu.hitsz.aircraftwar.R;

public final class PropLabels {
    private PropLabels() { }
    public static final String[] IDS={"Blood","Bullet","BulletPlus","Bomb","Freeze"};
    public static final String[] NAMES={"血包","散射","环射","炸弹","冰冻"};
    public static int icon(String id) {
        switch(id) {
            case "Blood": return R.drawable.prop_blood;
            case "Bullet": return R.drawable.prop_bullet;
            case "BulletPlus": return R.drawable.prop_bullet_plus;
            case "Bomb": return R.drawable.prop_bomb;
            default: return R.drawable.prop_freeze;
        }
    }
}
