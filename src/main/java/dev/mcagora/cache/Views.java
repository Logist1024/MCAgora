package dev.mcagora.cache;

import dev.mcagora.guild.Role;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 内存快照视图（只读展示用；权威校验一律在写队列事务内做）。 */
public final class Views {

    public record AccountView(UUID uuid, String name, long balanceCents, long lastSeen) {}

    public record MemberView(UUID uuid, String name, Role role, long joinedAt) {}

    public record GuildSnapshot(
            int id,
            String name,
            String tag,
            long fundCents,
            int officerFeePermille,
            int memberFeePermille,
            UUID leaderUuid,
            long createdAt,
            Map<UUID, MemberView> members) {

        public int memberCount() {
            return members.size();
        }

        public int officerCount() {
            return (int) members.values().stream().filter(m -> m.role() == Role.OFFICER).count();
        }

        public MemberView member(UUID uuid) {
            return members.get(uuid);
        }

        public Role roleOf(UUID uuid) {
            MemberView m = members.get(uuid);
            return m == null ? null : m.role();
        }

        public boolean isLeader(UUID uuid) {
            return leaderUuid.equals(uuid);
        }
    }

    public record InviteView(int inviteId, int guildId, String guildName, String guildTag,
                             UUID inviter, long expiresAt) {}

    private Views() {}
}
