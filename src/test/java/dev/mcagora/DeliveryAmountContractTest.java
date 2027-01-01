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
 * 2) {@code DeliveryFlow} 的共用发放适配器先强制 amount=1，再按 quantity 循环；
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
    void bothFlowsShareOneNormalizedInventoryAdapter() throws Exception {
        String flow = read("src/main/java/dev/mcagora/market/DeliveryFlow.java");
        int firstSet = flow.indexOf("item.setAmount(1)");
        assertTrue(firstSet > 0 && flow.indexOf("addItem(item.clone())") > firstSet);
        assertEquals(2, flow.split("inventory\\(plugin\\)", -1).length - 1,
                "邮箱和待投递都必须经过同一归一化适配器；循环数量另有行为回归");
    }

    @Test
    void shopAndMarketPassQuantitySeparatelyFromItemTemplate() throws Exception {
        String shop = read("src/main/java/dev/mcagora/shop/TradeActions.java");
        String trade = read("src/main/java/dev/mcagora/shop/TradeService.java").replaceAll("\\s+", " ");
        String inventory = read("src/main/java/dev/mcagora/shop/ShopSellOps.java");
        assertTrue(shop.contains("new ItemStack(entry.material(), 1)")
                && trade.contains("order.quantity, DeliveryService.REASON_SHOP"), "单件模板 + 独立购买量");
        assertTrue(inventory.contains("ItemCodec.encode("), "挂单快照保留单件模板");
        assertTrue(trade.contains("market.listInTx(") && trade.contains("order.quantity, order.unitCents"),
                "挂单数量单独传递");
        assertTrue(trade.contains("order.item.name, removed,"), "失败时只退回实际移除量");
    }
}
