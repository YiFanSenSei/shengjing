package org.shengjing.phone;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Bundle;

/** Public metadata from this installed build. Never infer a service number or a host. */
final class AppFiling {
    private static final AppFiling NONE=new AppFiling("","");
    private final String number, teamOrigin;

    private AppFiling(String number, String teamOrigin) {
        this.number=number;
        this.teamOrigin=teamOrigin;
    }
    String number() { return number; }
    String teamOrigin() { return teamOrigin; }
    boolean direct() { return BuildConfig.CLOUD_PLANS && !teamOrigin.isEmpty(); }

    static AppFiling read(Context context) {
        if (!BuildConfig.CLOUD_PLANS) return NONE;
        try {
            return parse(context.getPackageManager().getApplicationInfo(
                    context.getPackageName(),PackageManager.GET_META_DATA).metaData);
        } catch (PackageManager.NameNotFoundException | SecurityException unavailable) {
            return NONE;
        }
    }

    static AppFiling parse(Bundle data) {
        if (data==null) return NONE;
        String number=data.getString("shengjing.appFiling","");
        if (!number.matches("[京津冀晋蒙辽吉黑沪苏浙皖闽赣鲁豫鄂湘粤桂琼渝川贵云藏陕甘青宁新]ICP备[0-9]{6,12}号-[1-9][0-9]{0,4}A")) return NONE;
        String origin=data.getString("shengjing.teamOrigin","");
        boolean usable=PlanWire.validEndpoint(origin) && origin.matches("https://[A-Za-z0-9.-]+\\.[A-Za-z]{2,63}");
        return new AppFiling(number,usable ? origin : "");
    }
}
