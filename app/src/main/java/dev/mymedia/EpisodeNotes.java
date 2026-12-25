package dev.mymedia;

import android.app.AlertDialog;
import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.text.*;
import android.text.method.LinkMovementMethod;
import android.text.style.*;
import android.text.util.Linkify;
import android.view.View;
import android.widget.*;
import java.net.URI;
import java.util.regex.Pattern;
import org.xmlpull.v1.XmlPullParser;

final class EpisodeNotes {
    private static final int LIMIT = 65536;
    private static final Pattern MARKUP = Pattern.compile("<[a-zA-Z][a-zA-Z0-9]*(?:\\s[^<>]*|/?)>");
    static int rank(String tag, String namespace) {
        if ("encoded".equals(tag) && "http://purl.org/rss/1.0/modules/content/".equals(namespace)) return 4;
        if ("content".equals(tag) && "http://www.w3.org/2005/Atom".equals(namespace)) return 4;
        if ("description".equals(tag)) return 3;
        if ("summary".equals(tag)) return 2;
        if ("subtitle".equals(tag)) return 1;
        return 0;
    }

    // RSS usually escapes its HTML in text or CDATA. Atom can supply literal XHTML children.
    static String read(XmlPullParser p) throws Exception {
        int depth = p.getDepth();
        StringBuilder raw = new StringBuilder(), html = new StringBuilder();
        boolean nested = false;
        while (true) {
            int event = p.next();
            if (event == XmlPullParser.END_DOCUMENT || event == XmlPullParser.END_TAG && p.getDepth() == depth)
                break;
            if (event == XmlPullParser.TEXT) {
                String value = p.getText();
                append(raw, value);
                if (html.length() < LIMIT) append(html, TextUtils.htmlEncode(value.substring(0, Math.min(LIMIT, value.length()))));
            } else if (event == XmlPullParser.START_TAG) {
                nested = true;
                append(html, "<" + p.getName());
                String href = p.getAttributeValue(null, "href");
                if ("a".equals(p.getName()) && href != null)
                    append(html, " href=\"" + TextUtils.htmlEncode(href) + "\"");
                append(html, ">");
            } else if (event == XmlPullParser.END_TAG) {
                append(html, "</" + p.getName() + ">");
            }
        }
        return (nested ? html : raw).toString().trim();
    }
    private static void append(StringBuilder out, String value) {
        out.append(value, 0, Math.min(value.length(), LIMIT - out.length()));
    }
    static String webUrl(String base, String value) {
        if (TextUtils.isEmpty(value) || value.trim().isEmpty()) return "";
        try {
            URI link = new URI(value.trim());
            if (!link.isAbsolute()) link = new URI(base).resolve(link);
            if (("https".equalsIgnoreCase(link.getScheme()) || "http".equalsIgnoreCase(link.getScheme()))
                && link.getHost() != null && link.getUserInfo() == null) return link.toASCIIString();
        } catch (Exception ignored) {}
        return "";
    }
    static SpannableStringBuilder format(MainActivity a, String source, String base) {
        SpannableStringBuilder body = new SpannableStringBuilder(MARKUP.matcher(source).find()
            ? Html.fromHtml(source, Html.FROM_HTML_MODE_COMPACT) : source);
        // Discover bare addresses alongside publisher-supplied, named hyperlinks.
        SpannableString plain = new SpannableString(body.toString());
        Linkify.addLinks(plain, Linkify.WEB_URLS);
        for (URLSpan link : plain.getSpans(0, plain.length(), URLSpan.class)) {
            int start = plain.getSpanStart(link), end = plain.getSpanEnd(link);
            if (body.getSpans(start, end, URLSpan.class).length == 0)
                body.setSpan(link, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        for (URLSpan original : body.getSpans(0, body.length(), URLSpan.class)) {
            int start = body.getSpanStart(original), end = body.getSpanEnd(original);
            String url = webUrl(base, original.getURL());
            body.removeSpan(original);
            if (!url.isEmpty()) body.setSpan(new ClickableSpan() {
                public void onClick(View widget) { open(a, url); }
            }, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return body;
    }
    private static void open(MainActivity a, String url) {
        try {
            a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE));
        } catch (ActivityNotFoundException unavailable) {
            a.toast("No app available to open this link.");
        }
    }
    static void show(MainActivity a, String id) {
        try (Cursor c = a.hub.pod.db.rawQuery("SELECT e.title,f.title,e.notes,e.website,f.url,f.id FROM episodes e "
            + "JOIN feeds f ON f.id=e.feed WHERE e.id=?", new String[]{id})) {
            if (!c.moveToFirst()) return;
            String website = webUrl("", Secrets.open(id + ":website", c.getString(3)));
            LinearLayout panel = a.col();
            a.pad(panel, 22, 12);
            panel.addView(a.label(c.getString(1), 14, a.palette.accent, false));
            panel.addView(a.label(c.getString(0), 20, a.palette.text, true));
            a.gap(panel, 12);
            TextView body = a.label("", 16, a.palette.text, false);
            body.setLinkTextColor(a.palette.accent);
            body.setText(format(a, c.getString(2), website.isEmpty()
                ? Secrets.open(c.getString(5) + ":url", c.getString(4)) : website));
            if (body.getText().toString().trim().isEmpty()) body.setText("No show notes saved for this episode.");
            body.setMovementMethod(LinkMovementMethod.getInstance());
            panel.addView(body);
            ScrollView scroll = new ScrollView(a);
            scroll.addView(panel);
            AlertDialog.Builder dialog = new AlertDialog.Builder(a).setTitle("Show notes").setView(scroll)
                .setNegativeButton("Close", null);
            if (!website.isEmpty()) dialog.setPositiveButton("Episode website", (d, w) -> open(a, website));
            dialog.show();
        }
    }
}
