package com.mcagora.guild;

import java.util.List;
import java.util.UUID;

/**
 * 公会模型（快照值对象，读通道装载；写操作一律走串行队列事务）。
 *
 * @param id                公会 ID
 * @param name              公会名（全服唯一、不区分大小写）
 * @param tag               标签（全服唯一、不区分大小写）
 * @param leaderUuid        会长 UUID
 * @param leaderName        会长名（冗余，解散退款定位用）
 * @param treasuryCents     资金池（分）
 * @param officerRateMilli  干部抽成费率（千分分子，§3.8）
 * @param memberRateMilli   成员抽成费率（千分分子）
 * @param autoRenew         自动续费（P2 生效，字段就位）
 * @param createdAt         创建时间
 */
public record Guild(
        long id,
        String name,
        String tag,
        UUID leaderUuid,
        String leaderName,
        long treasuryCents,
        int officerRateMilli,
        int memberRateMilli,
        boolean autoRenew,
        long createdAt
) {

    /** 成员条目（名字由 player_accounts JOIN 提供）。 */
    public record Member(UUID uuid, String name, GuildRole role, long joinedAt, long lastSeen) {

        public String roleDisplay() {
            return role.display();
        }
    }

    /** 成员列表（按职位降序、再按加入时间升序）。 */
    public List<Member> sortedMembers(List<Member> members) {
        return members.stream()
                .sorted((a, b) -> {
                    int byRole = Integer.compare(b.role().code(), a.role().code());
                    return byRole != 0 ? byRole : Long.compare(a.joinedAt(), b.joinedAt());
                })
                .toList();
    }
}
