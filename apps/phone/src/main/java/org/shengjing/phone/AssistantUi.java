package org.shengjing.phone;

import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import org.shengjing.core.HomeRequest.Goal;
import org.shengjing.core.Policy.Kind;

/** Visuals for plans and reminders. Each action stays one native, labelled button. */
final class AssistantUi {
    private AssistantUi() {}

    static int icon(Goal goal) {
        return switch(goal) {
            case DELIVERY -> R.drawable.ic_helper_parcel;
            case FAMILY -> R.drawable.ic_helper_family;
            case GUEST -> R.drawable.ic_person;
            case VISIT -> R.drawable.ic_door;
            case CLOCK -> R.drawable.ic_helper_clock;
        };
    }

    private static Drawable glyph(PhoneScreen page,int icon,int color) {
        Drawable glyph=page.getDrawable(icon).mutate();
        // TextView reapplies its compound tint (including null) whenever the state
        // changes. A filter preserves each layer's own contrast against its tile.
        glyph.setColorFilter(new android.graphics.PorterDuffColorFilter(color,android.graphics.PorterDuff.Mode.SRC_IN));
        return glyph;
    }

    private static GradientDrawable plate(PhoneScreen page,int size,int radius,int fill) {
        GradientDrawable d=new GradientDrawable();
        d.setSize(page.dp(size),page.dp(size));
        d.setCornerRadius(page.dp(radius));
        d.setColor(fill);
        return d;
    }

    private static Drawable tile(PhoneScreen page,int icon) {
        boolean warm=icon==R.drawable.ic_helper_parcel || icon==R.drawable.ic_bell;
        int bg=warm ? (page.night?0xff45351b:0xfffce6c9) : page.soft();
        int fg=warm ? (page.night?page.BLUE:0xff934719) : page.BLUE;
        return tile(page,icon,bg,fg,40,13,8);
    }

    static Drawable tile(PhoneScreen page,int icon,int bg,int fg,int size,int radius,int padding){
        int side=page.dp(size), inset=page.dp(padding);
        LayerDrawable tile=new LayerDrawable(new Drawable[]{
                plate(page,size,radius,bg),page.getDrawable(icon)});
        // Mutating the parent recreates the vector from ConstantState, so tint the
        // actual child only after mutation. Otherwise dark mode gets its XML color.
        tile.mutate();
        tile.getDrawable(1).setColorFilter(new android.graphics.PorterDuffColorFilter(
                fg,android.graphics.PorterDuff.Mode.SRC_IN));
        tile.setLayerSize(0,side,side);
        tile.setLayerInset(1,inset,inset,inset,inset);
        tile.setBounds(0,0,side,side);
        return tile;
    }

    static void labelled(PhoneScreen page,TextView title,int icon) {
        if (page.largeType()) return;
        title.setCompoundDrawableTintList(null);
        title.setCompoundDrawablePadding(page.dp(10));
        title.setCompoundDrawablesRelative(tile(page,icon),null,null,null);
        title.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
    }

    static void row(PhoneScreen page,Button action,int icon,boolean raised) {
        int inset=raised?12:4;
        action.setBackground(Glass.control(page,raised ? Glass.SHEET : Glass.ROW,17));
        action.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        action.setPadding(page.dp(inset),page.dp(9),page.dp(inset),page.dp(9));
        action.setTextColor(page.INK);
        action.setTypeface(Typeface.DEFAULT,raised ? Typeface.BOLD : Typeface.NORMAL);
        page.type(action,raised?20:18,raised?66:54);
        if (page.largeType()) return;
        action.setCompoundDrawableTintList(null);
        Drawable next=glyph(page,R.drawable.ic_next,page.muted);
        next.setBounds(0,0,page.dp(19),page.dp(19));
        action.setCompoundDrawablePadding(page.dp(10));
        action.setCompoundDrawablesRelative(tile(page,icon),null,next,null);
    }

    static void quiet(PhoneScreen page,Button action) {
        action.setTextColor(page.muted);
        action.setBackground(Glass.control(page,Glass.ROW,16));
        page.type(action,17,48);
    }

    /** A short local prompt. It carries a real heading and can label an editor for TalkBack. */
    static TextView prompt(PhoneScreen page,LinearLayout parent,String question,String hint) {
        LinearLayout turn=new LinearLayout(page);
        turn.setGravity(Gravity.TOP);
        LinearLayout.LayoutParams place=new LinearLayout.LayoutParams(-1,-2);
        place.setMargins(0,page.dp(5),0,page.dp(8));
        parent.addView(turn,place);
        if(!page.largeType() && !page.elder){
            ImageView robin=new ImageView(page);
            robin.setImageResource(R.drawable.ic_shengjing);
            robin.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            robin.setBackground(plate(page,42,21,PhoneScreen.WHITE));
            robin.setPadding(page.dp(5),page.dp(5),page.dp(5),page.dp(5));
            LinearLayout.LayoutParams avatar=new LinearLayout.LayoutParams(page.dp(42),page.dp(42));
            avatar.setMarginEnd(page.dp(9));
            turn.addView(robin,avatar);
        }
        LinearLayout bubble=new LinearLayout(page);
        bubble.setOrientation(LinearLayout.VERTICAL);
        int r=page.dp(20),s=page.dp(5);
        GradientDrawable fill=plate(page,0,20,Glass.sheet(page.night));
        fill.setCornerRadii(new float[]{s,s,r,r,r,r,r,r});
        bubble.setBackground(fill);
        bubble.setPadding(page.dp(16),page.dp(12),page.dp(16),page.dp(13));
        turn.addView(bubble,new LinearLayout.LayoutParams(-2,-2));
        TextView label=page.heading(bubble,question,21);
        label.setPadding(0,0,0,0);
        if(!hint.isEmpty())page.text(bubble,hint,16).setPadding(0,page.dp(4),0,0);
        return label;
    }

    static void quote(PhoneScreen page,LinearLayout box,String phrase) {
        TextView view=page.text(box,phrase,18);
        GradientDrawable background=plate(page,0,20,page.soft());
        int r=page.dp(20), s=page.dp(4);
        background.setCornerRadii(new float[]{r,r,r,r,s,s,r,r});
        view.setBackground(background);
        view.setTextColor(page.INK);
        view.setPadding(page.dp(15),page.dp(12),page.dp(15),page.dp(12));
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-2,-2);
        params.gravity=Gravity.END;
        params.setMargins(page.largeType()?0:page.dp(12),page.dp(7),0,page.dp(10));
        view.setLayoutParams(params);
    }

    static void line(PhoneScreen page,LinearLayout box) {
        divider(page,box,0,6);
    }

    static void separator(PhoneScreen page,LinearLayout box) {
        // Start at the label, after the icon and its gap. Large type omits the icon.
        divider(page,box,page.largeType()?4:54,0);
    }

    private static void divider(PhoneScreen page,LinearLayout box,int start,int gap) {
        View divider=new View(page);
        divider.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        divider.setBackgroundColor(page.divider());
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-1,Math.max(1,page.dp(1)/2));
        params.setMarginStart(page.dp(start));
        params.topMargin=params.bottomMargin=page.dp(gap);
        box.addView(divider,params);
    }

    private static TextView centered(PhoneScreen page,LinearLayout box,String title,int size) {
        TextView text=page.heading(box,title,size);
        text.setGravity(Gravity.CENTER);
        text.setLayoutParams(new LinearLayout.LayoutParams(-1,-2));
        text.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        return text;
    }

    static void confirmation(PhoneScreen page,LinearLayout box,Goal goal) {
        ImageView check=new ImageView(page);
        check.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        check.setImageDrawable(glyph(page,R.drawable.ic_helper_check,page.onAccent()));
        check.setBackground(plate(page,56,28,page.BLUE));
        int pad=page.dp(12);
        check.setPadding(pad,pad,pad,pad);
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(page.dp(56),page.dp(56));
        params.gravity=Gravity.CENTER_HORIZONTAL;
        params.setMargins(0,page.dp(4),0,page.dp(8));
        box.addView(check,params);
        if(page.motionEnabled()){
            check.setScaleX(.82f);
            check.setScaleY(.82f);
            check.animate().scaleX(1).scaleY(1).setDuration(230)
                    .setInterpolator(new android.view.animation.OvershootInterpolator(1.1f)).start();
        }
        centered(page,box,switch(goal) {
            case DELIVERY -> "已确认快递或外卖到达";
            case FAMILY -> "已确认家人到达";
            case GUEST -> "已确认客人到达";
            case VISIT -> "已确认来访";
            case CLOCK -> "已确认处理闹钟";
        },page.largeType()?22:25);
    }

    static void alert(PhoneScreen page,LinearLayout box,Kind kind,String title,String time) {
        boolean large=page.largeType() || page.elder;
        box.setBackground(new Glass.Surface(page,Glass.ACCENT,20));
        ImageView badge=new ImageView(page);
        badge.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        boolean bell=kind==Kind.DOORBELL;
        if (bell) badge.setImageResource(R.drawable.ic_helper_chime);
        else {
            int icon=kind==Kind.KNOCK?R.drawable.ic_door:R.drawable.ic_helper_clock;
            badge.setImageDrawable(glyph(page,icon,page.night?page.BLUE:0xff8b4112));
            int pad=page.dp(14);
            badge.setPadding(pad,pad,pad,pad);
        }
        int size=large?52:72;
        badge.setBackground(plate(page,size,size/2,page.night?0xff503820:0xffffd697));
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(page.dp(size),page.dp(size));
        params.gravity=Gravity.CENTER_HORIZONTAL;
        params.setMargins(0,page.dp(4),0,page.dp(4));
        box.addView(badge,params);
        centered(page,box,title,large?22:27);
        TextView when=page.text(box,time,16);
        when.setGravity(Gravity.CENTER);
        when.setLayoutParams(new LinearLayout.LayoutParams(-1,-2));
        when.setPadding(0,0,0,page.dp(9));
    }

    // Never fade the entire scrolling form: changing group opacity can require an
    // offscreen layer, particularly costly at 2x text. Clock ticks never run this.
    static void reveal(PhoneScreen page,View target) {
        page.revealContent(target);
    }
}
