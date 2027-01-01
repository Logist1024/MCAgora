package dev.mcagora.preview;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;

/** 只作配置静态检查，不在服务器上请求服主提供的 URL，也不把原值写进日志。 */
record PackOffer(boolean required, String url, String sha1) {
    static PackOffer parse(String mode, String url, String sha1) {
        if ("off".equals(mode)) return null;
        boolean required = "required".equals(mode);
        if (!required && !"recommended".equals(mode)) throw new IllegalArgumentException("preview-pack.mode 无效");
        if (!required && url.isBlank() && sha1.isBlank()) return null;
        if (!direct(url)) throw new IllegalArgumentException("preview-pack.url 需要 HTTPS 域名及 .zip 直链");
        if (!sha1.matches("(?i)[0-9a-f]{40}")) throw new IllegalArgumentException("preview-pack.sha1 需要 40 位十六进制");
        return new PackOffer(required, url, sha1.toLowerCase(Locale.ROOT));
    }

    private static boolean direct(String value) {
        try {
            URI uri = URI.create(value);
            String host = uri.getHost();
            if (host == null || !value.equals(uri.toASCIIString())) return false;
            host = host.toLowerCase(Locale.ROOT);
            return "https".equalsIgnoreCase(uri.getScheme()) && host.matches("[a-z0-9.-]+\\.[a-z][a-z0-9-]+")
                    && !host.endsWith(".localhost") && !host.endsWith(".local")
                    && uri.getPort() != 0 && uri.getPort() <= 65535 && uri.getUserInfo() == null
                    && uri.getFragment() == null && uri.getQuery() == null && uri.getPath().endsWith(".zip");
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    UUID id() { return UUID.nameUUIDFromBytes(("mcagora:" + sha1).getBytes(StandardCharsets.US_ASCII)); }
    byte[] hash() { return HexFormat.of().parseHex(sha1); }
}
