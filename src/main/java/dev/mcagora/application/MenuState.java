package dev.mcagora.application;

import dev.mcagora.util.Result;

import java.util.Objects;
import java.util.UUID;

/** 每个打开的页面持有一份状态，入口在自己的 UI 线程上替换它。保留选择上下文而非背包对象。 */
public record MenuState(Context context, Phase phase, UUID operationId, Feedback feedback) {
    public enum Phase { LOADING, EMPTY, READY, SUBMITTING, SUCCESS, REJECTED, REVIEW }
    public enum Next { WAIT, BACK, REFRESH, RESELECT, GO_ONLINE, CHECK_RECEIPT }
    public record Context(String route, int page, String filter, String selection) {
        public Context {
            if (route == null || route.isBlank() || page < 0) throw new IllegalArgumentException("菜单路径或页码无效");
        }
    }

    /** code 用于本地化，text 是中文回退；不把 SQL、原始异常或请求内容回显给玩家。 */
    public record Feedback(String code, String text, Next next) {
        public static Feedback failure(String code) {
            return switch (code) {
                case "asset.offline", "require-online" -> new Feedback("asset.offline", "请先在游戏内上线。", Next.GO_ONLINE);
                case "error.no-permission", "readonly", "module-off" -> new Feedback(code, "当前无权执行此操作。", Next.BACK);
                case "wallet.no-account" -> new Feedback(code, "尚未建立钱包，请先在游戏内登录。", Next.GO_ONLINE);
                case "mail.empty", "mail.not-found" -> new Feedback(code, "没有可领取的邮件，请刷新邮箱。", Next.REFRESH);
                case "asset.invalid", "wallet.invalid" -> new Feedback(code, "请刷新页面并重新选择。", Next.RESELECT);
                case "asset.changed", "asset.protected" -> new Feedback(code, "选中物品已变化或受到保护，请重新选择。", Next.RESELECT);
                case "shop.invalid-qty", "market.invalid-qty" -> new Feedback(code, "请核对数量后重新选择。", Next.RESELECT);
                case "shop.insufficient", "market.insufficient", "wallet.insufficient" -> new Feedback(code, "可用余额不足，请调整数量。", Next.RESELECT);
                case "wallet.overflow" -> new Feedback(code, "金额超出钱包上限，请调整数量。", Next.RESELECT);
                case "market.escrow-block" -> new Feedback(code, "请先腾出邮箱空间并领取托管物品。", Next.REFRESH);
                case "asset.returned" -> new Feedback(code, "操作未完成，请检查邮箱或托管。", Next.REFRESH);
                case "asset.processing", "mail.processing" -> new Feedback(code, "正在处理，请按凭证查询进度。", Next.CHECK_RECEIPT);
                case "market.invalid-price" -> new Feedback(code, "请输入正数单价，最多两位小数。", Next.RESELECT);
                case "special.sold-out" -> new Feedback(code, "该商品已经售罄，请刷新目录。", Next.REFRESH);
                case "error.uncertain", "asset.review", "mail.review", "asset.conflict", "mail.conflict", "wallet.conflict" ->
                        new Feedback(code, "结果待核对，请保留凭证并联系管理员，勿重复提交。", Next.CHECK_RECEIPT);
                default -> new Feedback("error.internal", "操作未完成，请刷新查看。", Next.REFRESH);
            };
        }
    }

    public MenuState {
        Objects.requireNonNull(context);
        Objects.requireNonNull(phase);
        Objects.requireNonNull(feedback);
        if (phase == Phase.SUBMITTING || phase == Phase.REVIEW) Objects.requireNonNull(operationId);
    }

    public static MenuState loading(Context context) {
        return new MenuState(context, Phase.LOADING, null, new Feedback("menu.loading", "正在读取…", Next.WAIT));
    }

    public MenuState loaded(Result<?> result, boolean empty) {
        if (phase != Phase.LOADING) return this;
        if (!result.ok) return new MenuState(context, Phase.REJECTED, null, Feedback.failure(result.code));
        return empty
                ? new MenuState(context, Phase.EMPTY, null, new Feedback("menu.empty", "暂无内容。", Next.BACK))
                : new MenuState(context, Phase.READY, null, new Feedback("menu.ready", "请选择操作。", Next.BACK));
    }

    /** 仅 READY 接受提交。失败后刷新原页再选择；等待或待复核时不创建第二笔操作。 */
    public Result<MenuState> submit(UUID id) {
        if (phase != Phase.READY || id == null) return Result.fail("asset.invalid");
        return Result.success(new MenuState(context, Phase.SUBMITTING, id,
                new Feedback("asset.processing", "正在处理，请勿重复提交。", Next.WAIT)));
    }

    /** null 表示未取得可靠结果（含超时）。只接收当前操作的最终业务结果，不能用 HTTP 成功代替。 */
    public MenuState finish(UUID id, Result<?> result) {
        if ((phase != Phase.SUBMITTING && phase != Phase.REVIEW) || !operationId.equals(id)) return this;
        if (result != null && result.ok) {
            return new MenuState(context, Phase.SUCCESS, id, new Feedback("menu.success", "处理完成，请核对明细。", Next.REFRESH));
        }
        var problem = Feedback.failure(result == null || "error.internal".equals(result.code) ? "asset.review" : result.code);
        return new MenuState(context, problem.next == Next.CHECK_RECEIPT ? Phase.REVIEW : Phase.REJECTED, id, problem);
    }
}
