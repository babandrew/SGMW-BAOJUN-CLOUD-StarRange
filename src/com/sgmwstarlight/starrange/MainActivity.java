package com.sgmwstarlight.starrange;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.Window;
import android.widget.LinearLayout;
import android.widget.TextView;
import static com.sgmwstarlight.starrange.MileageUi.*;

/** A normal full-size app window. Only the energy help sheet is a dialog. */
public final class MainActivity extends Activity implements Dashboard.Actions {
    static final String SHOW_MILEAGE="com.sgmwstarlight.starrange.SHOW_MILEAGE";
    private final Handler main = new Handler(Looper.getMainLooper());
    private MileageUi ui;
    private SharedPreferences prefs;
    private Dashboard dashboard;
    private Dialog sheet;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        prefs=getSharedPreferences("settings",MODE_PRIVATE);
        Boot.startIfEnabled(this);
        if (getIntent().getBooleanExtra("start",false)) {
            finish();
            overridePendingTransition(0,0);
            return;
        }
        ui=new MileageUi(this);
        Window window=getWindow();
        // One background behind the page, the 80 px status bar and the 88 px OEM
        // shortcut strip, so neither shows as an empty band. The content keeps
        // its position below the system icons.
        window.setBackgroundDrawable(Dashboard.backdrop(ui));
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(ui.bg);
        boolean fromCard=SHOW_MILEAGE.equals(getIntent().getAction());
        dashboard=new Dashboard(this,prefs,this,fromCard || state==null?Dashboard.SUMMARY:state.getInt("page"));
        setContentView(dashboard);
        applyTopInset(dashboard);
        setBarsAppearance(window, ui.night);
        // First launch on Yunduo (Android 9, privileged permission missing):
        // offer the one-tap system setup. On other builds this does nothing.
        SelfInstall.maybeOffer(this);
    }

    // The OEM status bar (102 px here) is drawn over the activity because the
    // translucent status color lets the decor start at y=0, and the Android 9
    // window manager reports a zero top system inset to the view hierarchy.
    // Reserve the real status_bar_height only when the root actually starts at
    // the top of the screen, so platforms that already inset the content stay
    // unchanged.
    private static void applyTopInset(View root) {
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int top = insets.getSystemWindowInsetTop();
            if (top > 0 && v.getPaddingTop() != top) {
                v.setPadding(v.getPaddingLeft(), top,
                        v.getPaddingRight(), v.getPaddingBottom());
            }
            return insets;
        });
        root.requestApplyInsets();
        root.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                root.getViewTreeObserver().removeOnPreDrawListener(this);
                int[] location = new int[2];
                root.getLocationOnScreen(location);
                if (location[1] == 0 && root.getPaddingTop() == 0) {
                    int id = root.getResources().getIdentifier("status_bar_height", "dimen", "android");
                    int height = id > 0 ? root.getResources().getDimensionPixelSize(id) : 0;
                    if (height > 0) {
                        root.setPadding(root.getPaddingLeft(), height,
                                root.getPaddingRight(), root.getPaddingBottom());
                    }
                }
                return true;
            }
        });
    }

    // API 30+ WindowInsetsController does not exist on Android 9 head units.
    // Use reflection on newer systems so older ART never resolves the class,
    // and the legacy system UI flags on API 25..29.
    private static void setBarsAppearance(Window window, boolean night) {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                Object controller = Window.class.getMethod("getInsetsController").invoke(window);
                if (controller != null) {
                    Class<?> type = Class.forName("android.view.WindowInsetsController");
                    int mask = type.getField("APPEARANCE_LIGHT_STATUS_BARS").getInt(null)
                            | type.getField("APPEARANCE_LIGHT_NAVIGATION_BARS").getInt(null);
                    type.getMethod("setSystemBarsAppearance", int.class, int.class)
                            .invoke(controller, night ? 0 : mask, mask);
                    return;
                }
            } catch (ReflectiveOperationException | RuntimeException unavailable) {
                /* fall through to legacy flags */
            }
        }
        int flags = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        if (Build.VERSION.SDK_INT >= 26) flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        window.getDecorView().setSystemUiVisibility(night ? 0 : flags);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (SHOW_MILEAGE.equals(intent.getAction()) && dashboard!=null) {
            if (sheet!=null) sheet.dismiss();
            dashboard.switchPage(Dashboard.SUMMARY);
        }
    }

    @Override public void closePage() { finish(); }

    @Override public void onBackPressed() {
        if (dashboard!=null && dashboard.page()!=Dashboard.SUMMARY) dashboard.switchPage(Dashboard.SUMMARY);
        else super.onBackPressed();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        if (dashboard!=null) state.putInt("page",dashboard.page());
    }

    private LinearLayout openSheet(String title) {
        if (sheet!=null) sheet.dismiss();
        Dialog dlg=new Dialog(this);
        sheet=dlg;
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dlg.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        dlg.getWindow().setDimAmount(0.40f);
        LinearLayout body=ui.line(true);
        body.setBackground(round(ui.sheet,32));
        body.setPadding(40,26,40,28);
        LinearLayout head=ui.line(false);
        head.addView(ui.text(title,31,ui.ink,true),weighted(0,64,1));
        MileageUi.Mark close=ui.mark(CLOSE,ui.ink);
        close.setPadding(12,12,12,12);
        close.setBackground(touch(ui.bg,28));
        close.setContentDescription("关闭");
        close.setOnClickListener(v->dlg.dismiss());
        head.addView(close,lp(56,56));
        body.addView(head,lp(MATCH,68));
        ui.gap(body,1,12);
        dlg.setContentView(body);
        dlg.setCanceledOnTouchOutside(true);
        dlg.setOnDismissListener(d->{ if (d==sheet) sheet=null; });
        return body;
    }

    private void showSheet() {
        sheet.show();
        sheet.getWindow().setLayout(760,WRAP);
    }

    @Override public void showEnergyInfo() {
        LinearLayout body=openSheet("能耗说明");
        String[][] lines={
                {"本次行程","首次挂入 D 或 R 挡开始，换挡和停车不清零，熄火关车机后清零。"},
                {"消耗续航","按当前电耗折算的续航消耗，与实际行驶对比可看出打了几折。"},
                {"行驶能耗","电池净用电，已扣除动能回收，不含 P 挡用电。"},
                {"空调与设备","车辆不提供这项数据，按静止时测得的功率推算。"},
                {"高于 / 低于平均","与长期平均电耗相比。"}};
        for(String[] line:lines) setupLine(body,line[0],line[1]);
        showSheet();
    }

    private void setupLine(LinearLayout body,String name,String reason) {
        body.addView(ui.text(name,23,ui.ink,true),lp(MATCH,39));
        body.addView(ui.text(reason,19,ui.muted,false),lp(MATCH,38));
        ui.gap(body,1,12);
    }

    private final Runnable refresh=new Runnable() {
        @Override public void run() {
            if(dashboard==null || isFinishing()) return;
            Reading r=RangeService.latest;
            dashboard.update(r,RangeService.journeys);
            main.postDelayed(this,1000);
        }
    };

    @Override protected void onResume(){
        super.onResume();
        if(dashboard!=null) {
            RangeService.watched=true;
            refresh.run();
        }
    }
    @Override protected void onPause(){
        RangeService.watched=false;
        main.removeCallbacks(refresh);
        super.onPause();
    }
    @Override protected void onDestroy() {
        if(sheet!=null)sheet.dismiss();
        super.onDestroy();
    }
}
