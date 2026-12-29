package com.sgmwstarlight.starrange;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import static com.sgmwstarlight.starrange.MileageUi.*;

/** Full activity content: 行程汇总 and 行程能耗 only. Statistics-only build, no widget or settings. */
final class Dashboard extends LinearLayout {
    interface Actions {
        void closePage();
        void showEnergyInfo();
    }

    static final int SUMMARY=0, ENERGY=1;
    private static final String[] TITLES={"行程汇总","行程能耗"};
    private static final int[] GLYPHS={ROUTE,WHEEL};
    private final MileageUi ui;
    private final Actions actions;
    private final SummaryPage summary;
    private final EnergyPage energyPage;
    private final LinearLayout[] nav = new LinearLayout[2];
    private final TextView[] navText = new TextView[2];
    private final Mark[] navMarks = new Mark[2];
    private int page;
    private Reading reading = Reading.MISSING;
    private Journey.Snapshot journeys;

    Dashboard(Context context, SharedPreferences prefs, Actions actions, int first) {
        super(context);
        this.actions=actions;
        ui=new MileageUi(context);
        setOrientation(HORIZONTAL);

        LinearLayout rail=ui.line(true);
        rail.setPadding(28,30,28,40);
        addView(rail,lp(398,MATCH));
        LinearLayout heading=ui.line(false);
        heading.setPadding(10,0,0,0);
        Mark exit=ui.mark(BACK,ui.ink);
        exit.setPadding(14,14,14,14);
        exit.setBackground(touch(ui.night?0x1cffffff:0x90ffffff,34));
        exit.setContentDescription("返回桌面");
        exit.setOnClickListener(v -> actions.closePage());
        heading.addView(exit,lp(64,64));
        ui.gap(heading,18,1);
        heading.addView(ui.text("行程与能耗",38,ui.ink,false),lp(WRAP,MATCH));
        rail.addView(heading,lp(MATCH,78));
        ui.gap(rail,1,48);
        for(int i=0;i<nav.length;i++) {
            int target=i;
            LinearLayout option=nav[i]=ui.line(false);
            option.setPadding(30,0,10,0);
            navMarks[i]=ui.mark(GLYPHS[i],ui.icon);
            option.addView(navMarks[i],lp(34,34));
            ui.gap(option,22,1);
            navText[i]=ui.text(TITLES[i],28,ui.ink,false);
            option.addView(navText[i],lp(WRAP,MATCH));
            option.setOnClickListener(v -> switchPage(target));
            rail.addView(option,lp(MATCH,86));
            ui.gap(rail,1,12);
        }
        rail.addView(new View(context),weighted(1,0,1));

        FrameLayout deck=new FrameLayout(context);
        addView(deck,weighted(0,MATCH,1));
        energyPage=new EnergyPage(ui,prefs,actions::showEnergyInfo);
        energyPage.setPadding(40,26,44,28);
        summary=new SummaryPage(ui,charge->{
            energyPage.select(charge);
            switchPage(ENERGY);
        });
        summary.setPadding(40,26,44,28);
        deck.addView(summary,new FrameLayout.LayoutParams(MATCH,MATCH));
        deck.addView(energyPage,new FrameLayout.LayoutParams(MATCH,MATCH));
        switchPage(first);
        update(Reading.MISSING,null);
    }

    /** Belongs to the window, so it also covers the area under the status bar. */
    static GradientDrawable backdrop(MileageUi ui) {
        return new GradientDrawable(GradientDrawable.Orientation.TL_BR,new int[]{ui.rail,ui.bg});
    }

    int page() { return page; }

    void switchPage(int next) {
        page=next==ENERGY?ENERGY:SUMMARY;
        summary.setVisibility(page==SUMMARY?VISIBLE:GONE);
        energyPage.setVisibility(page==ENERGY?VISIBLE:GONE);
        for(int i=0;i<nav.length;i++) {
            boolean active=i==page;
            nav[i].setSelected(active);
            nav[i].setBackground(touch(active?ui.pick:0,18));
            navMarks[i].tint(active?ui.ink:ui.icon);
        }
        update(reading,journeys);
    }

    void update(Reading r, Journey.Snapshot next) {
        reading=r;
        journeys=next;
        if(page==SUMMARY) summary.update(r,journeys);
        else energyPage.update(journeys);
    }
}
