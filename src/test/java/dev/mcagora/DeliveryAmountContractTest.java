package dev.mcagora;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 2026-12-24 D-047 回归守卫：市场数量平方复制的根因是“bytes 里带整组 amount，quantity 又记一遍”。
 * 无 Bukkit 运行端无法直接解码真实 ItemStack，本测试在源码层锁定数量契约：
 * 1) {@code ItemCodec.encode} 必须先归一化为单件再序列化；
 * 2) {@code DeliveryFlow} 的两条发放路径（待投递/邮箱领取）都先强制 amount=1，再按 quantity 循环；
 * 3) 商店模板与挂单数量走独立 quantity 字段。
 */
class DeliveryAmountContractTest {

    private static String read(String relative) throws Exception {
        return Files.readString(Path.of(relative), StandardCharsets.UTF_8);
    }

    @Test
    void encodeNormalizesToSingleUnitBeforeSerialization() throws Exception {
        String codec = read("src/main/java/dev/mcagora/market/ItemCodec.java");
        int setOne = codec.indexOf("unit.setAmount(1)");
        int serialize = codec.indexOf("yaml.set(\"item\", item)");
        assertTrue(setOne > 0, "ItemCodec.encode 必须把克隆物品 setAmount(1)");
        assertTrue(serialize > setOne, "必须先归一化单件，再序列化 item");
    }

    @Test
    void deliveryForcesUnitAmountBeforeBothLoops() throws Exception {
        String flow = read("src/main/java/dev/mcagora/market/DeliveryFlow.java");
        int firstSet = flow.indexOf("item.setAmount(1)");
        int firstLoop = flow.indexOf("for (int i = 0; i < total; i++)");
        int secondSet = flow.indexOf("item.setAmount(1)", firstSet + 1);
        int secondLoop = flow.indexOf("for (int i = 0; i < row.quantity(); i++)");
        assertTrue(firstSet > 0 && firstLoop > firstSet,
                "deliverOne：必须先 setAmount(1)，再按 total 循环 addItem");
        assertTrue(secondSet > firstSet && secondLoop > secondSet,
                "claim：必须先 setAmount(1)，再按 row.quantity() 循环 addItem");
        assertEquals(2, flow.split("item\\.setAmount\\(1\\)", -1).length - 1,
                "两条投递路径都必须有单件归一化");
    }

    @Test
    void shopAndMarketPassQuantitySeparatelyFromItemTemplate() throws Exception {
        String shop = read("src/main/java/dev/mcagora/command/ShopCommand.java");
        int template = shop.indexOf("new ItemStack(entry.material(), 1)");
        int enqueue = shop.indexOf("DeliveryService.enqueue(conn, u.uuid", template);
        assertTrue(template > 0 && enqueue > template,
                "商店购买应以 1 件模板 + 独立 qty 入队");
        String market = read("src/main/java/dev/mcagora/command/MarketCommand.java");
        assertTrue(market.contains("ItemCodec.encode(plugin, listed)"),
                "挂单仍经 ItemCodec.encode（已统一归一化单件）");
        assertTrue(market.contains("plugin.market().list(u.uuid, bytes, name, qty, unitPrice, now)"),
                "挂单数量必须作为独立 quantity 传给 MarketService.list");
        assertTrue(market.contains("ItemCodec.nameOf(item), item.getAmount()"),
                "上架失败回退：bytes 为单件模板，quantity 用原物品数量（item.getAmount()）");
    }
}
