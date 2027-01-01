import dev.mcagora.preview.Showcase;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipFile;
import javax.imageio.ImageIO;

/** Standalone read-only probe. No Bukkit instance, account, inventory or world. */
class Layout {
    private static final Set<String> sampled = new LinkedHashSet<>();
    private static int frames;

    private static void sample(Showcase show) {
        var frame = show.frame();
        frames++;
        for (var cell : frame.cells()) {
            var lines = new StringBuilder(frame.title()).append('\t').append(cell.slot())
                    .append('\t').append(cell.name());
            for (var line : cell.lore()) lines.append('\t').append(line);
            sampled.add(lines.toString());
        }
    }

    private static void steps(Showcase show, int... clicks) {
        for (int slot : clicks) {
            show.click(slot);
            sample(show);
            if (show.frame().waiting()) {
                show.finish();
                sample(show);
            }
        }
    }

    private static void menus() {
        for (boolean officer : List.of(false, true)) for (boolean poor : List.of(false, true)) {
            var show = new Showcase(officer, poor);
            sample(show);
            if (officer) steps(show, 16, 16, 12, 45, 10, 45);
            else steps(show, 12, 10, 10, 45);
            steps(show, 49, 50, 33, 40, 45, 48, 11, 45, 46);
            for (int item : List.of(20, 24)) {
                var shop = new Showcase(officer, poor);
                steps(shop, 29, item, 30);
                for (int i = 2; i <= 64; ++i) steps(shop, 24);
                steps(shop, 40, 45);
                if (poor) steps(shop, 30, 40, 45);
            }
            steps(show, 31, 22, 24, 23, 44);
            var land = new Showcase(officer, poor);
            steps(land, 31, 17);
            for (var cell : land.frame().cells()) {
                if (cell.action().startsWith("land:")) steps(land, cell.slot());
            }
        }
        System.out.println("frames\t" + frames);
        sampled.forEach(line -> System.out.println("cell\t" + line));
    }

    public static void main(String[] args) throws Exception {
        menus();
        var chars = new LinkedHashSet<Integer>();
        for (String s : sampled) s.codePoints().forEach(chars::add);
        for (int i = 1; i < args.length; ++i) args[i].codePoints().forEach(chars::add);
        // Measure only glyphs used by the sample. The bitmap stays in memory and is not exported.
        ImageIO.setUseCache(false);
        try (var jar = new ZipFile(args[0]); var scan = new BufferedReader(new InputStreamReader(System.in))) {
            for (String line; (line = scan.readLine()) != null;) {
                var params = line.split(" ");
                var image = ImageIO.read(jar.getInputStream(jar.getEntry(params[0])));
                int width = image.getWidth() / Integer.parseInt(params[1]);
                int height = image.getHeight() / Integer.parseInt(params[2]);
                double scale = Double.parseDouble(params[3]) / height;
                for (int n = 4; n < params.length; ++n) {
                    var glyph = params[n].split(":");
                    if (!chars.contains(Integer.parseInt(glyph[0]))) continue;
                    int left = Integer.parseInt(glyph[1]) * width, top = Integer.parseInt(glyph[2]) * height;
                    int ink = 0;
                    for (int y = 0; y < height; ++y) for (int x = 0; x < width; ++x) {
                        if ((image.getRGB(left + x, top + y) >>> 24) > 0) ink = Math.max(ink, x + 1);
                    }
                    if (ink > 0) System.out.println("glyph\t" + glyph[0] + "\t" + (1 + Math.round(ink * scale)));
                }
            }
        }
    }
}
