import dev.mcagora.preview.Showcase;

/** Offline design review only. Export real, unstyled container frames; no game server or DB. */
class Export {
    static void emit(String key, boolean officer, boolean poor, int... slots) {
        var show = new Showcase(officer, poor);
        for (int slot : slots) show.click(slot);
        var frame = show.frame();
        for (var cell : frame.cells()) {
            System.out.println(String.join("\t", (officer ? "1" : "0") + key, frame.title(),
                    String.valueOf(cell.slot()), cell.icon(), cell.material(), cell.name(),
                    cell.action(), String.join("\t", cell.lore())));
        }
    }

    public static void main(String[] args) {
        for (boolean officer : new boolean[]{false, true}) {
            emit("book", officer, false);
            emit("poor", officer, true);
            emit("all", officer, false, 48);
            emit("mail", officer, false, 48, 11);
            emit("quest", officer, false, 33);
            emit("home", officer, false, 31);
            emit("shop", officer, false, 29);
            emit("bread", officer, false, 29, 20);
            emit("compass", officer, false, 29, 24);
        }
        emit("started", false, false, 10);
        emit("skipped", false, false, 12);
        emit("guild", true, false, 12);
    }
}
