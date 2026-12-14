package com.antigem.fgc;

/**
 * The three stores ported from vogler/free-games-claimer.
 * Colors follow each store's brand accent and the app's dark theme.
 */
public enum Store {
    EPIC("epic", "Epic Games Store", "E", 0xFF8DF0B4,
            "https://store.epicgames.com/en-US/free-games",
            "https://www.epicgames.com/id/login?lang=en-US&noHostRedirect=true&redirectUrl="
                    + "https%3A%2F%2Fstore.epicgames.com%2Fen-US%2Ffree-games"),
    PRIME("prime", "Prime Gaming", "P", 0xFF62C7F2,
            "https://luna.amazon.com/claims/home?g=s",
            null),
    GOG("gog", "GOG", "G", 0xFFC0A2FF,
            "https://www.gog.com/en",
            "https://login.gog.com/login");

    public final String key;
    public final String label;
    public final String letter;
    public final int accent;
    public final String homeUrl;
    /** May be null when the site has no stable direct login URL (Amazon). */
    public final String loginUrl;

    Store(String key, String label, String letter, int accent, String homeUrl, String loginUrl) {
        this.key = key;
        this.label = label;
        this.letter = letter;
        this.accent = accent;
        this.homeUrl = homeUrl;
        this.loginUrl = loginUrl;
    }

    public static Store fromKey(String key) {
        for (Store s : values()) if (s.key.equals(key)) return s;
        return null;
    }

    /** Only these hosts are allowed to be driven by the automation bridge. */
    public boolean isTrusted(String url) {
        if (url == null) return false;
        String h;
        try {
            h = android.net.Uri.parse(url).getHost();
        } catch (Exception e) {
            return false;
        }
        if (h == null) return false;
        h = h.toLowerCase(java.util.Locale.US);
        switch (this) {
            case EPIC:
                return h.equals("epicgames.com") || h.endsWith(".epicgames.com")
                        || h.equals("epicgames.dev") || h.endsWith(".epicgames.dev");
            case PRIME:
                // Amazon uses many country domains; a pattern avoids a TLD list
                // that goes stale every time Amazon opens a new storefront.
                return AMAZON.matcher(h).find()
                        || h.equals("twitch.tv") || h.endsWith(".twitch.tv");
            case GOG:
                return h.equals("gog.com") || h.endsWith(".gog.com");
            default:
                return false;
        }
    }

    private static final java.util.regex.Pattern AMAZON =
            java.util.regex.Pattern.compile("(^|\\.)amazon\\.[a-z]{2,3}(\\.[a-z]{2})?$");
}
