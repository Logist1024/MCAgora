package dev.mcagora.cache;

import dev.mcagora.cache.Views.AccountView;
import dev.mcagora.cache.Views.GuildSnapshot;
import dev.mcagora.cache.Views.InviteView;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 内存快照缓存：仅由写队列线程在事务提交成功后更新（见各服务），
 * 主线程/命令读取用于展示与预校验；事务内仍以数据库为准做权威校验。
 */
public final class DataCache {

    private final Map<UUID, AccountView> accounts = new ConcurrentHashMap<>();
    private final Map<Integer, GuildSnapshot> guilds = new ConcurrentHashMap<>();
    private final Map<UUID, List<InviteView>> invites = new ConcurrentHashMap<>();
    private final Map<UUID, Long> kickCooldowns = new ConcurrentHashMap<>();

    public void putAccount(AccountView v) {
        accounts.put(v.uuid(), v);
    }

    public void removeAccount(UUID uuid) {
        accounts.remove(uuid);
    }

    public AccountView account(UUID uuid) {
        return accounts.get(uuid);
    }

    /** 按最近名字查找（忽略大小写）。 */
    public AccountView accountByName(String name) {
        for (AccountView v : accounts.values()) {
            if (v.name().equalsIgnoreCase(name)) return v;
        }
        return null;
    }

    public void putGuild(GuildSnapshot s) {
        guilds.put(s.id(), s);
    }

    public void removeGuild(int guildId) {
        guilds.remove(guildId);
    }

    public GuildSnapshot guild(int guildId) {
        return guilds.get(guildId);
    }

    public GuildSnapshot guildByName(String name) {
        for (GuildSnapshot s : guilds.values()) {
            if (s.name().equalsIgnoreCase(name)) return s;
        }
        return null;
    }

    public List<GuildSnapshot> allGuilds() {
        List<GuildSnapshot> list = new ArrayList<>(guilds.values());
        list.sort(Comparator.comparing(GuildSnapshot::name, String.CASE_INSENSITIVE_ORDER));
        return list;
    }

    /** 玩家当前所属公会快照（不在任何公会时为 null）。 */
    public GuildSnapshot guildOf(UUID member) {
        for (GuildSnapshot s : guilds.values()) {
            if (s.members().containsKey(member)) return s;
        }
        return null;
    }

    public void setInvites(UUID invitee, List<InviteView> views) {
        if (views == null || views.isEmpty()) {
            invites.remove(invitee);
        } else {
            invites.put(invitee, List.copyOf(views));
        }
    }

    public List<InviteView> invitesOf(UUID invitee) {
        List<InviteView> list = invites.get(invitee);
        return list == null ? List.of() : list;
    }

    public void putKickCooldown(UUID uuid, long kickedAt) {
        kickCooldowns.put(uuid, kickedAt);
    }

    public Long kickCooldown(UUID uuid) {
        return kickCooldowns.get(uuid);
    }

    public void removeKickCooldown(UUID uuid) {
        kickCooldowns.remove(uuid);
    }

    /** 启动全量加载后清空重建用。 */
    public void clear() {
        accounts.clear();
        guilds.clear();
        invites.clear();
        kickCooldowns.clear();
    }
}
