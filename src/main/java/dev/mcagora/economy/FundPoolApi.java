package dev.mcagora.economy;

import java.sql.Connection;
import java.sql.SQLException;

/**
 * §3.8 公会抽成回调接口（Phase 3 市场成交时接入；Phase 1 仅定义契约并空实现）。
 *
 * 契约：实现必须在调用方的写队列事务内执行（传入 Connection），保证
 * "抽卖家所得 + 入公会资金池 + 审计" 与成交结算同事务、同生共死（§11.3）。
 * 计费口径：按卖家身份收取，从卖家成交所得中扣除，进入卖家所在公会资金池；
 * 卖家无公会时不抽取；买家侧不抽取（§4.3）。
 */
public interface FundPoolApi {

    /**
     * @return 从卖家所得中抽取并计入公会资金池的金额（分）；卖家无公会返回 0。
     */
    long chargeSellerFee(Connection c, String sellerUuid, long grossCents, long now) throws SQLException;

    /** Phase 1 空实现：市场尚未上线。 */
    final class Noop implements FundPoolApi {
        public static final Noop INSTANCE = new Noop();

        @Override
        public long chargeSellerFee(Connection c, String sellerUuid, long grossCents, long now) {
            return 0L;
        }
    }
}
