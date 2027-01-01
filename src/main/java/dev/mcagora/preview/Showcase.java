package dev.mcagora.preview;

import dev.mcagora.application.MenuState;
import dev.mcagora.application.PlayerHub;
import dev.mcagora.util.Money;
import dev.mcagora.util.Result;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import static dev.mcagora.application.PlayerHub.Action.SHOP_BUY;

/** 一个查看者的内存剧本；仅依赖值对象。游戏和导出器共用相同的格位、文案、交互。 */
public final class Showcase {
    public record Cell(int slot, String icon, String material, String name, List<String> lore, String action) {}
    public record Frame(String title, List<Cell> cells, boolean waiting, boolean sound) {}

    enum Icon {
        crest("NETHER_STAR"), book("BOOK"), shop("CHEST"), home("OAK_DOOR"), wallet("GOLD_INGOT"),
        mail("PAPER"), quest("WRITABLE_BOOK"), compass("COMPASS"), guild("BLUE_BANNER"), back("ARROW"),
        close("RED_DYE"), confirm("LIME_DYE"), plus("EMERALD"), minus("BRICK"), disabled("BARRIER"),
        wait("CLOCK"), selected("LIME_STAINED_GLASS_PANE"), grass("GRASS_BLOCK"), here("LODESTONE"),
        bread("BREAD"), border("GRAY_STAINED_GLASS_PANE"), sound("NOTE_BLOCK"), all("BOOKSHELF"), star("AMETHYST_SHARD");
        final String material;
        Icon(String material) { this.material = material; }
    }

    private enum Page {
        BOOK("冒险手册"), ALL("全部功能"), SHOP("补给商店"), QUOTE("数量确认"),
        HOME("家园选地"), QUEST("林场委托"), GUILD("干部收件箱"), MAIL("旅行邮箱");
        final String title;
        Page(String title) { this.title = title; }
    }

    private enum Item {
        BREAD(Icon.bread, "面包", 400), COMPASS(Icon.compass, "指南针", 1800);
        final Icon icon;
        final String label;
        final long price;
        Item(Icon icon, String label, long price) { this.icon = icon; this.label = label; this.price = price; }
    }

    private final ArrayDeque<Page> history = new ArrayDeque<>();
    private final Map<Integer, Cell> grid = new TreeMap<>();
    private Page page = Page.BOOK;
    private boolean officer, poor, hidden, started, paused, tracked, closed;
    private boolean sound = true;
    private boolean shortcut;
    private Plots plots;
    private Item item = Item.BREAD;
    private int quantity = 4;
    private long balance;
    private MenuState state;
    private PlayerHub.Quote receipt;
    private String notice = "";

    public Showcase(boolean officer, boolean poor) {
        this.officer = officer;
        plots = new Plots(officer);
        funds(poor);
    }

    private void funds(boolean low) {
        poor = low;
        balance = poor ? 600 : 125000;
        receipt = null;
        state = null;
    }

    public boolean closed() { return closed; }
    boolean shortcut() { return shortcut; }
    void reopen() { closed = false; }
    boolean waiting() { return state != null && state.phase() == MenuState.Phase.SUBMITTING; }

    public Frame frame() {
        grid.clear();
        if (page != Page.HOME) {
            for (int i = 0; i < 9; i++) put(i, Icon.border, " ", "");
            put(4, Icon.crest, officer ? "青杉会 · 干部" : "初来小镇 · 未入会", "", "独立样板，不改实物和资产");
            put(8, Icon.wallet, "可用 " + Money.format(balance), "", "个人钱包 · 金币", "冻结 0.00");
        }
        switch (page) {
            case BOOK -> book();
            case ALL -> {
                entrances();
                put(11, Icon.mail, "旅行邮箱", "mail");
                if (officer) put(15, Icon.guild, "入会申请", "guild");
            }
            case SHOP -> {
                for (Item good : Item.values()) {
                    put(good == Item.BREAD ? 20 : 24, good.icon, good.label, good.icon.name(),
                            "单价 " + Money.format(good.price) + " 金币", "选择数量并核对实付");
                }
            }
            case QUOTE -> quotePage();
            case HOME -> home();
            case QUEST -> {
                put(22, Icon.quest, "林场 · 收集原木", "", "前往东门外林场", "采集 12 个橡木原木", "只计采集，不会收走", "示例报酬 60 金币");
                put(40, tracked ? Icon.selected : Icon.confirm, tracked ? "已追踪 · 取消" : "追踪此委托", "track", "仅在手册中切换标记");
            }
            case MAIL -> put(22, Icon.mail, officer ? "一封家书" : "没有待领邮件", "", officer ? "家园扩建图纸已送达" : "可返回手册继续旅程");
            case GUILD -> put(22, Icon.guild, "入会申请 · 阿林", "", "申请人：矿工阿林", "仅干部可读，不执行审批");
        }
        if (!notice.isEmpty()) put(47, Icon.star, notice, "", "仅本次预演");
        if (!history.isEmpty()) put(45, Icon.back, page == Page.QUOTE && receipt == null ? "取消 · 返回商店" : "返回 · " + history.peek().title, "back");
        if (page != Page.BOOK) put(46, Icon.book, "回到手册", "handbook");
        put(48, Icon.all, "全部功能", page == Page.ALL ? "" : "all");
        put(49, Icon.sound, "短音效 · " + (sound ? "开" : "关"), "sound", "点击切换");
        put(50, Icon.compass, "潜行换手 · " + (shortcut ? "开" : "关"), "shortcut", "开启后可用潜行换手打开", "关闭保留原版换手");
        put(51, Icon.crest, officer ? "切回新人" : "切为干部", "role", "重置旅程、选地与样例钱包");
        put(52, Icon.wallet, poor ? "换充足余额" : "换缺钱样例", "funds", "切换钱包并清除样例小票");
        put(53, Icon.close, "收起手册", "close", "重开恢复本页，离线清空");
        return new Frame("样板 · " + page.title, List.copyOf(grid.values()), waiting(), sound);
    }

    private void put(int slot, Icon icon, String name, String action, String... lore) {
        grid.put(slot, new Cell(slot, icon.name(), icon.material, name, List.of(lore), waiting() ? "" : action));
    }

    private void book() {
        if (officer) {
            put(10, Icon.mail, "家书 · 1 封", "mail", "查看送达消息");
            put(12, Icon.guild, "入会申请 · 1 人", "guild", "干部专属");
            if (!hidden) {
                if (poor || tracked) put(14, Icon.quest, tracked ? "追踪 · 林场" : "做委托赚金币", "quest");
                else put(14, Icon.home, "扩建家园", "home", "尚余 1 块已购额度");
            }
            put(16, Icon.star, hidden ? "恢复常规建议" : "隐藏常规建议", "hide", "保留收件和入会提醒");
        } else {
            put(10, Icon.book, paused ? "继续旅程" : started ? "第二步 · 去林场" : "第一步 · 开始", paused || started ? "continue" : "start",
                    "一 · 认识手册", "二 · 委托赚金币", "三 · 找地安家");
            if (!paused) put(12, Icon.back, "跳过引导", "skip", "随时回来继续");
            if (!paused && started) put(14, Icon.home, "第三步 · 安家", "home", "前 4 块免费，可分批选");
        }
        entrances();
    }

    private void entrances() {
        put(29, Icon.shop, "补给商店", "shop");
        put(31, Icon.home, "家园选地", "home");
        put(33, Icon.quest, tracked ? "已追踪 · 林场" : "林场委托", "quest");
    }

    private PlayerHub.Quote quote() {
        var example = new PlayerHub.Summary(new UUID(0, 0), "样例", balance, 0, null, null, true, 0,
                List.of(new PlayerHub.Option(SHOP_BUY, "购买商品", true, null)));
        return example.quote(SHOP_BUY, item.label, quantity, item.price, 0).value;
    }

    private void quotePage() {
        var q = receipt != null ? receipt : quote();
        String after = q.afterCents() == null ? "还差 " + Money.format(q.shortfallCents()) : "余 " + Money.format(q.afterCents());
        String[] bill = {"单价 " + Money.format(q.unitCents()) + " 金币", "手续费 " + Money.format(q.feeCents()),
                "实付 " + Money.format(q.amountCents()), "可用 " + Money.format(q.beforeCents()), after, "冻结 0.00 不变"};
        put(22, item.icon, "购买 " + item.label + " × " + quantity, "", bill);
        if (receipt != null) {
            put(40, Icon.selected, "预演完成 · 未发货", "back", "仅更新样例钱包", "点击回到商店");
        } else if (waiting()) {
            put(40, Icon.wait, "正在预演，请稍候", "", "请勿重复提交");
        } else {
            put(20, quantity == 1 ? Icon.disabled : Icon.minus, quantity == 1 ? "最少 1 件" : "减 1", quantity == 1 ? "" : "minus");
            put(24, quantity == 64 ? Icon.disabled : Icon.plus, quantity == 64 ? "最多 64 件" : "加 1", quantity == 64 ? "" : "plus");
            put(30, Icon.minus, "改为 1 件", "one");
            put(32, Icon.plus, "改为 64 件", "max");
            if (q.shortfallCents() > 0) {
                put(40, Icon.quest, after + " · 看委托", "quest", "余额不足，不会扣款", "可减少数量或查看委托");
            } else {
                put(40, Icon.confirm, "确认预演 · 不发货", "buy", bill);
            }
        }
    }

    private void home() {
        put(0, Icon.compass, "上北下南 · 左西右东", "", "正中脚下，选中发光", "草地可选，屏障禁领", "勾或玻璃表示已选", "点击选取，再点撤选");
        for (int slot = 1; slot <= 43; slot++) {
            if (slot % 9 == 0 || slot % 9 == 8) continue;
            String reason = plots.blocked(slot);
            boolean here = slot == 22;
            String where = (here ? "脚下 " : "") + Plots.coordinate(slot);
            if (reason != null) {
                put(slot, Icon.disabled, "禁领 " + where, "", reason);
            } else if (plots.contains(slot)) {
                String edges = plots.outerDirections(slot);
                Icon marker = plots.bounds && !edges.isEmpty() ? Icon.border : Icon.selected;
                String detail = edges.isEmpty() ? "内部" : "边线：" + edges;
                put(slot, here ? Icon.here : marker, "已选 " + where, "land:" + slot,
                        plots.bounds ? detail : "每块 16 × 16 格", "再点撤选");
            } else {
                put(slot, here ? Icon.here : Icon.grass, "可领 " + where, "land:" + slot,
                        slot < 9 ? "北坡 · 草甸" : "河谷 · 草地", "点击选取");
            }
        }
        put(8, Icon.home, "已选 " + plots.count() + " 块", "", "面积 " + 256 * plots.count() + " 格", "已占 " + plots.occupied + " / 额度 " + plots.quota, "个人上限 36 块");
        put(17, Icon.border, plots.bounds ? "收起边线" : "预览边线", "bounds", "悬停已选格查外缘", "仅在本图显示");
        put(26, Icon.close, "清空选择", "clear");
        var b = plots.bill();
        var lines = new ArrayList<String>();
        lines.add("用已有额度 " + b.spareUsed() + " 块");
        if (b.first() > 0) lines.add("第 5–9 块：" + b.first() + " × 150");
        if (b.second() > 0) lines.add("第 10–16 块：" + b.second() + " × 350");
        if (b.third() > 0) lines.add("第 17–25 块：" + b.third() + " × 700");
        if (b.last() > 0) lines.add("第 26–36 块：" + b.last() + " × 1200");
        long remaining = balance - b.coins() * 100;
        lines.add("可用 " + Money.format(balance));
        lines.add((remaining < 0 ? "还差 " : "预计余 ") + Money.format(Math.abs(remaining)));
        lines.add("一次付清，免日租");
        put(35, Icon.wallet, "扩建 " + b.coins() + " 金币", "", lines.toArray(String[]::new));
        String problem = plots.problem();
        if (problem != null) put(44, Icon.disabled, problem, "", "相邻区块须共边");
        else if (remaining < 0) put(44, Icon.quest, "缺钱 · 去委托", "quest", "也可撤选部分地块");
        else put(44, Icon.confirm, "预演 · 不认领", "preview", "扩建 " + plots.count() + " 块", "预计支付 " + b.coins() + " 金币", "不扣款，不改世界");
    }

    private void go(Page next) {
        if (page == next) return;
        if (history.contains(next)) {
            do { page = history.pop(); } while (page != next);
        } else {
            history.push(page);
            page = next;
        }
    }

    /** 只解释当前视图上的动作。调用方不能传入价格、数量、用户或任意字符串命令。 */
    public void click(int slot) {
        if (closed || waiting()) return;
        frame();
        Cell cell = grid.get(slot);
        if (cell == null || cell.action.isEmpty()) return;
        notice = "";
        switch (cell.action) {
            case "back" -> page = history.pop();
            case "handbook" -> go(Page.BOOK);
            case "all" -> go(Page.ALL);
            case "close" -> closed = true;
            case "sound" -> sound = !sound;
            case "shortcut" -> shortcut = !shortcut;
            case "role" -> {
                officer = !officer;
                plots = new Plots(officer);
                paused = started = hidden = tracked = false;
                funds(poor);
                go(Page.BOOK);
            }
            case "funds" -> funds(!poor);
            case "hide" -> hidden = !hidden;
            case "skip" -> paused = true;
            case "start", "continue" -> {
                if (started && !paused) go(Page.QUEST);
                else { started = true; paused = false; notice = "已认识手册 · 去林场"; }
            }
            case "shop" -> go(Page.SHOP);
            case "home" -> go(Page.HOME);
            case "mail" -> go(Page.MAIL);
            case "guild" -> go(Page.GUILD);
            case "quest" -> go(Page.QUEST);
            case "track" -> tracked = !tracked;
            case "bread", "compass" -> {
                item = cell.action.equals("bread") ? Item.BREAD : Item.COMPASS;
                quantity = 4;
                receipt = null;
                state = null;
                go(Page.QUOTE);
            }
            case "plus" -> quantity++;
            case "minus" -> quantity--;
            case "max" -> quantity = 64;
            case "one" -> quantity = 1;
            case "buy" -> {
                var context = new MenuState.Context(page.name(), 0, item.label, String.valueOf(quantity));
                state = MenuState.loading(context).loaded(Result.success(null), false).submit(UUID.randomUUID()).value;
            }
            case "bounds" -> plots.bounds = !plots.bounds;
            case "clear" -> plots.clear();
            case "preview" -> { plots.bounds = true; notice = "边线已标 · 未认领"; }
            default -> { if (cell.action.startsWith("land:")) plots.toggle(slot); }
        }
    }

    public void finish() {
        if (!waiting()) return;
        state = state.finish(state.operationId(), Result.success(null));
        receipt = quote();
        balance = receipt.afterCents();
    }
}
