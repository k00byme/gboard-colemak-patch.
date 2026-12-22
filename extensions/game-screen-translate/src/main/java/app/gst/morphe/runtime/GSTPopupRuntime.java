package app.gst.morphe.runtime;

import android.graphics.Color;
import android.graphics.Rect;
import android.view.View;
import android.view.ViewParent;
import android.view.ViewGroup;
import android.widget.TextView;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Runtime injected into Game Screen Translate by Morphe.
 *
 * The app's AITextBlock already exposes the OCR background color and screen
 * rectangle. This runtime applies those values to the native translation card.
 */
public final class GSTPopupRuntime {
    private GSTPopupRuntime() {}

    public static void apply(View floatResult, Object textBlock) {
        if (floatResult == null || textBlock == null) return;

        try {
            Object binding = readField(floatResult, "binding");
            if (binding == null) return;

            Object cardObject = readField(binding, "cardPopup");
            if (!(cardObject instanceof View)) return;
            final View card = (View) cardObject;

            Object colorObject = invoke(textBlock, "getBackgroundColor");
            if (!(colorObject instanceof Number)) return;
            final int background = ((Number) colorObject).intValue();

            int foreground = contrastingTextColor(background);
            setCardBackground(card, background);

            Object origin = readField(binding, "origin");
            Object translation = readField(binding, "translation");
            if (origin instanceof TextView) {
                ((TextView) origin).setTextColor(foreground);
            }
            if (translation instanceof TextView) {
                ((TextView) translation).setTextColor(foreground);
            }

            Object rectObject = invoke(textBlock, "getRect");
            if (!(rectObject instanceof Rect)) return;
            final Rect selected = new Rect((Rect) rectObject);

            // showPopup() has already made popupLayout visible when this callback
            // runs. post() waits for the card's final measured size before anchoring.
            card.post(() -> placeAtSelection(card, selected));
        } catch (Throwable ignored) {
            // A patch callback must never break the host app's translation flow.
        }
    }

    private static void placeAtSelection(View card, Rect selected) {
        try {
            ViewParent viewParent = card.getParent();
            if (!(viewParent instanceof View)) return;
            View parent = (View) viewParent;

            int parentWidth = parent.getWidth();
            int parentHeight = parent.getHeight();
            int cardWidth = card.getMeasuredWidth();
            int cardHeight = card.getMeasuredHeight();
            if (cardWidth <= 0) cardWidth = card.getWidth();
            if (cardHeight <= 0) cardHeight = card.getHeight();

            float margin = card.getResources().getDisplayMetrics().density * 6.0f;
            float x = selected.left;
            // Keep the card attached to the selected block. Prefer above the
            // selection; use below when there is not enough room above it.
            float y = selected.top - cardHeight - margin;
            if (y < 0) y = selected.bottom + margin;

            if (parentWidth > 0 && cardWidth > 0) {
                x = Math.max(0.0f, Math.min(x, parentWidth - cardWidth));
            }
            if (parentHeight > 0 && cardHeight > 0) {
                y = Math.max(0.0f, Math.min(y, parentHeight - cardHeight));
            }

            card.setX(x);
            card.setY(y);
        } catch (Throwable ignored) {
            // Do not interfere with displaying the native translation.
        }
    }

    private static void setCardBackground(View card, int color) {
        try {
            Method method = card.getClass().getMethod("setCardBackgroundColor", int.class);
            method.invoke(card, color);
        } catch (Throwable ignored) {
            card.setBackgroundColor(color);
        }
    }

    private static int contrastingTextColor(int color) {
        int alpha = Color.alpha(color);
        int red = composite(Color.red(color), alpha, 255);
        int green = composite(Color.green(color), alpha, 255);
        int blue = composite(Color.blue(color), alpha, 255);

        double r = linearize(red / 255.0);
        double g = linearize(green / 255.0);
        double b = linearize(blue / 255.0);
        double luminance = 0.2126 * r + 0.7152 * g + 0.0722 * b;
        return luminance > 0.50 ? Color.rgb(24, 24, 24) : Color.WHITE;
    }

    private static int composite(int foreground, int alpha, int background) {
        return (foreground * alpha + background * (255 - alpha)) / 255;
    }

    private static double linearize(double value) {
        return value <= 0.04045
                ? value / 12.92
                : Math.pow((value + 0.055) / 1.055, 2.4);
    }

    private static Object invoke(Object target, String name) {
        if (target == null) return null;
        try {
            Method method = target.getClass().getMethod(name);
            method.setAccessible(true);
            return method.invoke(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object readField(Object target, String name) {
        if (target == null) return null;
        for (Class<?> type = target.getClass(); type != null; type = type.getSuperclass()) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(target);
            } catch (Throwable ignored) {
                // Continue through the class hierarchy.
            }
        }
        return null;
    }
}
