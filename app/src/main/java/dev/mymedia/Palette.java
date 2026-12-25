package dev.mymedia;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import androidx.core.graphics.ColorUtils;

/** Activity-local snapshot of the same colors used by the XML drawables. */
final class Palette {
    enum Choice {
        HACKERMAN("hackerman", R.string.theme_hackerman, R.style.Hackerman),
        GREEN("green", R.string.theme_green, R.style.Green),
        CATPPUCCIN("catppuccin", R.string.theme_catppuccin, R.style.Catppuccin);

        final String key;
        final int label, style;

        Choice(String key, int label, int style) {
            this.key = key;
            this.label = label;
            this.style = style;
        }

        static Choice read(SharedPreferences prefs) {
            String key = prefs.getString("theme", HACKERMAN.key);
            for (Choice choice : values())
                if (choice.key.equals(key)) return choice;
            return HACKERMAN;
        }

        void save(SharedPreferences prefs) {
            prefs.edit().putString("theme", key).apply();
        }
    }

    final Choice choice;
    final int background, panel, card, text, secondary, accent, notice, scrubber;

    Palette(Activity activity, Choice choice) {
        this.choice = choice;
        activity.setTheme(choice.style);
        background = color(activity, R.attr.mediaBackground);
        panel = color(activity, R.attr.mediaPanel);
        card = color(activity, R.attr.mediaCard);
        text = color(activity, R.attr.mediaText);
        secondary = color(activity, R.attr.mediaSecondary);
        accent = color(activity, R.attr.mediaAccent);
        notice = color(activity, R.attr.mediaNotice);
        scrubber = ColorUtils.setAlphaComponent(background, 0xd0);
        activity.getWindow().setBackgroundDrawable(new ColorDrawable(color(activity, android.R.attr.colorBackground)));
    }

    private static int color(Context context, int attr) {
        TypedValue value = new TypedValue();
        if (!context.getTheme().resolveAttribute(attr, value, true))
            throw new IllegalStateException(context.getResources().getResourceName(attr));
        return value.data;
    }

    Drawable logo(Context context) {
        if (choice == Choice.GREEN) return context.getDrawable(R.mipmap.ic_launcher);
        Drawable mark = context.getDrawable(R.drawable.headphone_server).mutate();
        mark.setTint(color(context, R.attr.mediaMark));
        return new AdaptiveIconDrawable(
            new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{card, background}), mark);
    }
}
