package dev.mcagora.shop;

import dev.mcagora.McAgoraPlugin;
import dev.mcagora.application.PlayerHub;
import dev.mcagora.market.DeliveryFlow;
import dev.mcagora.market.ItemCodec;
import dev.mcagora.market.MarketService;
import dev.mcagora.shop.TradeService.*;
import dev.mcagora.util.Result;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.time.Clock;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

/** 游戏与 HTTP 共用入口。仅主线程解析目录、读取快照；扣物要等意图落库后再次派发。 */
public final class TradeActions {
    public record Purchase(UUID id, long cost, long pendingId, String name) {}
    private final McAgoraPlugin plugin;
    private final TradeService service;
    private final Clock clock;

    public TradeActions(McAgoraPlugin plugin, Clock clock) {
        this.plugin = plugin;
        this.clock = clock;
        service = new TradeService(plugin.queue(), plugin.market(), plugin.cache(), new ShopSellOps(plugin),
                clock, () -> plugin.config().market().mailCapacity());
    }
    public TradeService service() { return service; }

    public CompletableFuture<Result<MarketService.BuyResult>> buyListing(UUID owner, long listingId) {
        return online(owner, PlayerHub.Action.MARKET_BUY, p -> plugin.market().buy(owner, listingId, clock.millis()));
    }

    public CompletableFuture<Result<Purchase>> buy(UUID owner, UUID id, String key, int qty, Long expectedPrice) {
        return this.<Purchase>online(owner, PlayerHub.Action.SHOP_BUY, p -> {
            if (qty < 1 || qty > 512 || id == null) return fail("shop.invalid-qty");
            var special = plugin.specialCatalog().entry(key.toLowerCase(Locale.ROOT));
            if (special != null) {
                if (expectedPrice != null && expectedPrice != special.priceCents()) return fail("asset.changed");
                ItemStack stack = plugin.specialListener().build(special, 1);
                return plugin.specials().buyEncoded(owner, special.id(), qty, ItemCodec.encode(plugin, stack),
                        ItemCodec.nameOf(stack), clock.millis(), id.toString()).thenApply(r -> r.ok
                        ? Result.success(new Purchase(id, r.value.costCents(), r.value.pendingId(), special.name()))
                        : Result.fail(r.code, r.args));
            }
            Material mat = Material.matchMaterial(key);
            var entry = mat == null ? null : plugin.shopCatalog().entry(mat);
            if (entry == null) return fail("asset.invalid");
            if (expectedPrice != null && expectedPrice != entry.buyCents()) return fail("asset.changed");
            ItemStack stack = new ItemStack(entry.material(), 1);
            var template = new Selection(-1, 1, ItemCodec.encode(plugin, stack), ItemCodec.nameOf(stack));
            String name = plugin.itemNames().of(mat);
            return service.execute(new Order(owner, id, Kind.BUY, template, qty, entry.buyCents(), false))
                    .thenApply(r -> r.ok ? Result.success(new Purchase(id, r.value.totalCents(), r.value.reference(), name))
                            : Result.fail(r.code, r.args));
        }).thenApply(r -> {
            if (r.ok) plugin.scheduler().sync(() -> DeliveryFlow.pump(plugin));
            return r;
        });
    }

    public CompletableFuture<Result<Receipt>> submit(UUID owner, UUID id, Kind kind, int slot,
            String expectedVersion, boolean hand, int qty, long unitPrice) {
        if (slot < 0 || slot >= 36 || qty <= 0 || qty > 512 || id == null || unitPrice <= 0
                || (kind != Kind.SELL && kind != Kind.LIST)) return fail("asset.invalid");
        var action = kind == Kind.SELL ? PlayerHub.Action.SHOP_SELL : PlayerHub.Action.MARKET_LIST;
        return online(owner, action, p -> {
            var inv = p.getInventory();
            if (hand && inv.getHeldItemSlot() != slot) return fail("asset.changed");
            ItemStack item = inv.getItem(slot);
            var selection = ShopSellOps.snapshot(plugin, slot, item);
            if (selection == null || !ShopSellOps.version(selection).equals(expectedVersion)) return fail("asset.changed");
            if (qty > selection.amount()) return fail("shop.invalid-qty");
            if (kind == Kind.SELL) {
                if (item.hasItemMeta()) return fail("asset.protected");
                var entry = plugin.shopCatalog().entry(item.getType());
                if (entry == null || !entry.sellable() || entry.sellCents(plugin.config().market().shopSellRate()) != unitPrice)
                    return fail("asset.changed");
            }
            return service.execute(new Order(owner, id, kind, selection, qty, unitPrice, hand));
        });
    }

    public static Result<Receipt> outcome(Result<Receipt> r) {
        if (!r.ok) return r;
        return switch (r.value.state()) {
            case DONE -> r;
            case REJECTED -> Result.fail(r.value.error());
            case APPLYING -> Result.fail("asset.processing", r.value.id());
            case RETURNED -> Result.fail("asset.returned", r.value.id());
            case REVIEW -> Result.fail("asset.review", r.value.id());
        };
    }

    private <T> CompletableFuture<Result<T>> online(UUID owner, PlayerHub.Action action,
            Function<Player, CompletableFuture<Result<T>>> start) {
        CompletableFuture<Result<T>> response = new CompletableFuture<>();
        Runnable run = () -> {
            try {
                Player player = Bukkit.getPlayer(owner);
                var auth = PlayerHub.authorize(action, owner, owner, player != null && player.isOnline(),
                        node -> player != null && player.hasPermission(node));
                if (!auth.ok) {
                    response.complete(Result.fail(auth.code, auth.args));
                    return;
                }
                start.apply(player).whenComplete((r, t) -> response.complete(t == null ? r : Result.fail("error.internal")));
            } catch (RuntimeException e) {
                plugin.getLogger().warning("交易准备失败：" + e.getClass().getSimpleName());
                response.complete(Result.fail("error.internal"));
            }
        };
        if (Bukkit.isPrimaryThread()) run.run(); else plugin.scheduler().sync(run);
        return response;
    }

    private static <T> CompletableFuture<Result<T>> fail(String code) {
        return CompletableFuture.completedFuture(Result.fail(code));
    }
}
