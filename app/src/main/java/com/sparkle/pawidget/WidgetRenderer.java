package com.sparkle.pawidget;

import android.annotation.TargetApi;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.RectF;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.format.DateUtils;
import android.text.style.TypefaceSpan;
import android.util.Log;
import android.util.TypedValue;
import android.view.View;
import android.widget.RemoteViews;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Builds and pushes RemoteViews for every placed widget, each with its own (or the global) WidgetPrefs and a
 * layout picked for its size: Classic, Compact, Hero or Studio.
 * THREADING: call from Events.EXEC (bitmaps and library queries happen here).
 */
final class WidgetRenderer {
    private static final String TAG = "SparkleRender";

    /** Invisible tap-to-seek strips laid over the progress bar (part_progress.xml). */
    static final int[] SEEK_ZONES = {
            R.id.zone_0, R.id.zone_1, R.id.zone_2, R.id.zone_3, R.id.zone_4,
            R.id.zone_5, R.id.zone_6, R.id.zone_7, R.id.zone_8, R.id.zone_9,
            R.id.zone_10, R.id.zone_11, R.id.zone_12, R.id.zone_13, R.id.zone_14,
            R.id.zone_15, R.id.zone_16, R.id.zone_17, R.id.zone_18, R.id.zone_19,
    };
    private static final String[] FONT_FAMILIES = {null, "sans-serif-condensed", "serif", "monospace"};
    /** Shuffle / repeat while off: white at 38% (#61FFFFFF). */
    private static final int TOGGLE_OFF_ALPHA = 0x61;

    /** Per widget: progress steps last pushed, and layout in use. */
    private static final Map<Integer, Integer> sLastLit = new HashMap<>();
    private static final Map<Integer, Integer> sLayout = new HashMap<>();
    /** Per widget: the track crossfade (art + card) and the play / pause crossfade. */
    private static final Map<Integer, FadeState> sTrackFade = new HashMap<>(), sPlayFade = new HashMap<>();
    /** How long each crossfade runs (its anim duration plus a margin): fade_*_slow and fade_*_fast. */
    private static final long TRACK_FADE_MS = 700, PLAY_FADE_MS = 340; // play_morph_in/out run 300ms
    /** Breathing-light tint alpha at each blob's core: ~18% and ~12%. */
    private static final int AURORA_A_ALPHA = 0x2E, AURORA_B_ALPHA = 0x1F;

    private WidgetRenderer() {}

    // ==================================================================================== sizing

    /**
     * Layout choice, scales and pixel geometry of one widget for its prefs. Scales are solved so every element of
     * the chosen layout fits the widget's height and width; positions of the art and play button are known so the
     * card can light them.
     */
    static final class Size {
        private static final float PAD = 16, MIN_GAP = 8, CONTROL_BOOST = 1.15f;
        /** Classic: clear space above and below the scrubber, and extra side inset of the times row (dimens.xml). */
        static final float SCRUB_GAP = 14, TIMES_INSET = 6;
        /** Narrowest tap box of any icon button. Glyphs keep their size; the extra width becomes side padding. */
        static final float MIN_TAP = 40;
        /** Visible space between the like glyph and its neighbor: the title (Classic) or the format pill. */
        static final float HEART_GAP_CLASSIC = 12, HEART_GAP_ROW = 10;
        private static final boolean SCALABLE = Build.VERSION.SDK_INT >= 31;

        final int kind, layoutRes, wDp, hDp, cardW, cardH, waveW, waveH;
        final float scale, ctrlScale, textScale, artDp, waveDp;
        final int queueRows;
        private final WidgetPrefs prefs;
        private float artX, artY, playX, playY; // dp, for glows

        Size(Context ctx, int wDp, int hDp, WidgetPrefs p) {
            this.wDp = wDp;
            this.hDp = hDp;
            this.prefs = p;
            float d = ctx.getResources().getDisplayMetrics().density;
            int auto = hDp < 190 ? WidgetPrefs.LAYOUT_COMPACT
                    : hDp >= 1.25f * wDp && hDp >= 300 ? WidgetPrefs.LAYOUT_HERO : WidgetPrefs.LAYOUT_CLASSIC;
            int k = p.layout;
            // A chosen layout only applies where it physically fits; otherwise use what Auto would pick.
            if (k == WidgetPrefs.LAYOUT_AUTO
                    || (k == WidgetPrefs.LAYOUT_HERO && (hDp < 300 || hDp < 1.1f * wDp))
                    || (k == WidgetPrefs.LAYOUT_STUDIO && hDp < 220)
                    || (k == WidgetPrefs.LAYOUT_CLASSIC && hDp < 190)) {
                k = auto;
            }
            kind = k;
            float user = p.sizePercent / 100f;
            float s, c, t, art, wave;
            int rows = 0;
            switch (kind) {
                case WidgetPrefs.LAYOUT_COMPACT: {
                    layoutRes = R.layout.widget_compact;
                    float fit = Math.min((hDp - 24) / 84f, (wDp - 160) / 200f);
                    s = clampScale(Math.min(fit * user, fit));
                    c = s;
                    t = s;
                    art = 84 * s;
                    wave = 18 * s;
                    artX = 12;
                    artY = (hDp - art) / 2f;
                    playX = wDp - 12 - tapW(24 * c, 3) - 4 - 24 * c;
                    playY = hDp / 2f;
                    break;
                }
                case WidgetPrefs.LAYOUT_HERO: {
                    layoutRes = R.layout.widget_hero;
                    // Tall widgets keep ~130dp under the player for the up-next queue.
                    boolean wantQueue = p.showUpNext && hDp > 1.6f * wDp;
                    float reserve = wantQueue ? 130 : 0;
                    float fit = 0.6f;
                    for (float x = 1.6f; x >= 0.6f; x -= 0.01f) {
                        float a = Math.min(wDp - 48, hDp - heroNeedWithoutArt(x, ctrl(x, wDp, p), x, p) - reserve);
                        if (a >= 100 * x) {
                            fit = x;
                            break;
                        }
                    }
                    s = clampScale(Math.min(fit * user, fit));
                    c = ctrl(s, wDp, p);
                    t = s;
                    float rest = hDp - heroNeedWithoutArt(s, c, t, p);
                    art = Math.max(64, Math.min(wDp - 48, rest - reserve));
                    float spare = rest - art;
                    if (wantQueue && spare >= 64) rows = (int) ((spare - 22) / (38 * t));
                    wave = 28 * s;
                    artX = (wDp - art) / 2f;
                    artY = PAD;
                    playX = wDp / 2f;
                    playY = PAD + art + heroTextBlock(t, p) + 10 + 28 * c;
                    break;
                }
                case WidgetPrefs.LAYOUT_STUDIO: {
                    layoutRes = R.layout.widget_studio;
                    float fit = 0.6f;
                    for (float x = 1.6f; x >= 0.6f; x -= 0.01f) {
                        if (32 + 64 * x + 12 + 120 <= wDp && hDp - studioNeed(x, ctrl(x, wDp, p), x, p) >= 56 * x) {
                            fit = x;
                            break;
                        }
                    }
                    s = clampScale(Math.min(fit * user, fit));
                    c = ctrl(s, wDp, p);
                    t = s;
                    art = 64 * s;
                    wave = Math.max(40, hDp - studioNeed(s, c, t, p));
                    artX = PAD;
                    artY = PAD + (Math.max(art, columnHeight(t, p, 18, 13)) - art) / 2f;
                    playX = wDp / 2f;
                    playY = PAD + Math.max(art, columnHeight(t, p, 18, 13)) + 10 + wave + 2 + 26 * 1.2f * t + 6 + 28 * c;
                    break;
                }
                default: {
                    layoutRes = R.layout.widget_player;
                    float fit = 0.6f;
                    for (float x = 1.8f; x >= 0.6f; x -= 0.01f) {
                        // art + gap + at least 110dp of title + the like button beside it
                        float header = 104 * x + 16 + 110 + (p.showFavorite ? heartSpan(20 * x, 4, HEART_GAP_CLASSIC) : 0);
                        if (2 * PAD + header <= wDp && classicNeed(x, ctrl(x, wDp, p), x, p) <= hDp) {
                            fit = x;
                            break;
                        }
                    }
                    s = clampScale(Math.min(fit * user, fit));
                    c = ctrl(s, wDp, p);
                    float tt = Math.min(2f, s * Math.max(1f, user) * 1.08f);
                    while (tt > s && classicNeed(s, c, tt, p) > hDp) tt -= 0.02f;
                    t = Math.max(s, tt);
                    art = 104 * s;
                    wave = 28 * s;
                    float top = Math.max(art, classicColumn(t, p));
                    float rest = hDp - 2 * PAD - top - 56 * c - metaHeight(s, t, p, false) - bottomHeight(s, t, p);
                    float gap = Math.max(MIN_GAP, rest / 2f);
                    artX = PAD;
                    artY = PAD + (top - art) / 2f;
                    playX = wDp / 2f;
                    playY = PAD + top + gap + 28 * c;
                    break;
                }
            }
            if (!SCALABLE) {
                s = c = t = 1f;
                art = kind == WidgetPrefs.LAYOUT_COMPACT ? 84 : kind == WidgetPrefs.LAYOUT_STUDIO ? 64 : 104;
            }
            scale = s;
            ctrlScale = c;
            textScale = t;
            artDp = art;
            waveDp = wave;
            queueRows = rows;
            cardW = Math.max(1, Math.round(wDp * d));
            cardH = Math.max(1, Math.round(hDp * d));
            float waveWidthDp = kind == WidgetPrefs.LAYOUT_COMPACT
                    ? wDp - 24 - art - 12 - 6 - (2 * tapW(24 * c, 3) + 48 * c + 8) : wDp - 2 * PAD;
            waveW = Math.max(1, Math.round(waveWidthDp * d));
            waveH = Math.max(1, Math.round(wave * d));
        }

        private static float clampScale(float v) {
            return Math.max(0.55f, Math.min(1.8f, v));
        }

        /** Control scale for art scale s: boosted, but the whole row of tap boxes (plus 6dp gaps) must fit the card. */
        private static float ctrl(float s, int wDp, WidgetPrefs p) {
            boolean side = p.hasSideButtons();
            int gaps = (side ? 5 : 3) + 1;
            float avail = wDp - 2 * PAD - gaps * 6;
            float c = s * CONTROL_BOOST;
            while (c > 0.3f && controlsWidth(c, side) > avail) c -= 0.01f;
            return c;
        }

        /** Transport row width at control scale c: play disc, previous / next, and shuffle / repeat when shown. */
        private static float controlsWidth(float c, boolean side) {
            return 56 * c + 2 * tapW(26 * c, 3) + (side ? 2 * tapW(22 * c, 3) : 0);
        }

        /** Tap box width for a glyph that wants at least {@code pad} dp each side. */
        static float tapW(float glyph, float pad) {
            return Math.max(MIN_TAP, glyph + 2 * pad);
        }

        /** Side padding that keeps a glyph its size inside its tap box. */
        static float tapPad(float glyph, float pad) {
            return (tapW(glyph, pad) - glyph) / 2;
        }

        /**
         * Width the like button takes from its row: {@code gap} of visible space, then the glyph flush with the content
         * edge (the box's right padding hangs into the card padding; its left padding counts toward the gap).
         */
        static float heartSpan(float glyph, float pad, float gap) {
            return Math.max(gap, tapPad(glyph, pad)) + glyph;
        }

        /** Studio text column: status, one-line title, artist. */
        private static float columnHeight(float t, WidgetPrefs p, float titleSp, float artistSp) {
            return (p.showStatus ? 11 * 1.2f * t + 5 : 0) + titleSp * 1.2f * t + (p.showArtist ? 5 + artistSp * 1.2f * t : 0);
        }

        /** Classic's like button, beside the title: sized with the text so it stays in proportion to it. */
        static float classicHeart(float t) {
            return 20 * t + 8;
        }

        /** Classic text column: status, title row (title + like button), artist, up next. */
        private static float classicColumn(float t, WidgetPrefs p) {
            float titleRow = Math.max(20 * 1.2f * t, p.showFavorite ? classicHeart(t) : 0);
            return (p.showStatus ? 11 * 1.2f * t + 5 : 0) + titleRow
                    + (p.showArtist ? 5 + 14 * 1.2f * t : 0) + (p.showUpNext ? 7 + 11.5f * 1.2f * t : 0);
        }

        /** Whether the utility row has anything to show; the like button only counts where it lives in that row. */
        private static boolean hasMeta(WidgetPrefs p, boolean heartInRow) {
            return p.showFormat || (heartInRow && p.showFavorite) || p.showQuickActions;
        }

        private static float metaHeight(float s, float t, WidgetPrefs p, boolean heartInRow) {
            return hasMeta(p, heartInRow) ? Math.max(20 * s + 10, 11 * 1.2f * t + 8 * s) : 0;
        }

        /** Classic: gap, scrubber, and (with times) gap + times row. */
        private static float bottomHeight(float s, float t, WidgetPrefs p) {
            return SCRUB_GAP + 28 * s + (p.showTimes ? SCRUB_GAP + 12 * 1.2f * t : 0);
        }

        private static float classicNeed(float s, float c, float t, WidgetPrefs p) {
            float top = Math.max(104 * s, classicColumn(t, p));
            return 2 * PAD + top + 2 * MIN_GAP + 56 * c + metaHeight(s, t, p, false) + bottomHeight(s, t, p);
        }

        private static float heroTextBlock(float t, WidgetPrefs p) {
            return (p.showStatus ? 12 + 11 * 1.2f * t + 5 : 0) + 2 * 22 * 1.15f * t
                    + (p.showArtist ? 5 + 15 * 1.2f * t : 0) + (p.showUpNext ? 7 + 11.5f * 1.2f * t : 0);
        }

        private static float heroNeedWithoutArt(float s, float c, float t, WidgetPrefs p) {
            return 2 * PAD + heroTextBlock(t, p) + 10 + 56 * c + (hasMeta(p, true) ? 6 + metaHeight(s, t, p, true) : 0)
                    + 8 + 28 * s + (p.showTimes ? 4 + 12 * 1.2f * t : 0);
        }

        private static float studioNeed(float s, float c, float t, WidgetPrefs p) {
            float top = Math.max(64 * s, columnHeight(t, p, 18, 13));
            return 2 * PAD + top + 10 + (p.showTimes ? 2 + 26 * 1.2f * t : 0) + 6 + 56 * c
                    + (hasMeta(p, true) ? 6 + metaHeight(s, t, p, true) : 0);
        }

        /** Art rect and play-button center on the card, in bitmap px ({@code pxPerDp} = density x bitmap scale). */
        WidgetGraphicsHelper.CardGeometry geometry(float pxPerDp, int artShape) {
            RectF artRect = new RectF(artX * pxPerDp, artY * pxPerDp, (artX + artDp) * pxPerDp, (artY + artDp) * pxPerDp);
            float artR = WidgetGraphicsHelper.artRadius(artShape, Math.round(artDp * pxPerDp));
            float playR = (kind == WidgetPrefs.LAYOUT_COMPACT ? 24 : 28) * ctrlScale;
            return new WidgetGraphicsHelper.CardGeometry(artRect, artR, playX * pxPerDp, playY * pxPerDp, playR * pxPerDp);
        }

        /**
         * Everything the card bitmap's glows depend on. The art and play positions are keyed directly: they move with
         * the Show options (status, artist, up next, like, format, quick actions, times) even when no scale changes.
         */
        String geometryKey() {
            return kind + ":" + wDp + "x" + hDp + "@" + scale + "/" + ctrlScale + "/" + textScale + "/" + artDp
                    + "|" + Math.round(artX * 10) + "," + Math.round(artY * 10) + "," + Math.round(playX * 10) + "," + Math.round(playY * 10);
        }

        /** Launcher-reported size: portrait uses (minWidth, maxHeight), landscape (maxWidth, minHeight). */
        static Size of(Context ctx, AppWidgetManager mgr, int id, WidgetPrefs p) {
            Bundle o = mgr.getAppWidgetOptions(id);
            boolean portrait = ctx.getResources().getConfiguration().orientation != Configuration.ORIENTATION_LANDSCAPE;
            int w = o.getInt(portrait ? AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH : AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH);
            int h = o.getInt(portrait ? AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT : AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT);
            return new Size(ctx, w > 0 ? w : 340, h > 0 ? h : 250, p);
        }
    }

    // ==================================================================================== updates

    static int[] widgetIds(Context ctx) {
        try {
            return AppWidgetManager.getInstance(ctx).getAppWidgetIds(new ComponentName(ctx, SparkleWidgetProvider.class));
        } catch (Throwable th) {
            Log.w(TAG, "getAppWidgetIds failed", th);
            return new int[0];
        }
    }

    /** Full update of every widget at its own size and style. */
    static void updateAll(Context ctx) {
        int[] ids = widgetIds(ctx);
        if (ids.length == 0) return;
        AppWidgetManager mgr = AppWidgetManager.getInstance(ctx);
        PlayerState.Snapshot s = PlayerState.get(ctx).snapshot();
        for (int id : ids) {
            try {
                WidgetPrefs p = WidgetPrefs.forWidget(ctx, id).copy();
                Size size = Size.of(ctx, mgr, id, p);
                mgr.updateAppWidget(id, build(ctx, s, p, size, id));
                sLastLit.put(id, litFor(ctx, s, p, size));
                sLayout.put(id, size.layoutRes);
            } catch (Throwable th) {
                Log.e(TAG, "updateAppWidget failed for " + id, th);
            }
        }
        long retry = VisualCache.artRetryDelayMs(s);
        if (retry > 0) Events.retryLater(ctx, retry);
    }

    /**
     * Once-a-second tick: resends only the progress bar, and only when it visibly moved. Except right after a
     * crossfade: the system merges a partial update into the last full one and the launcher reapplies all of it, so
     * that full update's setDisplayedChild would replay the fade on every tick. So while a fade runs the tick waits,
     * and once it's done one full update without the flip replaces it (and fills the slot that faded out).
     */
    static void updateProgress(Context ctx) {
        int[] ids = widgetIds(ctx);
        if (ids.length == 0) return;
        AppWidgetManager mgr = AppWidgetManager.getInstance(ctx);
        PlayerState.Snapshot s = PlayerState.get(ctx).snapshot();
        long now = SystemClock.uptimeMillis();
        for (int id : ids) {
            try {
                Integer layout = sLayout.get(id);
                if (layout == null) continue; // no full update yet in this process: wait for one
                WidgetPrefs p = WidgetPrefs.forWidget(ctx, id).copy();
                Size size = Size.of(ctx, mgr, id, p);
                if (size.layoutRes != layout) continue;
                FadeState tf = sTrackFade.get(id), pf = sPlayFade.get(id);
                if ((tf != null && tf.dirty) || (pf != null && pf.dirty)) {
                    if ((tf != null && tf.running(now, TRACK_FADE_MS)) || (pf != null && pf.running(now, PLAY_FADE_MS))) continue;
                    mgr.updateAppWidget(id, build(ctx, s, p, size, id));
                    sLastLit.put(id, litFor(ctx, s, p, size));
                    continue;
                }
                int lit = litFor(ctx, s, p, size);
                Integer last = sLastLit.get(id);
                if (last != null && last == lit) continue;
                RemoteViews rv = new RemoteViews(ctx.getPackageName(), layout);
                rv.setImageViewBitmap(R.id.waveform, VisualCache.progress(ctx, s, p, size.waveW, size.waveH, size.scale, lit,
                        VisualCache.accent(ctx, s, p)));
                mgr.partiallyUpdateAppWidget(id, rv);
                sLastLit.put(id, lit);
            } catch (Throwable th) {
                Log.e(TAG, "progress update failed for " + id, th);
            }
        }
    }

    /** Same views the home screen gets, for the in-app preview. */
    static RemoteViews buildPreview(Context ctx, WidgetPrefs prefs, int wDp, int hDp) {
        WidgetPrefs p = prefs.copy();
        return build(ctx, PlayerState.get(ctx).snapshot(), p, new Size(ctx, wDp, hDp, p), 0);
    }

    static void forget(int widgetId) {
        sLastLit.remove(widgetId);
        sLayout.remove(widgetId);
        sTrackFade.remove(widgetId);
        sPlayFade.remove(widgetId);
    }

    private static int litFor(Context ctx, PlayerState.Snapshot s, WidgetPrefs p, Size size) {
        return WidgetGraphicsHelper.litBars(s.progress(), VisualCache.progressSteps(ctx, p, size.waveW, size.scale));
    }

    // ==================================================================================== build

    private static RemoteViews build(Context ctx, PlayerState.Snapshot s, WidgetPrefs p, Size size, int widgetId) {
        RemoteViews rv = new RemoteViews(ctx.getPackageName(), size.layoutRes);
        boolean modern = Build.VERSION.SDK_INT >= 31;
        int accent = VisualCache.accent(ctx, s, p);
        int accentLight = WidgetGraphicsHelper.lighten(accent, 0.25f);
        float density = ctx.getResources().getDisplayMetrics().density;
        WidgetGraphicsHelper.Ambient ambient = VisualCache.ambient(ctx, s);

        // ---- crossfade on track change (art and card)
        Fade track = fade(sTrackFade, widgetId, s.trackKey(), p.fxCrossfade, TRACK_FADE_MS);

        // ---- card
        Bitmap bg = VisualCache.background(ctx, s, p, size, accent);
        if (bg != null) {
            track.apply(rv, R.id.card_flip, R.id.card_bg_a, R.id.card_bg_b, bg);
            rv.setViewVisibility(R.id.card_flip, View.VISIBLE);
        } else {
            rv.setViewVisibility(R.id.card_flip, View.GONE);
        }
        if (modern) rv.setViewOutlinePreferredRadius(R.id.widget_root, p.cornerDp, TypedValue.COMPLEX_UNIT_DIP);

        // ---- breathing lights (only while playing)
        boolean breathe = modern && p.fxBreathing && s.playing && p.background != WidgetPrefs.BG_CLEAR;
        rv.setViewVisibility(R.id.aurora_a, breathe ? View.VISIBLE : View.GONE);
        rv.setViewVisibility(R.id.aurora_b, breathe ? View.VISIBLE : View.GONE);
        if (breathe) {
            boolean dark = p.background == WidgetPrefs.BG_DARK;
            // Low and calm: ~18% and ~12% at the blobs' cores, falling off softly (aurora_a / aurora_b).
            int a = WidgetGraphicsHelper.withAlpha(dark ? accent : WidgetGraphicsHelper.lighten(ambient.vibrant, 0.1f), AURORA_A_ALPHA);
            int b = WidgetGraphicsHelper.withAlpha(dark ? accent : WidgetGraphicsHelper.lighten(ambient.dominant, 0.15f), AURORA_B_ALPHA);
            rv.setColorStateList(R.id.aurora_a, "setIndeterminateTintList", ColorStateList.valueOf(a));
            rv.setColorStateList(R.id.aurora_b, "setIndeterminateTintList", ColorStateList.valueOf(b));
        }

        // ---- art (crossfade slot) + vinyl spin
        Bitmap art = VisualCache.art(ctx, s, p.artShape);
        track.apply(rv, R.id.art_flip, R.id.art_a, R.id.art_b, art);
        rv.setViewVisibility(R.id.vinyl_spin, p.artShape == WidgetPrefs.ART_VINYL && s.playing ? View.VISIBLE : View.GONE);

        applyScale(ctx, rv, size, p);

        // ---- text
        String title, subtitle;
        if (s.hasTrack) {
            title = !s.title.isEmpty() ? s.title : ctx.getString(R.string.unknown_title);
            subtitle = !s.artist.isEmpty() ? s.artist : !s.album.isEmpty() ? s.album : ctx.getString(R.string.unknown_artist);
        } else {
            title = ctx.getString(R.string.idle_title);
            subtitle = ctx.getString(R.string.idle_subtitle);
        }
        rv.setTextViewText(R.id.title, font(title, p));
        rv.setTextViewText(R.id.artist, font(subtitle, p));
        rv.setViewVisibility(R.id.artist, p.showArtist ? View.VISIBLE : View.GONE);

        if (p.showStatus && s.hasTrack) {
            String status = ctx.getString(s.playing ? R.string.status_playing : R.string.status_paused);
            if (s.listSize > 1 && s.posInList >= 0) status += " · " + (s.posInList + 1) + "/" + s.listSize;
            rv.setTextViewText(R.id.status_label, font(status, p));
            rv.setTextColor(R.id.status_label, accentLight);
            rv.setViewVisibility(R.id.status_row, View.VISIBLE);
            boolean bars = modern && p.fxBars && s.playing;
            rv.setViewVisibility(R.id.eq_bars, bars ? View.VISIBLE : View.GONE);
            if (bars) rv.setColorStateList(R.id.eq_bars, "setIndeterminateTintList", ColorStateList.valueOf(accentLight));
        } else {
            rv.setViewVisibility(R.id.status_row, View.GONE);
        }

        // ---- up next (line) / queue (Hero list)
        bindUpNext(ctx, rv, s, p, size, widgetId == 0);

        // ---- controls
        int discPx = Math.round((size.kind == WidgetPrefs.LAYOUT_COMPACT ? 48 : 56) * size.ctrlScale * density);
        // Play / pause: when, and only when, playing changes, the circle (paused) and squircle (playing) crossfade on
        // a 300ms spring curve (play_morph_in/out); press squeezes it (play_press). Its shadow is in the card.
        for (int id : new int[]{R.id.play_a, R.id.play_b}) { // drop the XML placeholder's disc and padding
            rv.setInt(id, "setBackgroundResource", 0);
            rv.setViewPadding(id, 0, 0, 0, 0);
        }
        int discBase = WidgetGraphicsHelper.playDiscBase(p, ambient, accent);
        fade(sPlayFade, widgetId, s.playing, true, PLAY_FADE_MS).apply(rv, R.id.btn_play, R.id.play_a, R.id.play_b,
                VisualCache.playDisc(ctx, discPx, discBase, s.playing));
        rv.setContentDescription(R.id.btn_play, ctx.getString(s.playing ? R.string.cd_pause : R.string.cd_play));
        bindSideButtons(ctx, rv, s, p, accent);

        // ---- utility row: quick actions + format pill (+ like, outside Classic)
        bindMeta(ctx, rv, s, p, size, accent, accentLight);

        // ---- progress + times (+ sleep countdown / output device in the middle)
        rv.setImageViewBitmap(R.id.waveform,
                VisualCache.progress(ctx, s, p, size.waveW, size.waveH, size.scale, litFor(ctx, s, p, size), accent));
        rv.setViewVisibility(R.id.times_row, p.showTimes && size.kind != WidgetPrefs.LAYOUT_COMPACT ? View.VISIBLE : View.GONE);
        applyTimes(rv, s);
        // The device name needs room between the two times; the short sleep countdown always fits. Classic insets
        // its times row from the card's corners, which takes that much from the middle.
        float timesInset = size.kind == WidgetPrefs.LAYOUT_CLASSIC ? 2 * Size.TIMES_INSET : 0;
        bindCenterInfo(ctx, rv, s, p, accentLight, size.wDp >= 280 + timesInset + 40 * (size.textScale - 1));

        // ---- clicks: transport goes straight to Poweramp; the rest through our receiver (state + icon update)
        PendingIntent open = PA.openPlayerPendingIntent(ctx);
        rv.setOnClickPendingIntent(R.id.art_box, open);
        rv.setOnClickPendingIntent(R.id.title, open);
        rv.setOnClickPendingIntent(R.id.artist, open);
        rv.setOnClickPendingIntent(R.id.status_row, open);
        rv.setOnClickPendingIntent(R.id.btn_prev, PA.commandPendingIntent(ctx, PA.CMD_PREVIOUS));
        rv.setOnClickPendingIntent(R.id.btn_play, PA.commandPendingIntent(ctx, PA.CMD_TOGGLE_PLAY_PAUSE));
        rv.setOnClickPendingIntent(R.id.btn_next, PA.commandPendingIntent(ctx, PA.CMD_NEXT));
        rv.setOnClickPendingIntent(R.id.btn_favorite, action(ctx, WidgetActionReceiver.ACTION_FAVORITE, 0, 902));
        rv.setOnClickPendingIntent(R.id.btn_eq, PA.openScreenPendingIntent(ctx, PA.ACTION_OPEN_EQ, 300));
        rv.setOnClickPendingIntent(R.id.eq_preset, action(ctx, WidgetActionReceiver.ACTION_EQ_NEXT, 0, 905));
        rv.setOnClickPendingIntent(R.id.btn_library, PA.openScreenPendingIntent(ctx, PA.ACTION_OPEN_LIBRARY, 301));
        rv.setOnClickPendingIntent(R.id.btn_sleep, action(ctx, WidgetActionReceiver.ACTION_SLEEP, 0, 906));
        rv.setOnClickPendingIntent(R.id.btn_vol_down, action(ctx, WidgetActionReceiver.ACTION_VOL_DOWN, 0, 907));
        rv.setOnClickPendingIntent(R.id.btn_vol_up, action(ctx, WidgetActionReceiver.ACTION_VOL_UP, 0, 908));
        rv.setOnClickPendingIntent(R.id.center_info, action(ctx, WidgetActionReceiver.ACTION_SLEEP, 0, 909));
        for (int i = 0; i < SEEK_ZONES.length; i++) {
            rv.setOnClickPendingIntent(SEEK_ZONES[i], action(ctx, WidgetActionReceiver.ACTION_SEEK, i, 1000 + i));
        }
        return rv;
    }

    /**
     * One step of a two-slot ViewFlipper crossfade: a change goes into the other slot and fades in.
     * <ul>
     * <li>setDisplayedChild replays the fade even for the slot already showing, so it's only sent on a real change,
     * and {@link #updateProgress} keeps progress ticks from replaying it afterwards.</li>
     * <li>Slot 0 also gets the current image, because a fresh inflation (launcher restart) shows slot 0, except
     * while slot 0 is still fading out (that update is then left {@link FadeState#dirty} for a later fill).</li>
     * <li>The first update in this process fills both slots: the launcher may still be showing either one.</li>
     * </ul>
     */
    private static final class Fade {
        final int slot;
        final boolean flip, fillA, fillB;

        Fade(int slot, boolean flip, boolean fillA, boolean fillB) {
            this.slot = slot;
            this.flip = flip;
            this.fillA = fillA;
            this.fillB = fillB;
        }

        void apply(RemoteViews rv, int flipper, int a, int b, Bitmap image) {
            if (fillA) rv.setImageViewBitmap(a, image);
            if (fillB) rv.setImageViewBitmap(b, image);
            if (flip) rv.setDisplayedChild(flipper, slot);
        }
    }

    /** Per widget and per crossfade: slot showing, what it shows, when it last flipped. */
    private static final class FadeState {
        int slot;
        Object key;
        long flipAt = Long.MIN_VALUE;
        /** The last full update needs replacing before a partial one: it flipped, or skipped filling slot 0. */
        boolean dirty;

        boolean running(long now, long fadeMs) {
            return flipAt != Long.MIN_VALUE && now - flipAt < fadeMs;
        }
    }

    /**
     * Next crossfade step for {@code widgetId} now showing {@code key}; {@code animate} false swaps in place.
     * {@code fadeMs} is how long a flip takes to finish.
     */
    private static Fade fade(Map<Integer, FadeState> states, int widgetId, Object key, boolean animate, long fadeMs) {
        if (widgetId == 0) return new Fade(0, false, true, false); // in-app preview: never flips
        FadeState st = states.get(widgetId);
        boolean first = st == null;
        if (first) states.put(widgetId, st = new FadeState());
        long now = SystemClock.uptimeMillis();
        boolean flip = animate && !first && !st.key.equals(key);
        boolean slot0FadingOut = !flip && st.slot == 1 && st.running(now, fadeMs);
        if (flip) {
            st.slot = 1 - st.slot;
            st.flipAt = now;
        }
        st.key = key;
        boolean fillA = st.slot == 0 || !(flip || slot0FadingOut);
        st.dirty = flip || !fillA;
        return new Fade(st.slot, flip, fillA, st.slot == 1 || first);
    }

    private static CharSequence font(String text, WidgetPrefs p) {
        String family = p.font >= 0 && p.font < FONT_FAMILIES.length ? FONT_FAMILIES[p.font] : null;
        if (family == null || text.isEmpty()) return text;
        SpannableString ss = new SpannableString(text);
        ss.setSpan(new TypefaceSpan(family), 0, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return ss;
    }

    private static void bindSideButtons(Context ctx, RemoteViews rv, PlayerState.Snapshot s, WidgetPrefs p, int accent) {
        if (!p.hasSideButtons()) {
            rv.setViewVisibility(R.id.btn_left, View.GONE);
            rv.setViewVisibility(R.id.btn_right, View.GONE);
            return;
        }
        rv.setViewVisibility(R.id.btn_left, View.VISIBLE);
        rv.setViewVisibility(R.id.btn_right, View.VISIBLE);
        if (p.shuffleRepeat()) {
            // Off: white at 38%. On: full white with an indicator dot beneath (the *_on drawables), or the accent when
            // the user picked a fixed accent color (Glass, album and wallpaper accents keep toggles white).
            int on = p.fixedAccent() ? accent | 0xFF000000 : 0xFFFFFFFF;
            boolean shuffle = s.shuffleOn(), repeat = s.repeatOn(), one = s.repeat == PA.REPEAT_SONG;
            rv.setImageViewResource(R.id.btn_left, shuffle ? R.drawable.ic_shuffle_on : R.drawable.ic_shuffle);
            rv.setInt(R.id.btn_left, "setColorFilter", shuffle ? on : 0xFFFFFFFF);
            rv.setInt(R.id.btn_left, "setImageAlpha", shuffle ? 0xFF : TOGGLE_OFF_ALPHA);
            rv.setContentDescription(R.id.btn_left, ctx.getString(shuffle ? R.string.cd_shuffle_on : R.string.cd_shuffle_off));
            rv.setOnClickPendingIntent(R.id.btn_left, action(ctx, WidgetActionReceiver.ACTION_SHUFFLE, 0, 900));
            rv.setImageViewResource(R.id.btn_right, one ? R.drawable.ic_repeat_one_on
                    : repeat ? R.drawable.ic_repeat_on : R.drawable.ic_repeat);
            rv.setInt(R.id.btn_right, "setColorFilter", repeat ? on : 0xFFFFFFFF);
            rv.setInt(R.id.btn_right, "setImageAlpha", repeat ? 0xFF : TOGGLE_OFF_ALPHA);
            rv.setContentDescription(R.id.btn_right, ctx.getString(
                    one ? R.string.cd_repeat_one : repeat ? R.string.cd_repeat_on : R.string.cd_repeat_off));
            rv.setOnClickPendingIntent(R.id.btn_right, action(ctx, WidgetActionReceiver.ACTION_REPEAT, 0, 901));
        } else {
            rv.setImageViewResource(R.id.btn_left, R.drawable.ic_replay10);
            rv.setImageViewResource(R.id.btn_right, R.drawable.ic_forward10);
            for (int id : new int[]{R.id.btn_left, R.id.btn_right}) {
                rv.setInt(id, "setColorFilter", 0xFFFFFFFF);
                rv.setInt(id, "setImageAlpha", 0xCC);
            }
            rv.setContentDescription(R.id.btn_left, ctx.getString(R.string.cd_back10));
            rv.setContentDescription(R.id.btn_right, ctx.getString(R.string.cd_fwd10));
            rv.setOnClickPendingIntent(R.id.btn_left, action(ctx, WidgetActionReceiver.ACTION_SKIP_BACK, 0, 903));
            rv.setOnClickPendingIntent(R.id.btn_right, action(ctx, WidgetActionReceiver.ACTION_SKIP_FWD, 0, 904));
        }
    }

    /** Width left in a row, in dp. {@link #take} reserves space only when it fits, so later items can still use it. */
    private static final class Budget {
        private float left;

        Budget(float left) {
            this.left = left;
        }

        boolean take(float dp) {
            if (dp > left) return false;
            left -= dp;
            return true;
        }
    }

    /**
     * Utility row: quick actions grouped on the left, format pill on the right (Hero and Studio also put the like
     * button after the pill; Classic shows it in the header). The pill is reserved first, then quick actions fill
     * what's left in priority order — EQ, sleep, library, then the EQ preset chip and the volume pair — each only
     * if it fits whole, so nothing is ever squeezed or clipped.
     */
    private static void bindMeta(Context ctx, RemoteViews rv, PlayerState.Snapshot s, WidgetPrefs p, Size size, int accent,
                                 int accentLight) {
        float sc = size.scale, t = size.textScale;
        float fs = ctx.getResources().getConfiguration().fontScale; // sp text also grows with the system font size
        boolean heartInRow = size.kind != WidgetPrefs.LAYOUT_CLASSIC;
        // Quick actions are MIN_TAP-wide boxes around 20dp glyphs; the row starts one side padding left of the
        // content edge so the first glyph lines up with it (see applyScale / the XML defaults).
        float glyph = 20 * sc, box = Size.tapW(glyph, 5);
        Budget budget = new Budget(size.wDp - 2 * Size.PAD + Size.tapPad(glyph, 5));
        WidgetGraphicsHelper.Spec spec = p.showFormat ? WidgetGraphicsHelper.audioSpec(s) : null;
        if (spec != null) {
            rv.setTextViewText(R.id.spec_pill, font(spec.text, p));
            rv.setInt(R.id.spec_pill, "setBackgroundResource", spec.hiRes ? R.drawable.pill_hires : R.drawable.pill_glass);
            rv.setTextColor(R.id.spec_pill, spec.hiRes ? 0xFF2A1F05 : 0xCCFFFFFF);
            // text (6.6dp per 11sp character covers monospace, the widest font) + 10dp side padding + 1dp stroke
            // each side, + at least 8dp of air between the pill and the quick actions
            budget.left -= spec.text.length() * 6.6f * t * fs + 20 * sc + 2 + 8;
        }
        rv.setViewVisibility(R.id.spec_pill, spec != null ? View.VISIBLE : View.GONE);
        rv.setViewVisibility(R.id.btn_favorite, p.showFavorite ? View.VISIBLE : View.GONE);
        if (p.showFavorite && heartInRow) budget.left -= Size.heartSpan(20 * sc, 4, Size.HEART_GAP_ROW);
        // Unliked: #CCFFFFFF outline (the drawable's own alpha survives the white filter). Liked: solid accent.
        rv.setImageViewResource(R.id.btn_favorite, s.favorite() ? R.drawable.ic_heart_filled : R.drawable.ic_heart);
        rv.setInt(R.id.btn_favorite, "setColorFilter", s.favorite() ? accent | 0xFF000000 : 0xFFFFFFFF);
        rv.setContentDescription(R.id.btn_favorite, ctx.getString(s.favorite() ? R.string.cd_unfavorite : R.string.cd_favorite));

        boolean qa = p.showQuickActions;
        boolean eq = qa && p.qaEq && budget.take(box);
        boolean sleep = qa && p.qaSleep && budget.take(box);
        boolean lib = qa && p.qaLibrary && budget.take(box);
        String preset = !eq ? null : !s.eqPresetName.isEmpty() ? s.eqPresetName
                : LibraryData.eqPresets(ctx).isEmpty() ? null : ctx.getString(R.string.eq_presets_label);
        boolean chip = preset != null && budget.take(Math.min(96, preset.length() * 6f * t * fs + 16 + 2));
        boolean vol = qa && p.qaVolume && budget.take(2 * box);
        rv.setViewVisibility(R.id.btn_eq, eq ? View.VISIBLE : View.GONE);
        rv.setViewVisibility(R.id.eq_preset, chip ? View.VISIBLE : View.GONE);
        if (chip) rv.setTextViewText(R.id.eq_preset, font(preset, p));
        rv.setViewVisibility(R.id.btn_sleep, sleep ? View.VISIBLE : View.GONE);
        boolean sleeping = s.sleepEndWall > 0;
        rv.setInt(R.id.btn_sleep, "setColorFilter", sleeping ? accentLight : 0xFFFFFFFF);
        rv.setInt(R.id.btn_sleep, "setImageAlpha", sleeping ? 0xFF : 0xCC);
        rv.setViewVisibility(R.id.btn_library, lib ? View.VISIBLE : View.GONE);
        rv.setViewVisibility(R.id.btn_vol_down, vol ? View.VISIBLE : View.GONE);
        rv.setViewVisibility(R.id.btn_vol_up, vol ? View.VISIBLE : View.GONE);
        boolean any = spec != null || (p.showFavorite && heartInRow) || eq || sleep || lib || vol;
        rv.setViewVisibility(R.id.meta_row, any && size.kind != WidgetPrefs.LAYOUT_COMPACT ? View.VISIBLE : View.GONE);
    }

    /** Middle of the times row: sleep countdown while a sleep timer runs, otherwise the output device. */
    private static void bindCenterInfo(Context ctx, RemoteViews rv, PlayerState.Snapshot s, WidgetPrefs p, int accentLight,
                                       boolean deviceFits) {
        long now = System.currentTimeMillis();
        if (s.sleepEndWall > now) {
            rv.setViewVisibility(R.id.center_info, View.VISIBLE);
            rv.setImageViewResource(R.id.center_icon, R.drawable.ic_moon);
            rv.setInt(R.id.center_icon, "setColorFilter", accentLight);
            rv.setViewVisibility(R.id.device_label, View.GONE);
            rv.setChronometerCountDown(R.id.sleep_left, true);
            rv.setChronometer(R.id.sleep_left, SystemClock.elapsedRealtime() + (s.sleepEndWall - now), "%s", true);
            rv.setTextColor(R.id.sleep_left, accentLight);
            rv.setViewVisibility(R.id.sleep_left, View.VISIBLE);
        } else if (p.showDevice && s.hasTrack && deviceFits) {
            OutputDevice out = OutputDevice.current(ctx);
            rv.setViewVisibility(R.id.center_info, View.VISIBLE);
            rv.setImageViewResource(R.id.center_icon, out.icon);
            rv.setInt(R.id.center_icon, "setColorFilter", 0x99FFFFFF);
            rv.setTextViewText(R.id.device_label, font(out.label, p));
            rv.setViewVisibility(R.id.device_label, View.VISIBLE);
            rv.setChronometer(R.id.sleep_left, SystemClock.elapsedRealtime(), "%s", false);
            rv.setViewVisibility(R.id.sleep_left, View.GONE);
        } else {
            rv.setViewVisibility(R.id.center_info, View.GONE);
        }
    }

    private static void bindUpNext(Context ctx, RemoteViews rv, PlayerState.Snapshot s, WidgetPrefs p, Size size, boolean preview) {
        boolean wantLine = p.showUpNext && size.kind != WidgetPrefs.LAYOUT_COMPACT;
        boolean wantList = p.showUpNext && size.kind == WidgetPrefs.LAYOUT_HERO && size.queueRows > 0
                && Build.VERSION.SDK_INT >= 31;
        List<LibraryData.Item> next = (wantLine || wantList)
                ? LibraryData.upNext(ctx, s, wantList ? Math.max(1, Math.min(20, size.queueRows + 6)) : 1)
                : java.util.Collections.emptyList();

        if (wantLine && !next.isEmpty() && !wantList) {
            LibraryData.Item n = next.get(0);
            String line = ctx.getString(R.string.up_next_prefix) + "  " + n.title + (n.artist.isEmpty() ? "" : " — " + n.artist);
            rv.setTextViewText(R.id.up_next, font(line, p));
            rv.setViewVisibility(R.id.up_next, View.VISIBLE);
        } else {
            rv.setViewVisibility(R.id.up_next, View.GONE);
        }

        if (size.kind != WidgetPrefs.LAYOUT_HERO) return;
        rv.setViewVisibility(R.id.queue_static, View.GONE);
        if (wantList && !next.isEmpty() && preview) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < Math.min(next.size(), size.queueRows); i++) {
                LibraryData.Item n = next.get(i);
                if (sb.length() > 0) sb.append('\n');
                sb.append(i + 1).append("   ").append(n.title).append(n.artist.isEmpty() ? "" : "  ·  " + n.artist);
            }
            rv.setTextViewText(R.id.queue_static, font(sb.toString(), p));
            rv.setTextViewTextSize(R.id.queue_static, TypedValue.COMPLEX_UNIT_SP, 13 * size.textScale);
            rv.setViewVisibility(R.id.queue_static, View.VISIBLE);
            rv.setViewVisibility(R.id.queue_header, View.VISIBLE);
            rv.setViewVisibility(R.id.queue_list, View.GONE);
            rv.setViewVisibility(R.id.hero_tail, View.VISIBLE);
        } else if (wantList && !next.isEmpty()) {
            RemoteViews.RemoteCollectionItems.Builder items = new RemoteViews.RemoteCollectionItems.Builder()
                    .setHasStableIds(true).setViewTypeCount(1);
            for (int i = 0; i < next.size(); i++) {
                LibraryData.Item n = next.get(i);
                RemoteViews row = new RemoteViews(ctx.getPackageName(), R.layout.item_queue);
                row.setTextViewText(R.id.queue_index, String.valueOf(i + 1));
                row.setTextViewText(R.id.queue_title, font(n.title, p));
                row.setTextViewText(R.id.queue_artist, font(n.artist, p));
                row.setTextViewTextSize(R.id.queue_title, TypedValue.COMPLEX_UNIT_SP, 13 * size.textScale);
                row.setTextViewTextSize(R.id.queue_artist, TypedValue.COMPLEX_UNIT_SP, 11 * size.textScale);
                row.setOnClickFillInIntent(R.id.queue_item, new Intent().putExtra(WidgetActionReceiver.EXTRA_URI, n.uri.toString()));
                items.addItem(i + 1, row);
            }
            rv.setRemoteAdapter(R.id.queue_list, items.build());
            rv.setPendingIntentTemplate(R.id.queue_list, PendingIntent.getBroadcast(ctx, 950,
                    new Intent(ctx, WidgetActionReceiver.class).setAction(WidgetActionReceiver.ACTION_PLAY_ITEM),
                    PendingIntent.FLAG_MUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
            rv.setViewVisibility(R.id.queue_header, View.VISIBLE);
            rv.setViewVisibility(R.id.queue_list, View.VISIBLE);
            rv.setViewVisibility(R.id.hero_tail, View.GONE);
        } else {
            rv.setViewVisibility(R.id.queue_header, View.GONE);
            rv.setViewVisibility(R.id.queue_list, View.GONE);
            rv.setViewVisibility(R.id.hero_tail, View.VISIBLE);
        }
    }

    /** Resizes art, controls, text and the progress bar for the chosen layout (API 31+; XML sizes below that). */
    private static void applyScale(Context ctx, RemoteViews rv, Size size, WidgetPrefs p) {
        if (Build.VERSION.SDK_INT < 31) return;
        final int sp = TypedValue.COMPLEX_UNIT_SP, dip = TypedValue.COMPLEX_UNIT_DIP;
        float s = size.scale, t = size.textScale, c = size.ctrlScale;
        float d = ctx.getResources().getDisplayMetrics().density;
        int kind = size.kind;

        float titleSp = kind == WidgetPrefs.LAYOUT_COMPACT ? 16 : kind == WidgetPrefs.LAYOUT_HERO ? 22 : kind == WidgetPrefs.LAYOUT_STUDIO ? 18 : 20;
        float artistSp = kind == WidgetPrefs.LAYOUT_HERO ? 15 : kind == WidgetPrefs.LAYOUT_CLASSIC ? 14 : 13;
        rv.setTextViewTextSize(R.id.status_label, sp, 9.5f * t);
        rv.setTextViewTextSize(R.id.title, sp, titleSp * t);
        rv.setTextViewTextSize(R.id.artist, sp, artistSp * t);
        rv.setTextViewTextSize(R.id.up_next, sp, 11.5f * t);
        rv.setTextViewTextSize(R.id.spec_pill, sp, 11 * t);
        rv.setTextViewTextSize(R.id.eq_preset, sp, 10 * t);
        float timeSp = kind == WidgetPrefs.LAYOUT_STUDIO ? 26 : 12;
        for (int id : new int[]{R.id.elapsed_live, R.id.elapsed_static, R.id.remaining_live, R.id.remaining_static}) {
            rv.setTextViewTextSize(id, sp, timeSp * t);
        }
        rv.setTextViewTextSize(R.id.device_label, sp, 11.5f * t);
        rv.setTextViewTextSize(R.id.sleep_left, sp, 11.5f * t);
        rv.setViewLayoutWidth(R.id.center_icon, 12 * t, dip);
        rv.setViewLayoutHeight(R.id.center_icon, 12 * t, dip);
        rv.setViewLayoutWidth(R.id.eq_bars, 11 * t, dip);
        rv.setViewLayoutHeight(R.id.eq_bars, 11 * t, dip);

        rv.setViewLayoutWidth(R.id.art_box, size.artDp, dip);
        rv.setViewLayoutHeight(R.id.art_box, size.artDp, dip);

        // Controls: glyphs keep 3dp of padding at least, inside tap boxes at least MIN_TAP wide (row is 56c tall)
        float row = 56 * c;
        rv.setViewLayoutHeight(R.id.controls, row, dip);
        if (kind == WidgetPrefs.LAYOUT_COMPACT) {
            iconButton(rv, R.id.btn_prev, 24 * c, 3, 0, row, d);
            iconButton(rv, R.id.btn_next, 24 * c, 3, 0, row, d);
            rv.setViewLayoutWidth(R.id.btn_play, 48 * c, dip);
            rv.setViewLayoutHeight(R.id.btn_play, 48 * c, dip);
            rv.setViewLayoutHeight(R.id.seek_area, size.waveDp, dip);
        } else {
            iconButton(rv, R.id.btn_left, 22 * c, 3, 0, row, d);
            iconButton(rv, R.id.btn_prev, 26 * c, 3, 0, row, d);
            iconButton(rv, R.id.btn_next, 26 * c, 3, 0, row, d);
            iconButton(rv, R.id.btn_right, 22 * c, 3, 0, row, d);
            rv.setViewLayoutWidth(R.id.btn_play, 56 * c, dip);
            rv.setViewLayoutHeight(R.id.btn_play, 56 * c, dip);
            if (kind != WidgetPrefs.LAYOUT_STUDIO) rv.setViewLayoutHeight(R.id.seek_area, size.waveDp, dip);
        }

        // Utility row: 20dp quick-action glyphs with 5dp padding at least, in MIN_TAP-wide boxes. The row starts one
        // side padding left of the content edge, so the first glyph (whichever is shown) lines up with it.
        float qaPad = 0;
        for (int id : new int[]{R.id.btn_eq, R.id.btn_library, R.id.btn_sleep, R.id.btn_vol_down, R.id.btn_vol_up}) {
            qaPad = iconButton(rv, id, 20 * s, 5, 20 * s + 10, 20 * s + 10, d);
        }
        rv.setViewLayoutMargin(R.id.meta_row, RemoteViews.MARGIN_START, -qaPad, dip);
        // Like: beside the title in Classic (follows the text scale there), after the format pill elsewhere. Its
        // glyph sits flush with the content edge; the box's right padding hangs into the card padding.
        boolean classic = kind == WidgetPrefs.LAYOUT_CLASSIC;
        float heartGlyph = 20 * (classic ? t : s), heartGap = classic ? Size.HEART_GAP_CLASSIC : Size.HEART_GAP_ROW;
        float heartPad = iconButton(rv, R.id.btn_favorite, heartGlyph, 4, heartGlyph + 8, heartGlyph + 8, d);
        rv.setViewLayoutMargin(R.id.btn_favorite, RemoteViews.MARGIN_START, Math.max(0, heartGap - heartPad), dip);
        rv.setViewLayoutMargin(R.id.btn_favorite, RemoteViews.MARGIN_END, -heartPad, dip);
        int padH = Math.round(10 * s * d), padV = Math.round(4 * s * d);
        rv.setViewPadding(R.id.spec_pill, padH, padV, padH, padV);
        if (kind == WidgetPrefs.LAYOUT_HERO && size.queueRows > 0) {
            rv.setViewLayoutHeight(R.id.queue_list, size.queueRows * 38f * t + 4, dip);
        }
    }

    /**
     * Sizes an icon button (API 31+): the glyph stays {@code glyph} dp, the tap box is {@link Size#tapW} wide with the
     * extra width split into equal side padding, {@code boxH} tall (0 keeps the XML height), and its round press
     * ripple fits {@code rippleH}. Returns the side padding in dp. Only called from {@link #applyScale}.
     */
    @TargetApi(31)
    private static float iconButton(RemoteViews rv, int id, float glyph, float pad, float boxH, float rippleH, float d) {
        float padH = Size.tapPad(glyph, pad);
        rv.setViewLayoutWidth(id, Size.tapW(glyph, pad), TypedValue.COMPLEX_UNIT_DIP);
        if (boxH > 0) rv.setViewLayoutHeight(id, boxH, TypedValue.COMPLEX_UNIT_DIP);
        int ph = Math.round(padH * d), pv = Math.round(pad * d);
        rv.setViewPadding(id, ph, pv, ph, pv);
        rv.setInt(id, "setBackgroundResource", rippleFor(rippleH));
        return padH;
    }

    /**
     * Circular press ripple for a button {@code hDp} tall: the largest of 24 / 32 / 40dp that the button can show
     * (a circle up to 4dp taller than the box just loses a sliver top and bottom). Never a rectangle.
     */
    private static int rippleFor(float hDp) {
        return hDp + 4 >= 40 ? R.drawable.btn_ripple_40 : hDp + 4 >= 32 ? R.drawable.btn_ripple_32 : R.drawable.btn_ripple_24;
    }

    private static PendingIntent action(Context ctx, String action, int zone, int requestCode) {
        Intent i = new Intent(ctx, WidgetActionReceiver.class).setAction(action).putExtra(WidgetActionReceiver.EXTRA_ZONE, zone);
        return PendingIntent.getBroadcast(ctx, requestCode, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    /**
     * Elapsed / remaining. While playing, Chronometers tick on their own inside the launcher, so the times stay
     * live even when this app's process is asleep. While paused, plain TextViews are shown (a stopped Chronometer
     * would drift whenever the launcher re-inflates it).
     */
    private static void applyTimes(RemoteViews rv, PlayerState.Snapshot s) {
        long pos = s.posMs;
        long dur = s.durMs;
        boolean showRemaining = dur > 0;

        if (s.playing) {
            long nowEl = SystemClock.elapsedRealtime();
            rv.setChronometer(R.id.elapsed_live, nowEl - pos, "%s", true);
            rv.setViewVisibility(R.id.elapsed_live, View.VISIBLE);
            rv.setViewVisibility(R.id.elapsed_static, View.GONE);
            if (showRemaining) {
                // Countdown Chronometers round down; +500 ms makes them round to nearest like the elapsed one,
                // so elapsed + remaining always adds up to the track length.
                rv.setChronometerCountDown(R.id.remaining_live, true);
                rv.setChronometer(R.id.remaining_live, nowEl + (dur - pos) + 500, "-%s", true);
            } else {
                rv.setChronometer(R.id.remaining_live, nowEl, "-%s", false);
            }
            rv.setViewVisibility(R.id.remaining_live, showRemaining ? View.VISIBLE : View.GONE);
            rv.setViewVisibility(R.id.remaining_static, View.GONE);
        } else {
            rv.setChronometer(R.id.elapsed_live, SystemClock.elapsedRealtime(), "%s", false);
            rv.setChronometer(R.id.remaining_live, SystemClock.elapsedRealtime(), "-%s", false);
            rv.setTextViewText(R.id.elapsed_static, DateUtils.formatElapsedTime(Math.round(pos / 1000.0)));
            rv.setTextViewText(R.id.remaining_static, "-" + DateUtils.formatElapsedTime(Math.max(0, Math.round((dur - pos) / 1000.0))));
            rv.setViewVisibility(R.id.elapsed_live, View.GONE);
            rv.setViewVisibility(R.id.elapsed_static, View.VISIBLE);
            rv.setViewVisibility(R.id.remaining_live, View.GONE);
            rv.setViewVisibility(R.id.remaining_static, showRemaining ? View.VISIBLE : View.GONE);
        }
    }
}
