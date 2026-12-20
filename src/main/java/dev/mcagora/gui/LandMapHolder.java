package dev.mcagora.gui;

import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;

/** 领地地图 GUI 容器（决策 D-039）：区块窗口翻页 / 租地设置 / 区块管理三种屏幕。 */
public final class LandMapHolder extends MenuHolder {

    public enum Screen { MAP, RENT_SETUP, MANAGE }

    public final Screen screen;
    /** MAP：窗口左上角区块坐标；RENT_SETUP/MANAGE：目标区块坐标。 */
    public final int cx0;
    public final int cz0;
    /** 目标区块 64 位 key（MAP 屏为 -1）。 */
    public final long plotKey;
    /** RENT_SETUP 当前选择。 */
    public boolean premium;
    public int days;
    /** 点击路由委托（创建时注入）。 */
    public final LandMapPanel panel;

    private LandMapHolder(Screen screen, int cx0, int cz0, long plotKey, boolean premium, int days,
                          LandMapPanel panel) {
        this.screen = screen;
        this.cx0 = cx0;
        this.cz0 = cz0;
        this.plotKey = plotKey;
        this.premium = premium;
        this.days = days;
        this.panel = panel;
    }

    public static LandMapHolder map(LandMapPanel panel, int cx0, int cz0) {
        return new LandMapHolder(Screen.MAP, cx0, cz0, -1, false, 7, panel);
    }

    public static LandMapHolder rentSetup(LandMapPanel panel, long plotKey, int cx, int cz,
                                          boolean premium, int days) {
        return new LandMapHolder(Screen.RENT_SETUP, cx, cz, plotKey, premium, days, panel);
    }

    public static LandMapHolder manage(LandMapPanel panel, long plotKey, int cx, int cz) {
        return new LandMapHolder(Screen.MANAGE, cx, cz, plotKey, false, 7, panel);
    }

    @Override
    public void handleClick(Player player, InventoryClickEvent event, String action) {
        panel.handleClick(player, event, action);
    }
}
