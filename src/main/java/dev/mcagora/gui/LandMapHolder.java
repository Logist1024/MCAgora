package dev.mcagora.gui;

import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;

/** 领地地图 GUI 容器（决策 D-011）：滑窗翻页 / 租地设置 / 地块管理三种屏幕。 */
public final class LandMapHolder extends MenuHolder {

    public enum Screen { MAP, RENT_SETUP, MANAGE }

    public final Screen screen;
    /** MAP：滑窗原点（cx0, cz0）；RENT_SETUP/MANAGE：目标地块。 */
    public final int cx0;
    public final int cz0;
    public final int plotId;
    /** RENT_SETUP 当前选择。 */
    public boolean premium;
    public int days;
    /** 点击路由委托（创建时注入）。 */
    public final LandMapPanel panel;

    private LandMapHolder(Screen screen, int cx0, int cz0, int plotId, boolean premium, int days,
                          LandMapPanel panel) {
        this.screen = screen;
        this.cx0 = cx0;
        this.cz0 = cz0;
        this.plotId = plotId;
        this.premium = premium;
        this.days = days;
        this.panel = panel;
    }

    public static LandMapHolder map(LandMapPanel panel, int cx0, int cz0) {
        return new LandMapHolder(Screen.MAP, cx0, cz0, -1, false, 7, panel);
    }

    public static LandMapHolder rentSetup(LandMapPanel panel, int plotId, int cx, int cz,
                                          boolean premium, int days) {
        return new LandMapHolder(Screen.RENT_SETUP, cx, cz, plotId, premium, days, panel);
    }

    public static LandMapHolder manage(LandMapPanel panel, int plotId, int cx, int cz) {
        return new LandMapHolder(Screen.MANAGE, cx, cz, plotId, false, 7, panel);
    }

    @Override
    public void handleClick(Player player, InventoryClickEvent event, String action) {
        panel.handleClick(player, event, action);
    }
}
