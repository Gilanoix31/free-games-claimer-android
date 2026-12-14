package com.antigem.fgc;

import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Epic Games Store free-games lookup, ported from epic-games.js.
 *
 * The original clicks through the store page; here we use the same public
 * promotions endpoint the store itself uses, then hand a prepared checkout URL
 * to the WebView. This is exactly what epicgames-freegames-node does and it
 * avoids depending on the free-games page markup.
 */
public final class EpicApi {

    private static final String[] ENDPOINTS = {
            "https://store-site-backend-static-ipv4.ak.epicgames.com/freeGamesPromotions",
            "https://store-site-backend-static.ak.epicgames.com/freeGamesPromotions"
    };

    private static final String UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

    public static final class Offer {
        public final String title;
        public final String id;
        public final String namespace;
        public final String url;

        Offer(String title, String id, String namespace, String url) {
            this.title = title;
            this.id = id;
            this.namespace = namespace;
            this.url = url;
        }

        public JSONObject toJson() {
            try {
                JSONObject o = new JSONObject();
                o.put("title", title);
                o.put("url", url);
                return o;
            } catch (Exception e) {
                return new JSONObject();
            }
        }
    }

    public static final class Result {
        public final List<Offer> offers = new ArrayList<>();
        public String error;
        public String country;

        public boolean ok() { return error == null; }
    }

    private EpicApi() { }

    public static Result fetchFreeGames() {
        String country = deviceCountry();
        Result primary = fetch(country);
        // A store region without a localized entry point can legitimately return
        // an empty list; retrying as US avoids reporting "no free games" wrongly.
        if (primary.offers.isEmpty() && !"US".equals(country)) {
            Result us = fetch("US");
            if (!us.offers.isEmpty()) {
                us.country = country;
                return us;
            }
        }
        return primary;
    }

    private static String deviceCountry() {
        String country = Locale.getDefault().getCountry();
        if (country == null || country.length() != 2) return "US";
        return country.toUpperCase(Locale.US);
    }

    private static Result fetch(String country) {
        Result result = new Result();
        result.country = country;

        String query = "?locale=en-US&country=" + country + "&allowCountries=" + country;
        Exception last = null;
        for (String base : ENDPOINTS) {
            try {
                String body = get(base + query);
                parse(body, result);
                if (result.ok()) return result;
            } catch (Exception e) {
                last = e;
                result.error = e.getMessage();
            }
        }
        if (result.error == null && last != null) result.error = last.getMessage();
        return result;
    }

    private static String get(String url) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(20000);
        conn.setReadTimeout(25000);
        conn.setRequestMethod("GET");
        conn.setRequestProperty("User-Agent", UA);
        conn.setRequestProperty("Accept", "application/json");
        conn.setInstanceFollowRedirects(true);
        int code = conn.getResponseCode();
        if (code < 200 || code >= 300) {
            throw new IllegalStateException("Epic API HTTP " + code);
        }
        try (InputStream in = conn.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            conn.disconnect();
        }
    }

    private static void parse(String body, Result result) {
        try {
            JSONObject root = new JSONObject(body);
            JSONObject data = root.optJSONObject("data");
            JSONObject catalog = data == null ? null : data.optJSONObject("Catalog");
            JSONObject search = catalog == null ? null : catalog.optJSONObject("searchStore");
            JSONArray elements = search == null ? null : search.optJSONArray("elements");
            if (elements == null) {
                result.error = "Unexpected answer from the Epic API.";
                return;
            }

            for (int i = 0; i < elements.length(); i++) {
                JSONObject el = elements.optJSONObject(i);
                if (el == null) continue;

                JSONObject promotions = el.optJSONObject("promotions");
                JSONArray current = promotions == null ? null : promotions.optJSONArray("promotionalOffers");
                if (current == null || current.length() == 0) continue;

                int discount = -1;
                JSONObject price = el.optJSONObject("price");
                JSONObject total = price == null ? null : price.optJSONObject("totalPrice");
                if (total != null) discount = total.optInt("discountPrice", -1);
                if (discount != 0) continue;

                String id = el.optString("id", "");
                String namespace = el.optString("namespace", "");
                String title = el.optString("title", "").trim();
                if (id.isEmpty() || namespace.isEmpty() || title.isEmpty()) continue;

                String slug = slug(el);
                String url = slug.isEmpty()
                        ? "https://store.epicgames.com/en-US/free-games"
                        : "https://store.epicgames.com/en-US/p/" + Uri.encode(slug);

                result.offers.add(new Offer(title, id, namespace, url));
            }
            result.error = null;
        } catch (Exception e) {
            result.error = "Could not parse Epic's answer: " + e.getMessage();
        }
    }

    private static String slug(JSONObject el) {
        String s = el.optString("urlSlug", "").trim();
        if (!s.isEmpty() && !s.equalsIgnoreCase("null")) return s;

        s = el.optString("productSlug", "").trim();
        if (!s.isEmpty() && !s.equalsIgnoreCase("null")) {
            int slash = s.indexOf('/');
            return slash > 0 ? s.substring(0, slash) : s;
        }

        JSONObject catalogNs = el.optJSONObject("catalogNs");
        JSONArray mappings = catalogNs == null ? null : catalogNs.optJSONArray("mappings");
        if (mappings != null && mappings.length() > 0) {
            JSONObject m = mappings.optJSONObject(0);
            if (m != null) {
                s = m.optString("pageSlug", "").trim();
                if (!s.isEmpty() && !s.equalsIgnoreCase("null")) return s;
            }
        }
        return "";
    }

    /**
     * Build the checkout page that the store's purchase iframe loads. Opening it
     * top-level (showNavigation=true) lets the WebView finish the order without
     * needing to reach into a cross-origin iframe.
     */
    public static String checkoutUrl(List<Offer> offers) {
        StringBuilder sb = new StringBuilder(
                "https://store.epicgames.com/purchase?highlightColor=0078f2");
        for (Offer o : offers) {
            sb.append("&offers=1-").append(o.namespace).append('-').append(o.id);
        }
        sb.append("&showNavigation=true");
        return sb.toString();
    }
}
