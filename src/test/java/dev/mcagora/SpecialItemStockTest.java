package dev.mcagora;

import dev.mcagora.special.SpecialCatalog;
import dev.mcagora.special.SpecialItemService;
import dev.mcagora.support.TestEnv;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * §6/§8.9 门禁：限量为 N 的物品并发购买恰好卖出 N；管理员发放同样扣减额度。
 */
class SpecialItemStockTest {

    private static final String YAML = """
            items:
              dragon-egg:
                name: "&5龙蛋雕像"
                category: COLLECTION
                material: DRAGON_EGG
                model-data: 20261007
                price: 5000.00
                limited: 3
              potion:
                name: "&c治疗圣水"
                category: CONSUMABLE
                material: HONEY_BOTTLE
                model-data: 20261005
                price: 80.00
                limited: 0
            """;

    private SpecialCatalog catalog() throws org.bukkit.configuration.InvalidConfigurationException {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.loadFromString(YAML);
        return new SpecialCatalog(yaml);
    }

    /** 编码器使用假字节（测试无 Bukkit；物品字节对领域层不透明）。 */
    private SpecialItemService service(TestEnv env, SpecialCatalog catalog) {
        return new SpecialItemService(env.db, env.queue, () -> catalog,
                new SpecialItemService.ItemEncoder() {
                    @Override
                    public byte[] encode(SpecialCatalog.Entry entry) {
                        return (entry.id() + ":unit").getBytes();
                    }

                    @Override
                    public String itemName(SpecialCatalog.Entry entry) {
                        return entry.id();
                    }
                });
    }

    @Test
    void concurrentLimitedBuysSellExactlyN() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            SpecialCatalog catalog = catalog();
            SpecialItemService svc = service(env, catalog);
            // 6 个买家，各充值；限量 3 件并发争购
            for (int i = 1; i <= 6; i++) {
                env.seed(TestEnv.uuid(i), "buyer" + i, 0);
                env.addFunds(TestEnv.uuid(i), 500_000);
            }
            List<CompletableFuture<dev.mcagora.util.Result<SpecialItemService.BuyResult>>> futures =
                    new ArrayList<>();
            for (int i = 1; i <= 6; i++) {
                futures.add(svc.buy(TestEnv.uuid(i), "dragon-egg", 1,
                        TestEnv.millis("2026-12-20T12:00")));
            }
            int wins = 0;
            for (var f : futures) {
                var r = f.get(10, TimeUnit.SECONDS);
                if (r.ok) wins++;
            }
            assertEquals(3, wins, "限量 3 件的并发购买必须恰好成交 3 件");
            assertEquals(0, svc.remainingAsync("dragon-egg").get(5, TimeUnit.SECONDS),
                    "售罄后余量为 0");
            // 买家的待投递记录恰 3 条
            var pending = env.delivery.takeUndeliveredBatch(10).get(5, TimeUnit.SECONDS);
            assertEquals(3, pending.size());
        }
    }

    @Test
    void adminGiveAlsoConsumesLimitedStock() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            SpecialCatalog catalog = catalog();
            SpecialItemService svc = service(env, catalog);
            env.seed(TestEnv.uuid(1), "winner", 0);
            env.seed(TestEnv.uuid(2), "vip", 0);
            env.addFunds(TestEnv.uuid(1), 2_000_000);
            // 买 2 件（限 3）
            awaitOk2(svc.buy(TestEnv.uuid(1), "dragon-egg", 1, 0));
            awaitOk2(svc.buy(TestEnv.uuid(1), "dragon-egg", 1, 0));
            // 管理员发放最后 1 件 → 额度扣完
            awaitOk2(svc.giveAdmin(TestEnv.uuid(2), "dragon-egg", 1, "admin", 0));
            // 再买 → 售罄
            var over = svc.buy(TestEnv.uuid(1), "dragon-egg", 1, 0).get(5, TimeUnit.SECONDS);
            assertEquals("special.sold-out", over.code);
            assertEquals(0, svc.remainingAsync("dragon-egg").get(5, TimeUnit.SECONDS));
            // 不限量物品随意买
            for (int i = 0; i < 5; i++) {
                awaitOk2(svc.buy(TestEnv.uuid(1), "potion", 1, 0));
            }
        }
    }

    @Test
    void buyingMultipleQueuesRequestedQuantity() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            SpecialCatalog catalog = catalog();
            SpecialItemService svc = service(env, catalog);
            env.seed(TestEnv.uuid(1), "buyer", 0);
            env.addFunds(TestEnv.uuid(1), 2_000_000);
            var r = svc.buy(TestEnv.uuid(1), "dragon-egg", 2, 0).get(10, TimeUnit.SECONDS);
            assertEquals(true, r.ok);
            assertEquals(1_000_000, r.value.costCents(), "按 2 件扣款 10000.00");
            assertEquals(1, svc.remainingAsync("dragon-egg").get(5, TimeUnit.SECONDS));
            var pending = env.delivery.takeUndeliveredBatch(10).get(5, TimeUnit.SECONDS);
            assertEquals(1, pending.size());
            assertEquals(2, pending.get(0).quantity(),
                    "投递记录必须带 2 件数量；旧实现只记 1 件，扣 2 件钱只发 1 件");
            long dbBalance = env.queue.joinNow(conn -> dev.mcagora.util.Result.success(
                    dev.mcagora.economy.Ledger.balanceOf(conn, TestEnv.uuid(1)))).value;
            assertEquals(1_000_000, dbBalance, "DB 余额按 2 件扣款");
        }
    }

    @Test
    void adminGiveMultipleQueuesRequestedQuantityAndStock() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            SpecialCatalog catalog = catalog();
            SpecialItemService svc = service(env, catalog);
            env.seed(TestEnv.uuid(1), "winner", 0);
            var r = svc.giveAdmin(TestEnv.uuid(1), "dragon-egg", 3, "admin", 0)
                    .get(10, TimeUnit.SECONDS);
            assertEquals(true, r.ok);
            assertEquals(0, svc.remainingAsync("dragon-egg").get(5, TimeUnit.SECONDS));
            var pending = env.delivery.takeUndeliveredBatch(10).get(5, TimeUnit.SECONDS);
            assertEquals(1, pending.size());
            assertEquals(3, pending.get(0).quantity(),
                    "管理员发 3 件限量品：扣 3 额度并投递 3 件，而不是 1 件");
            var over = svc.giveAdmin(TestEnv.uuid(1), "dragon-egg", 1, "admin", 0)
                    .get(5, TimeUnit.SECONDS);
            assertEquals("special.sold-out", over.code);
        }
    }

    private static <T> void awaitOk2(java.util.concurrent.CompletableFuture<dev.mcagora.util.Result<T>> f)
            throws Exception {
        var r = f.get(10, TimeUnit.SECONDS);
        if (!r.ok) throw new AssertionError("job failed: " + r);
    }
}
