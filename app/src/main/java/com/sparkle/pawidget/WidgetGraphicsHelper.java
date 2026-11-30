package com.sparkle.pawidget;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.CornerPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

import androidx.palette.graphics.Palette;

import java.util.Locale;
import java.util.Random;

/** Pure drawing helpers for the widget. No caching here (see VisualCache). */
final class WidgetGraphicsHelper {
    /** Card base color (alpha comes from the opacity setting). */
    static final int BASE_GLASS = 0xFF14181D;
    /** Deep base the lower card eases into behind the progress bar and times (glass and immersive cards). */
    private static final int BOTTOM_BASE = 0xD90E1015;
    /** Hairline drawn round the whole card when "Glass edge and sheen" is on. */
    private static final int CARD_RIM = 0x24FFFFFF;
    /**
     * Play button surface for the Glass accent when there is no art: a muted slate whose vertical gradient
     * ({@link #DISC_TOP} / {@link #DISC_BOTTOM}) runs about #8896AE to #6E7B91.
     */
    private static final int DISC_SLATE = 0xFF7B889F;
    /** The disc's vertical gradient: its base color scaled up at the top and down at the bottom. */
    private static final float DISC_TOP = 1.10f, DISC_BOTTOM = 0.90f;
    /** The raised lip: a 1dp inner highlight along the disc's top edge (CSS inset 0 1px 0 rgba(255,255,255,.28)). */
    private static final int DISC_LIP = 0x47FFFFFF;
    /** Corner radius of the playing-state squircle, as a share of the button's width. */
    private static final float SQUIRCLE_RADIUS = 0.28f;
    /** Under the button, on the card: drop shadow 0 8dp 20dp at 40% black, ambient glow 0 0 16dp at 25%. */
    private static final int DISC_SHADOW = 0x66000000, DISC_GLOW_ALPHA = 0x40;
    /**
     * Play triangle height in disc dp before its corners are rounded, and the height left visible after a 2.5dp
     * CornerPathEffect (each end pulls in by 0.3755 x radius). The pause bars use the visible height.
     */
    private static final float PLAY_H = 20.3f, PLAY_VISIBLE_H = PLAY_H - 2 * 0.3755f * 2.5f;
    /** Width (spec dp) of the soft crossfade between played and unplayed bars, centered on the exact playhead. */
    private static final float PLAYHEAD_FADE = 7f;
    private static final int DEFAULT_DOMINANT = 0xFF3B4A63;
    private static final int DEFAULT_DARK = 0xFF1A2130;
    private static final int DEFAULT_VIBRANT = 0xFF5D7FB8;

    private static Bitmap sNoise;

    private WidgetGraphicsHelper() {}

    // ================================================================ album art

    /** Corner radius for an art bitmap of {@code sizePx} in the chosen shape (rounded = 20/104 of the side). */
    static float artRadius(int shape, int sizePx) {
        switch (shape) {
            case WidgetPrefs.ART_CIRCLE:
            case WidgetPrefs.ART_VINYL: return sizePx / 2f;
            case WidgetPrefs.ART_SQUARE: return sizePx * 0.04f;
            default: return sizePx * 20f / 104f;
        }
    }

    /** Center-crops the cover into the given rounded shape, with a hairline inner rim for definition. */
    static Bitmap renderArt(Context ctx, Bitmap cover, int sizePx, float radiusPx) {
        Bitmap out = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        RectF r = new RectF(0, 0, sizePx, sizePx);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        if (cover != null && cover.getWidth() > 0 && cover.getHeight() > 0) {
            p.setShader(centerCropShader(cover, sizePx, sizePx));
        } else {
            Drawable ph = ctx.getDrawable(R.drawable.art_placeholder);
            Bitmap tmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888);
            Canvas tc = new Canvas(tmp);
            tc.drawColor(0xFF1B2230);
            if (ph != null) {
                ph.setBounds(0, 0, sizePx, sizePx);
                ph.draw(tc);
            }
            p.setShader(new BitmapShader(tmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
        }
        c.drawRoundRect(r, radiusPx, radiusPx, p);

        // Hairline rim: lighter at the top, fading out — reads as a glass edge on dark and bright covers alike.
        Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
        rim.setStyle(Paint.Style.STROKE);
        float sw = Math.max(1f, sizePx / 200f);
        rim.setStrokeWidth(sw);
        rim.setShader(new LinearGradient(0, 0, 0, sizePx, 0x40FFFFFF, 0x0AFFFFFF, Shader.TileMode.CLAMP));
        RectF ri = new RectF(sw / 2, sw / 2, sizePx - sw / 2, sizePx - sw / 2);
        c.drawRoundRect(ri, Math.max(0, radiusPx - sw / 2), Math.max(0, radiusPx - sw / 2), rim);
        return out;
    }

    /**
     * Vinyl record: dark disc with fine grooves and a couple of track gaps, a static reflection, the cover as the
     * center label, and a spindle hole. (A separate rotating sheen overlays it while playing.)
     */
    static Bitmap renderVinyl(Context ctx, Bitmap cover, int sizePx) {
        Bitmap out = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        float r = sizePx / 2f;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        p.setShader(new RadialGradient(r, r, r, new int[]{0xFF26262B, 0xFF141417, 0xFF09090B}, new float[]{0f, 0.6f, 1f},
                Shader.TileMode.CLAMP));
        c.drawCircle(r, r, r, p);
        p.setShader(null);

        // Grooves
        Paint g = new Paint(Paint.ANTI_ALIAS_FLAG);
        g.setStyle(Paint.Style.STROKE);
        g.setStrokeWidth(Math.max(0.6f, sizePx / 600f));
        float step = Math.max(2f, sizePx / 150f);
        int i = 0;
        for (float rr = r * 0.46f; rr < r * 0.97f; rr += step, i++) {
            g.setColor(i % 2 == 0 ? 0x14FFFFFF : 0x0AFFFFFF);
            c.drawCircle(r, r, rr, g);
        }
        g.setStrokeWidth(Math.max(1f, sizePx / 260f));
        g.setColor(0x33000000);
        c.drawCircle(r, r, r * 0.62f, g);
        c.drawCircle(r, r, r * 0.8f, g);

        // Static reflection: two opposite soft wedges
        Paint sheen = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        sheen.setShader(new android.graphics.SweepGradient(r, r,
                new int[]{0x00FFFFFF, 0x1FFFFFFF, 0x00FFFFFF, 0x00FFFFFF, 0x1FFFFFFF, 0x00FFFFFF, 0x00FFFFFF},
                new float[]{0.05f, 0.13f, 0.22f, 0.55f, 0.63f, 0.72f, 1f}));
        c.drawCircle(r, r, r, sheen);

        // Label = cover
        float lr = r * 0.42f;
        Paint label = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        int ls = Math.round(lr * 2);
        if (cover != null && cover.getWidth() > 0) {
            BitmapShader bs = centerCropShader(cover, ls, ls);
            Matrix m = new Matrix();
            bs.getLocalMatrix(m);
            m.postTranslate(r - lr, r - lr);
            bs.setLocalMatrix(m);
            label.setShader(bs);
        } else {
            label.setColor(0xFFC9A46A);
        }
        c.drawCircle(r, r, lr, label);
        Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(Math.max(1f, sizePx / 200f));
        ring.setColor(0x66000000);
        c.drawCircle(r, r, lr, ring);

        // Spindle hole
        Paint hole = new Paint(Paint.ANTI_ALIAS_FLAG);
        hole.setColor(0xFF0B0B0D);
        c.drawCircle(r, r, r * 0.035f, hole);
        ring.setColor(0x40FFFFFF);
        ring.setStrokeWidth(Math.max(1f, sizePx / 400f));
        c.drawCircle(r, r, r * 0.035f, ring);

        // Rim light
        Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
        rim.setStyle(Paint.Style.STROKE);
        float sw = Math.max(1f, sizePx / 220f);
        rim.setStrokeWidth(sw);
        rim.setShader(new LinearGradient(0, 0, 0, sizePx, 0x4DFFFFFF, 0x0AFFFFFF, Shader.TileMode.CLAMP));
        c.drawCircle(r, r, r - sw / 2, rim);
        return out;
    }

    /** Square, 128px center crop of the cover: source for the blurred card (small enough to keep and persist). */
    static Bitmap smallCover(Bitmap cover) {
        if (cover == null) return null;
        Bitmap out = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888);
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
        p.setShader(centerCropShader(cover, 128, 128));
        new Canvas(out).drawRect(0, 0, 128, 128, p);
        return out;
    }

    private static BitmapShader centerCropShader(Bitmap src, int w, int h) {
        BitmapShader bs = new BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        float scale = Math.max(w / (float) src.getWidth(), h / (float) src.getHeight());
        Matrix m = new Matrix();
        m.setScale(scale, scale);
        m.postTranslate((w - src.getWidth() * scale) / 2f, (h - src.getHeight() * scale) / 2f);
        bs.setLocalMatrix(m);
        return bs;
    }

    // ================================================================ ambient colors

    static final class Ambient {
        final int dominant, darkMuted, vibrant;

        Ambient(int dominant, int darkMuted, int vibrant) {
            this.dominant = dominant;
            this.darkMuted = darkMuted;
            this.vibrant = vibrant;
        }

        static final Ambient DEFAULT = new Ambient(DEFAULT_DOMINANT, DEFAULT_DARK, DEFAULT_VIBRANT);
    }

    /** Palette on a 64x64 downscale: fast and stable. */
    static Ambient extractAmbient(Bitmap cover) {
        if (cover == null) return Ambient.DEFAULT;
        try {
            Bitmap small = Bitmap.createScaledBitmap(cover, 64, 64, true);
            Palette p = Palette.from(small).maximumColorCount(16).generate();
            int dominant = p.getDominantColor(DEFAULT_DOMINANT);
            int dark = p.getDarkMutedColor(p.getDarkVibrantColor(darken(dominant, 0.5f)));
            int vibrant = p.getVibrantColor(p.getLightVibrantColor(p.getMutedColor(dominant)));
            if (small != cover) small.recycle();
            return new Ambient(dominant, dark, vibrant);
        } catch (Throwable th) {
            return Ambient.DEFAULT;
        }
    }

    // ================================================================ card background

    /** Where the art and the play button sit on the card, in background-bitmap pixels (for glows/shadows). */
    static final class CardGeometry {
        final RectF art;
        final float artRadius, playCx, playCy, playR;

        CardGeometry(RectF art, float artRadius, float playCx, float playCy, float playR) {
            this.art = art;
            this.artRadius = artRadius;
            this.playCx = playCx;
            this.playCy = playCy;
            this.playR = playR;
        }
    }

    /**
     * The card. Layers, bottom to top: base (blurred cover / glass gradient / flat dark), color mesh, deep bottom
     * base, art shadow + colored glow, play-button glow + shadow, top sheen, film grain — all masked to the rounded card and
     * composited at the opacity setting — then a crisp hairline rim at full strength. Null for "clear".
     */
    static Bitmap renderBackground(int w, int h, float radius, float density, Ambient a, Bitmap coverSmall,
                                   CardGeometry g, int accent, WidgetPrefs prefs) {
        if (prefs.background == WidgetPrefs.BG_CLEAR) return null;
        w = Math.max(1, w);
        h = Math.max(1, h);
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        RectF rect = new RectF(0, 0, w, h);
        float strength = prefs.tintStrength / 60f; // 0..1

        int outer = c.saveLayerAlpha(rect, Math.round(255 * prefs.opacity / 100f));
        c.saveLayer(rect, null);

        // --- base
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
        if (prefs.background == WidgetPrefs.BG_IMMERSIVE && coverSmall != null) {
            Bitmap blur = blurredCrop(coverSmall, w, h);
            ColorMatrix cm = new ColorMatrix();
            cm.setSaturation(1.45f);
            p.setColorFilter(new ColorMatrixColorFilter(cm));
            c.drawBitmap(blur, null, rect, p);
            p.setColorFilter(null);
            // Darken for contrast; the "album color" slider lets more of the art through.
            c.drawColor(Color.argb(Math.round(255 * (0.64f - 0.34f * strength)), 6, 8, 12));
        } else if (prefs.background == WidgetPrefs.BG_DARK) {
            c.drawColor(BASE_GLASS);
        } else {
            // Album glass (or immersive without a cover): diagonal gradient from the palette.
            float s = prefs.background == WidgetPrefs.BG_IMMERSIVE ? Math.max(0.35f, strength) : strength * 0.75f + 0.05f;
            p.setShader(new LinearGradient(0, 0, w, h,
                    new int[]{blend(BASE_GLASS, a.dominant, s), blend(BASE_GLASS, a.dominant, s * 0.36f),
                            blend(BASE_GLASS, a.darkMuted, s * 0.45f)},
                    new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
            c.drawRect(rect, p);
            p.setShader(null);
        }

        if (prefs.background != WidgetPrefs.BG_DARK) {
            // --- color mesh: vibrant light from the art's corner, a second tone from the opposite corner
            float m = prefs.background == WidgetPrefs.BG_IMMERSIVE ? 0.34f : 0.22f;
            radial(c, w * 0.18f, h * 0.16f, Math.max(w, h) * 0.75f, withAlpha(a.vibrant, Math.round(255 * m)));
            radial(c, w * 0.95f, h * 0.92f, Math.max(w, h) * 0.7f, withAlpha(a.dominant, Math.round(255 * m * 0.7f)));
            // --- deep bottom base: the lower 40% eases (smoothstep) into a near-opaque dark base by 90% of the
            // height and holds it, so the progress bar and times always sit on high contrast
            bottomBase(c, w, h, p);
        }

        if (prefs.fxGlow && g != null) {
            // --- art: colored glow + soft drop shadow (the art itself is drawn on top by the widget)
            Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
            glow.setColor(withAlpha(lighten(a.vibrant, 0.1f), 0x8C));
            glow.setMaskFilter(new BlurMaskFilter(Math.max(1f, 18 * density), BlurMaskFilter.Blur.NORMAL));
            RectF ga = new RectF(g.art);
            ga.inset(g.art.width() * 0.06f, g.art.height() * 0.06f);
            ga.offset(0, 6 * density);
            c.drawRoundRect(ga, g.artRadius, g.artRadius, glow);
            Paint shadow = new Paint(Paint.ANTI_ALIAS_FLAG);
            shadow.setColor(0x73000000);
            shadow.setMaskFilter(new BlurMaskFilter(Math.max(1f, 9 * density), BlurMaskFilter.Blur.NORMAL));
            RectF sa = new RectF(g.art);
            sa.offset(0, 4 * density);
            c.drawRoundRect(sa, g.artRadius, g.artRadius, shadow);
            // --- play button: an ambient glow in its own color under a soft drop shadow, so the disc (drawn by the
            // widget) sits raised. Kept round for both shapes: at this blur the squircle's corners make no
            // visible difference, and the card need not be redrawn on every play / pause.
            float u = g.playR / 28f; // px per dp of the 56dp disc
            Paint halo = new Paint(Paint.ANTI_ALIAS_FLAG);
            halo.setColor(withAlpha(playDiscBase(prefs, a, accent), DISC_GLOW_ALPHA));
            halo.setMaskFilter(new BlurMaskFilter(blurRadius(8 * u), BlurMaskFilter.Blur.NORMAL));
            c.drawCircle(g.playCx, g.playCy, g.playR, halo);
            Paint drop = new Paint(Paint.ANTI_ALIAS_FLAG);
            drop.setColor(DISC_SHADOW);
            drop.setMaskFilter(new BlurMaskFilter(blurRadius(10 * u), BlurMaskFilter.Blur.NORMAL));
            c.drawCircle(g.playCx, g.playCy + 8 * u, g.playR, drop);
        }

        if (prefs.fxEdge) {
            // --- top sheen
            p.setShader(new LinearGradient(0, 0, 0, h * 0.4f, 0x1FFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
            c.drawRect(rect, p);
            p.setShader(null);
        }

        if (prefs.fxGrain) {
            // --- film grain: breaks up banding and gives the glass a tactile surface
            Paint n = new Paint();
            n.setShader(new BitmapShader(noise(), Shader.TileMode.REPEAT, Shader.TileMode.REPEAT));
            c.drawRect(rect, n);
        }

        // --- mask everything to the rounded card (antialiased)
        Paint mask = new Paint(Paint.ANTI_ALIAS_FLAG);
        mask.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
        c.drawRoundRect(rect, radius, radius, mask);
        c.restoreToCount(outer);

        // --- rim light, outside the opacity layer so the edge reads the same at every opacity: a uniform 1dp
        // hairline round the whole card (whole pixels, so its straight runs land exactly on pixel rows), plus a
        // faint lift along the top where light hits
        if (prefs.fxEdge) {
            float sw = Math.max(1f, Math.round(density));
            float in = sw / 2f, rr = Math.max(0, radius - in);
            RectF ri = new RectF(in, in, w - in, h - in);
            Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
            rim.setStyle(Paint.Style.STROKE);
            rim.setStrokeWidth(sw);
            rim.setColor(CARD_RIM);
            c.drawRoundRect(ri, rr, rr, rim);
            rim.setShader(new LinearGradient(0, 0, 0, h * 0.35f, 0x1FFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
            c.drawRoundRect(ri, rr, rr, rim);
        }
        return out;
    }

    /** Smoothstep ramp from clear at 60% of the height to {@link #BOTTOM_BASE} at 90%, held to the bottom. */
    private static void bottomBase(Canvas c, int w, int h, Paint p) {
        float top = h * 0.6f;
        // Ramp occupies the first 75% of the gradient (60%..90% of h); samples of 3t^2 - 2t^3 at t = 0, 1/4 .. 1.
        float[] at = {0f, 0.1875f, 0.375f, 0.5625f, 0.75f, 1f};
        float[] ease = {0f, 0.15625f, 0.5f, 0.84375f, 1f, 1f};
        int[] colors = new int[at.length];
        for (int i = 0; i < at.length; i++) colors[i] = withAlpha(BOTTOM_BASE, Math.round(Color.alpha(BOTTOM_BASE) * ease[i]));
        p.setShader(new LinearGradient(0, top, 0, h, colors, at, Shader.TileMode.CLAMP));
        c.drawRect(0, top, w, h, p);
        p.setShader(null);
    }

    private static void radial(Canvas c, float cx, float cy, float r, int color) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        p.setShader(new RadialGradient(cx, cy, Math.max(1f, r), new int[]{color, withAlpha(color, Color.alpha(color) / 3), 0},
                new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
        c.drawCircle(cx, cy, r, p);
    }

    /** Cover cropped to the card's aspect at ~80px and box-blurred (3 passes): smooth when scaled up. */
    private static Bitmap blurredCrop(Bitmap small, int w, int h) {
        int bw = 80, bh = Math.max(8, Math.round(80f * h / w));
        Bitmap crop = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
        // Zoom in a little so the blur has no edge falloff.
        BitmapShader bs = centerCropShader(small, bw, bh);
        Matrix m = new Matrix();
        bs.getLocalMatrix(m);
        m.postScale(1.25f, 1.25f, bw / 2f, bh / 2f);
        bs.setLocalMatrix(m);
        p.setShader(bs);
        new Canvas(crop).drawRect(0, 0, bw, bh, p);
        int[] px = new int[bw * bh];
        crop.getPixels(px, 0, bw, 0, 0, bw, bh);
        for (int pass = 0; pass < 3; pass++) {
            boxBlur(px, bw, bh, 7, true);
            boxBlur(px, bw, bh, 7, false);
        }
        crop.setPixels(px, 0, bw, 0, 0, bw, bh);
        return crop;
    }

    private static void boxBlur(int[] px, int w, int h, int r, boolean horizontal) {
        int[] out = new int[px.length];
        int len = horizontal ? w : h, lines = horizontal ? h : w;
        for (int line = 0; line < lines; line++) {
            int sr = 0, sg = 0, sb = 0, n = 0;
            for (int i = -r; i <= r; i++) {
                int c = px[idx(line, Math.max(0, Math.min(len - 1, i)), w, horizontal)];
                sr += (c >> 16) & 0xFF; sg += (c >> 8) & 0xFF; sb += c & 0xFF; n++;
            }
            for (int i = 0; i < len; i++) {
                out[idx(line, i, w, horizontal)] = 0xFF000000 | ((sr / n) << 16) | ((sg / n) << 8) | (sb / n);
                int add = px[idx(line, Math.min(len - 1, i + r + 1), w, horizontal)];
                int rem = px[idx(line, Math.max(0, i - r), w, horizontal)];
                sr += ((add >> 16) & 0xFF) - ((rem >> 16) & 0xFF);
                sg += ((add >> 8) & 0xFF) - ((rem >> 8) & 0xFF);
                sb += (add & 0xFF) - (rem & 0xFF);
            }
        }
        System.arraycopy(out, 0, px, 0, px.length);
    }

    private static int idx(int line, int i, int w, boolean horizontal) {
        return horizontal ? line * w + i : i * w + line;
    }

    /** 96px tile of faint light/dark specks. */
    private static synchronized Bitmap noise() {
        if (sNoise == null) {
            int n = 96;
            int[] px = new int[n * n];
            Random r = new Random(42);
            for (int i = 0; i < px.length; i++) {
                int a = r.nextInt(18);
                px[i] = r.nextBoolean() ? Color.argb(a, 255, 255, 255) : Color.argb(a, 0, 0, 0);
            }
            sNoise = Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888);
        }
        return sNoise;
    }

    // ================================================================ play button

    /**
     * Play/pause button, shown 1:1 over the glow and drop shadow the card draws beneath it. The surface is a subtle
     * vertical gradient of {@code base} (see {@link #playDiscBase}) with a 1dp highlight along its top inner edge, a
     * raised lip. Paused it is a full circle; playing, a soft squircle (corner radius 28% of the width), and the
     * widget crossfades between the two on a spring curve. The glyph is geometry, not a scaled vector: a play triangle
     * with softly rounded corners, nudged right so it sits optically centered, or two pixel-snapped pill bars of the
     * same optical height and weight. White wherever white keeps 3:1 on the surface behind it, see {@link #glyphOn}.
     */
    static Bitmap renderPlayDisc(Context ctx, int sizePx, int base, boolean playing) {
        sizePx = Math.max(8, sizePx);
        Bitmap out = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        float r = sizePx / 2f;
        float u = sizePx / 56f; // px per design dp of the 56dp disc (scales with the controls)
        float lip = Math.max(1f, Math.round(ctx.getResources().getDisplayMetrics().density)); // 1dp, pixel-snapped

        Path shape = new Path();
        if (playing) {
            float rad = SQUIRCLE_RADIUS * sizePx;
            shape.addRoundRect(new RectF(0, 0, sizePx, sizePx), rad, rad, Path.Direction.CW);
        } else {
            shape.addCircle(r, r, r, Path.Direction.CW);
        }
        Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        fill.setShader(new LinearGradient(0, 0, 0, sizePx, discTop(base), discBottom(base), Shader.TileMode.CLAMP));
        c.drawPath(shape, fill);

        // Lip: the shape less itself moved down by 1dp leaves a crescent, 1dp at the top tapering to nothing at the
        // sides. Composited SRC_ATOP so it tints the surface without touching its antialiased outline.
        Paint atop = new Paint();
        atop.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP));
        int layer = c.saveLayer(0, 0, sizePx, sizePx, atop);
        Paint lipPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        lipPaint.setColor(DISC_LIP);
        c.drawPath(shape, lipPaint);
        Paint cut = new Paint(Paint.ANTI_ALIAS_FLAG);
        cut.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_OUT));
        c.translate(0, lip);
        c.drawPath(shape, cut);
        c.restoreToCount(layer);

        Paint glyph = new Paint(Paint.ANTI_ALIAS_FLAG);
        glyph.setColor(discGlyph(base));
        if (playing) {
            // Pause: two pills (radius = half their width) as tall as the rounded triangle's visible height and
            // carrying about the same ink. Widths and gap are whole pixels, and the pair is centered on whole pixels
            // (the gap takes the size's parity), so the straight sides render crisp instead of antialiased.
            int barW = Math.max(1, Math.round(5f * u));
            int gap = Math.max(1, Math.round(4.5f * u));
            if (((sizePx - gap) & 1) != 0) gap += gap > 4.5f * u && gap > 1 ? -1 : 1;
            int left = (sizePx - 2 * barW - gap) / 2;
            float top = r - PLAY_VISIBLE_H * u / 2f, bottom = r + PLAY_VISIBLE_H * u / 2f, rad = barW / 2f;
            c.drawRoundRect(new RectF(left, top, left + barW, bottom), rad, rad, glyph);
            c.drawRoundRect(new RectF(left + barW + gap, top, left + 2 * barW + gap, bottom), rad, rad, glyph);
        } else {
            // Play: about 25% larger than the old glyph. Corners are rounded by a 2.5dp CornerPathEffect, which
            // pulls the top and bottom in by ~0.94dp and the tip by ~1.08dp; the visible shape is then shifted
            // 1.5dp right of center (its centroid sits left of its box, so a box-centered triangle looks left).
            float h = PLAY_H * u, w = 0.86f * PLAY_H * u, round = 2.5f * u;
            float tipLoss = 0.4325f * round;
            float left = r - (w - tipLoss) / 2f + 1.5f * u;
            Path tri = new Path();
            tri.moveTo(left, r); // start mid-edge so every real corner gets rounded
            tri.lineTo(left, r - h / 2f);
            tri.lineTo(left + w, r);
            tri.lineTo(left, r + h / 2f);
            tri.close();
            glyph.setPathEffect(new CornerPathEffect(round));
            c.drawPath(tri, glyph);
        }
        return out;
    }

    // ================================================================ waveform

    /** Bars that fit: 2-unit pill bars with 2-unit gaps. {@code unit} = px per spec-dp (density x scale). */
    static int barCount(int widthPx, float unit) {
        float pitch = 4f * unit;
        return Math.max(8, (int) ((widthPx + 2f * unit) / pitch));
    }

    /**
     * Deterministic pseudo-waveform seeded by the track (title + duration): every song gets its own stable
     * silhouette with no audio decoding. Values are 0..1.
     */
    static float[] waveformHeights(String seed, int n) {
        long h = 1125899906842597L;
        for (int i = 0; i < seed.length(); i++) h = 31 * h + seed.charAt(i);
        Random rnd = new Random(h);

        double p1 = rnd.nextDouble() * Math.PI * 2, p2 = rnd.nextDouble() * Math.PI * 2, p3 = rnd.nextDouble() * Math.PI * 2;
        double f1 = 0.8 + rnd.nextDouble() * 1.2, f2 = 2.5 + rnd.nextDouble() * 2.5, f3 = 6 + rnd.nextDouble() * 5;
        float[] raw = new float[n];
        for (int i = 0; i < n; i++) {
            double x = n == 1 ? 0 : i / (double) (n - 1);
            double env = 0.52 + 0.22 * Math.sin(2 * Math.PI * f1 * x + p1)
                    + 0.12 * Math.sin(2 * Math.PI * f2 * x + p2)
                    + 0.06 * Math.sin(2 * Math.PI * f3 * x + p3);
            double v = env * (0.55 + 0.45 * rnd.nextDouble());
            double edge = Math.min(1.0, Math.min(x, 1 - x) / 0.07); // soft intro/outro
            raw[i] = (float) (v * (0.35 + 0.65 * edge));
        }
        float[] out = new float[n];
        float max = 0f;
        for (int i = 0; i < n; i++) {
            float a = raw[Math.max(0, i - 1)], b = raw[i], c = raw[Math.min(n - 1, i + 1)];
            out[i] = 0.2f * a + 0.6f * b + 0.2f * c;
            max = Math.max(max, out[i]);
        }
        for (int i = 0; i < n; i++) out[i] = Math.max(0.12f, Math.min(1f, out[i] / (max <= 0 ? 1 : max)));
        return out;
    }

    /** Pill bars resting on a thin baseline (waveform style), every bar in {@code bars}. */
    private static void drawWaveform(Canvas c, float[] heights, int w, int h, float unit, Paint bars, Paint baseline) {
        WaveGeometry g = new WaveGeometry(heights.length, w, h, unit);
        for (int i = 0; i < heights.length; i++) c.drawRoundRect(g.bar(i, heights[i]), g.barW / 2f, g.barW / 2f, bars);
        c.drawRoundRect(g.baseline(heights.length), g.baseH / 2f, g.baseH / 2f, baseline);
    }

    /** Waveform mirrored around a center line (like a DAW clip). */
    private static void drawMirror(Canvas c, float[] heights, int w, int h, float unit, Paint p) {
        int n = heights.length;
        float barW = 2f * unit, pitch = 4f * unit, x0 = (w - (n * pitch - (pitch - barW))) / 2f, cy = h / 2f, maxHalf = h / 2f - unit;
        for (int i = 0; i < n; i++) {
            float hh = Math.max(barW / 2f, heights[i] * maxHalf);
            float x = x0 + i * pitch;
            c.drawRoundRect(new RectF(x, cy - hh, x + barW, cy + hh), barW / 2f, barW / 2f, p);
        }
    }

    /** Dot-matrix columns: each bar drawn as a stack of dots. */
    private static void drawDots(Canvas c, float[] heights, int w, int h, float unit, Paint p) {
        DotGeometry g = new DotGeometry(heights.length, w, h, unit);
        for (int i = 0; i < heights.length; i++) {
            int k = Math.max(1, Math.round(heights[i] * g.rows));
            float x = g.x0 + i * g.pitch;
            for (int j = 0; j < k; j++) c.drawCircle(x, g.bottom - j * g.rowStep, g.dotR, p);
        }
    }

    /** The cached unplayed bars of a bar style (waveform, mirror, dots): soft white on transparent. */
    private static Bitmap renderBarsBase(int style, float[] heights, int w, int h, float unit) {
        Bitmap out = Bitmap.createBitmap(Math.max(1, w), Math.max(1, h), Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        if (style == WidgetPrefs.SEEK_MIRROR) {
            p.setColor(0x3DFFFFFF);
            drawMirror(c, heights, w, h, unit, p);
        } else if (style == WidgetPrefs.SEEK_DOTS) {
            p.setColor(0x40FFFFFF);
            drawDots(c, heights, w, h, unit, p);
        } else {
            p.setColor(0x3DFFFFFF);
            Paint base = new Paint(Paint.ANTI_ALIAS_FLAG);
            base.setColor(0x26FFFFFF);
            drawWaveform(c, heights, w, h, unit, p, base);
        }
        return out;
    }

    /**
     * Played state of a bar style at the exact playhead ({@code frac} of the bar run, in ~1dp steps), not at whole
     * bars: everything left of the playhead in an accent gradient that brightens toward it, everything right of it
     * as the unplayed base, crossfaded over a soft {@link #PLAYHEAD_FADE} zone centered on it. So the leading bar
     * lights up gradually instead of snapping on, and the bloom (and the waveform's baseline dot) glide with it.
     */
    private static Bitmap overlayBars(int style, Bitmap base, float[] heights, float unit, float frac, int accent, boolean glow) {
        Bitmap out = base.copy(Bitmap.Config.ARGB_8888, true);
        if (frac <= 0f) return out;
        int w = out.getWidth(), h = out.getHeight();
        Canvas c = new Canvas(out);
        float[] run = barRun(style, heights.length, w, h, unit);
        float px = run[0] + (run[1] - run[0]) * Math.min(1f, frac);
        float half = PLAYHEAD_FADE * unit / 2f;

        // Fade the unplayed base out where the played bars take over, so translucent white never muddies the accent.
        Paint erase = new Paint();
        erase.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_OUT));
        erase.setShader(playedShare(px, half));
        c.drawRect(0, 0, w, h, erase);

        if (glow) radial(c, px, run[2], 11 * unit, withAlpha(accent, 0x66));

        // Every bar in the played gradient, then keep only the played share of each pixel.
        int layer = c.saveLayer(0, 0, w, h, null);
        Paint played = playedPaint(run[0], px, accent);
        if (style == WidgetPrefs.SEEK_MIRROR) drawMirror(c, heights, w, h, unit, played);
        else if (style == WidgetPrefs.SEEK_DOTS) drawDots(c, heights, w, h, unit, played);
        else drawWaveform(c, heights, w, h, unit, played, played);
        Paint keep = new Paint();
        keep.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
        keep.setShader(playedShare(px, half));
        c.drawRect(0, 0, w, h, keep);
        c.restoreToCount(layer);

        if (style != WidgetPrefs.SEEK_MIRROR && style != WidgetPrefs.SEEK_DOTS) {
            // Soft playhead: a faint halo around a small bright core, riding the baseline.
            WaveGeometry g = new WaveGeometry(heights.length, w, h, unit);
            float cy = g.baseTop + g.baseH / 2f;
            radial(c, px, cy, 4.2f * unit, 0x59FFFFFF);
            Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
            dot.setColor(0xF2FFFFFF);
            c.drawCircle(px, cy, 1.9f * unit, dot);
        }
        return out;
    }

    /** Opaque left of the fade zone, clear right of it, linear in between: how much of each pixel shows as played. */
    private static Shader playedShare(float px, float half) {
        return new LinearGradient(px - half, 0, px + half, 0, 0xFF000000, 0x00000000, Shader.TileMode.CLAMP);
    }

    /** Left and right edge of a bar style's run of bars, and the height of its playhead bloom, in px. */
    private static float[] barRun(int style, int n, int w, int h, float unit) {
        if (style == WidgetPrefs.SEEK_DOTS) {
            DotGeometry g = new DotGeometry(n, w, h, unit);
            return new float[]{g.x0 - g.dotR, g.x0 + (n - 1) * g.pitch + g.dotR, g.bottom - g.rows * g.rowStep * 0.3f};
        }
        WaveGeometry g = new WaveGeometry(n, w, h, unit); // the mirror shares the waveform's bar grid
        float right = g.x0 + n * g.pitch - (g.pitch - g.barW);
        return new float[]{g.x0, right, style == WidgetPrefs.SEEK_MIRROR ? h / 2f : g.barsBottom - g.maxBar * 0.35f};
    }

    private static final class DotGeometry {
        final float pitch, dotR, rowStep, x0, bottom;
        final int rows;

        DotGeometry(int n, int w, int h, float unit) {
            pitch = 4f * unit;
            dotR = 1.05f * unit;
            rowStep = 3.4f * unit;
            x0 = (w - (n * pitch - (pitch - 2 * dotR))) / 2f + dotR; // center of the first column
            bottom = h - dotR - unit;
            rows = Math.max(1, (int) ((bottom - dotR) / rowStep) + 1);
        }
    }

    private static final class WaveGeometry {
        final float barW, pitch, x0, baseH, baseTop, barsBottom, maxBar, h;

        WaveGeometry(int n, int w, int h, float unit) {
            this.h = h;
            barW = 2f * unit;
            pitch = 4f * unit;
            x0 = (w - (n * pitch - (pitch - barW))) / 2f; // center the bar run
            baseH = 1.5f * unit;
            baseTop = h - baseH - 1.2f * unit; // room for the playhead dot
            barsBottom = baseTop - 1.5f * unit;
            maxBar = barsBottom - unit;
        }

        RectF bar(int i, float height) {
            float bh = Math.max(barW, height * maxBar);
            float x = x0 + i * pitch;
            return new RectF(x, barsBottom - bh, x + barW, barsBottom);
        }

        /** Baseline from the first bar to the end of bar {@code count - 1}. */
        RectF baseline(int count) {
            return new RectF(x0, baseTop, x0 + count * pitch - (pitch - barW), baseTop + baseH);
        }
    }

    /** Steps to show for this progress, rounded up so movement shows as soon as playback reaches a step. */
    static int litBars(float progress, int n) {
        if (progress <= 0f) return 0;
        return Math.min(n, (int) Math.ceil(progress * n));
    }

    // ================================================================ line progress (alternative to waveform)

    /** Steps the line can show: one per spec-dp of width. */
    static int lineSteps(int widthPx, float unit) {
        return Math.max(1, (int) (widthPx / unit));
    }

    static Bitmap renderLineBase(int w, int h, float unit) {
        Bitmap out = Bitmap.createBitmap(Math.max(1, w), Math.max(1, h), Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(0x33FFFFFF);
        float th = 3f * unit, top = (h - th) / 2f, knobR = 6f * unit;
        c.drawRoundRect(new RectF(knobR, top, w - knobR, top + th), th / 2f, th / 2f, p);
        return out;
    }

    /** Accent-gradient fill up to the playhead and a white knob with an accent halo. */
    static Bitmap overlayLine(Bitmap base, float unit, int lit, int steps, int accent, boolean glow) {
        Bitmap out = base.copy(Bitmap.Config.ARGB_8888, true);
        Canvas c = new Canvas(out);
        int w = base.getWidth(), h = base.getHeight();
        float th = 3f * unit, top = (h - th) / 2f, knobR = 6f * unit;
        float end = knobR + (w - 2 * knobR) * Math.min(1f, Math.max(0, lit) / (float) steps);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        if (end > knobR) {
            p.setShader(new LinearGradient(knobR, 0, end, 0, withAlpha(accent, 0xB3), lighten(accent, 0.4f), Shader.TileMode.CLAMP));
            c.drawRoundRect(new RectF(knobR, top, end, top + th), th / 2f, th / 2f, p);
        }
        if (glow) radial(c, end, h / 2f, knobR * 2.4f, withAlpha(accent, 0x80));
        Paint knob = new Paint(Paint.ANTI_ALIAS_FLAG);
        knob.setColor(0xFFFFFFFF);
        c.drawCircle(end, h / 2f, knobR * 0.75f, knob);
        return out;
    }

    // ================================================================ progress style dispatch

    /**
     * Discrete steps of the progress bar in this style: segments for the level meter, otherwise ~1dp of width (the
     * line, and the bar styles, whose playhead moves smoothly between bars).
     */
    static int progressSteps(int style, int w, float unit) {
        return style == WidgetPrefs.SEEK_SEGMENTS ? segmentCount(w, unit) : lineSteps(w, unit);
    }

    static Bitmap renderProgressBase(int style, float[] heights, int w, int h, float unit) {
        switch (style) {
            case WidgetPrefs.SEEK_LINE: return renderLineBase(w, h, unit);
            case WidgetPrefs.SEEK_SEGMENTS: return renderSegments(w, h, unit, 0, 0, false, null);
            default: return renderBarsBase(style, heights, w, h, unit);
        }
    }

    static Bitmap overlayProgress(int style, Bitmap base, float[] heights, float unit, int lit, int steps, int accent, boolean glow) {
        switch (style) {
            case WidgetPrefs.SEEK_LINE: return overlayLine(base, unit, lit, steps, accent, glow);
            case WidgetPrefs.SEEK_SEGMENTS: return renderSegments(base.getWidth(), base.getHeight(), unit, lit, accent, glow, base);
            default: return overlayBars(style, base, heights, unit, lit / (float) Math.max(1, steps), accent, glow);
        }
    }

    private static Paint playedPaint(float x0, float end, int accent) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        p.setShader(new LinearGradient(x0, 0, Math.max(x0 + 1, end), 0,
                new int[]{withAlpha(accent, 0xB3), accent, lighten(accent, 0.55f)}, new float[]{0f, 0.7f, 1f},
                Shader.TileMode.CLAMP));
        return p;
    }

    private static Bitmap blankOrCopy(Bitmap base, int w, int h) {
        return base != null ? base.copy(Bitmap.Config.ARGB_8888, true)
                : Bitmap.createBitmap(Math.max(1, w), Math.max(1, h), Bitmap.Config.ARGB_8888);
    }

    private static void clearTo(Canvas c, float end, int h) {
        Paint clear = new Paint();
        clear.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.CLEAR));
        c.drawRect(0, 0, end + 1, h, clear);
    }

    static int segmentCount(int w, float unit) {
        float segW = 7f * unit, gap = 2.5f * unit;
        return Math.max(6, (int) ((w + gap) / (segW + gap)));
    }

    /** Level-meter segments along one row. */
    private static Bitmap renderSegments(int w, int h, float unit, int lit, int accent, boolean glow, Bitmap base) {
        Bitmap out = blankOrCopy(base, w, h);
        Canvas c = new Canvas(out);
        float segW = 7f * unit, gap = 2.5f * unit, segH = 5f * unit;
        int n = segmentCount(w, unit);
        float x0 = (w - (n * (segW + gap) - gap)) / 2f, top = (h - segH) / 2f;
        int count;
        Paint p;
        if (base == null) {
            count = n;
            p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setColor(0x2EFFFFFF);
        } else {
            count = Math.min(lit, n);
            if (count <= 0) return out;
            float end = x0 + count * (segW + gap) - gap;
            clearTo(c, end, h);
            if (glow) radial(c, end - segW / 2, h / 2f, 12 * unit, withAlpha(accent, 0x70));
            p = playedPaint(x0, end, accent);
        }
        for (int i = 0; i < count; i++) {
            float x = x0 + i * (segW + gap);
            c.drawRoundRect(new RectF(x, top, x + segW, top + segH), segH / 2.5f, segH / 2.5f, p);
        }
        return out;
    }

    // ================================================================ audio spec pill

    static final class Spec {
        final String text;
        final boolean hiRes;

        Spec(String text, boolean hiRes) {
            this.text = text;
            this.hiRes = hiRes;
        }
    }

    /**
     * "FLAC • 44.1kHz", "MP3 • 320kbps", or for 24-bit / >48kHz lossless "HI-RES · FLAC 24/96".
     * Null when Poweramp didn't report a format.
     */
    static Spec audioSpec(PlayerState.Snapshot s) {
        if (!s.hasTrack) return null;
        String fmt = formatName(s);
        if (fmt == null) return null;
        boolean lossless = isLossless(fmt);
        int rate = s.sampleRate > 0 && s.sampleRate < 1000 ? s.sampleRate * 1000 : s.sampleRate;
        if (lossless && (rate > 48_000 || s.bitsPerSample >= 24)) {
            String detail = s.bitsPerSample > 0 ? s.bitsPerSample + "/" + khzNumber(rate) : khzNumber(rate) + "kHz";
            return new Spec("HI-RES · " + fmt + " " + detail, true);
        }
        String detail = null;
        if (lossless && rate > 0) detail = khzNumber(rate) + "kHz";
        else if (s.bitRate > 0) detail = kbps(s.bitRate);
        else if (rate > 0) detail = khzNumber(rate) + "kHz";
        return new Spec(detail != null ? fmt + " • " + detail : fmt, false);
    }

    private static String formatName(PlayerState.Snapshot s) {
        String codec = s.codec.trim().toLowerCase(Locale.ROOT);
        if (!codec.isEmpty()) {
            if (codec.contains("flac")) return "FLAC";
            if (codec.contains("alac")) return "ALAC";
            if (codec.contains("opus")) return "OPUS";
            if (codec.contains("vorbis")) return "OGG";
            if (codec.contains("aac")) return "AAC";
            if (codec.contains("mp3") || codec.contains("layer 3") || codec.contains("layer3")) return "MP3";
            if (codec.contains("dsd")) return "DSD";
            if (codec.contains("ape") || codec.contains("monkey")) return "APE";
            if (codec.contains("wavpack")) return "WV";
        }
        switch (s.fileType) {
            case 0: case 11: return "MP3";
            case 1: return "FLAC";
            case 2: case 3: case 10: return "AAC";
            case 4: case 30: return "OGG";
            case 5: return "WMA";
            case 6: return "WAV";
            case 7: return "TTA";
            case 8: return "APE";
            case 9: return "WV";
            case 14: return "MPC";
            case 15: case 16: return "AIFF";
            case 18: return "OPUS";
            case 19: case 20: return "DSD";
            case 21: return "MKA";
            case 22: return "TAK";
            default: break;
        }
        int dot = s.path.lastIndexOf('.');
        if (dot >= 0 && dot < s.path.length() - 1) {
            String ext = s.path.substring(dot + 1).toUpperCase(Locale.ROOT);
            if (ext.length() <= 5 && ext.matches("[A-Z0-9]+")) return ext;
        }
        return null;
    }

    private static boolean isLossless(String fmt) {
        switch (fmt) {
            case "FLAC": case "ALAC": case "WAV": case "APE": case "WV": case "TTA": case "TAK": case "AIFF": case "DSD":
                return true;
            default:
                return false;
        }
    }

    private static String khzNumber(int hz) {
        float k = hz / 1000f;
        return k == Math.floor(k) ? String.valueOf((int) k) : String.format(Locale.ROOT, "%.1f", k);
    }

    private static String kbps(int bitRate) {
        int k = bitRate >= 10_000 ? Math.round(bitRate / 1000f) : bitRate; // bps or kbps
        return k + "kbps";
    }

    // ================================================================ color

    /** Album accent: the vibrant swatch, lifted toward white until it reads clearly on dark glass. */
    static int albumAccent(Ambient a) {
        int c = a.vibrant | 0xFF000000;
        for (int i = 0; i < 6 && luminance(c) < 0.42f; i++) c = blend(c, 0xFFFFFFFF, 0.2f);
        return c;
    }

    /**
     * The play button's surface color, before its gradient: the accent itself, or for the Glass accent (white
     * everywhere else) the art's dominant color muted to a soft mid-tone, toned down until a white glyph keeps 3:1
     * on it. With no art, the slate {@link #DISC_SLATE}.
     */
    static int playDiscBase(WidgetPrefs prefs, Ambient a, int accent) {
        if (!prefs.glassAccent()) return accent | 0xFF000000;
        if (a == null || a == Ambient.DEFAULT) return DISC_SLATE;
        float[] hsv = new float[3];
        Color.colorToHSV(a.dominant | 0xFF000000, hsv);
        hsv[1] = Math.min(0.24f, hsv[1] * 0.6f);
        hsv[2] = 0.62f;
        int c = Color.HSVToColor(hsv);
        for (int i = 0; i < 12 && discGlyph(c) != 0xFFFFFFFF; i++) {
            hsv[2] -= 0.03f;
            c = Color.HSVToColor(hsv);
        }
        return c;
    }

    private static int discTop(int base) {
        return scaleRgb(base, DISC_TOP);
    }

    private static int discBottom(int base) {
        return scaleRgb(base, DISC_BOTTOM);
    }

    /** Glyph color for a disc of {@code base}, judged on the gradient where it is lightest behind the glyph (its top). */
    private static int discGlyph(int base) {
        float t = 0.5f - PLAY_H / 112f; // the triangle's top edge, as a share of the disc's height
        return glyphOn(blend(discTop(base), discBottom(base), t));
    }

    /**
     * Glyph color on a play button surface: white while white keeps at least 3:1 contrast (WCAG's bar for icons),
     * i.e. on dark and mid-tone surfaces such as album purples and blues and the muted Glass tones; #121417 on bright
     * ones such as white, amber, mint, sky, rose and lilac, where white would wash out. Whichever is picked holds
     * 3:1: white fails only above a luminance of 0.30, where #121417 holds over 6:1.
     */
    static int glyphOn(int surface) {
        return 1.05f / (relativeLuminance(surface) + 0.05f) >= 3f ? 0xFFFFFFFF : 0xFF121417;
    }

    /** Scales RGB by {@code f}, clamped to 0..255; opaque. */
    private static int scaleRgb(int color, float f) {
        return Color.rgb(Math.min(255, Math.round(Color.red(color) * f)), Math.min(255, Math.round(Color.green(color) * f)),
                Math.min(255, Math.round(Color.blue(color) * f)));
    }

    /** BlurMaskFilter radius for a Gaussian of {@code sigma} px (CSS blur radius = 2 sigma; Skia sigma = 0.577r + 0.5). */
    private static float blurRadius(float sigma) {
        return Math.max(1f, (sigma - 0.5f) / 0.57735f);
    }

    /** WCAG relative luminance (linear light), 0..1. */
    private static float relativeLuminance(int c) {
        return 0.2126f * linear(Color.red(c)) + 0.7152f * linear(Color.green(c)) + 0.0722f * linear(Color.blue(c));
    }

    private static float linear(int channel) {
        float v = channel / 255f;
        return v <= 0.04045f ? v / 12.92f : (float) Math.pow((v + 0.055f) / 1.055f, 2.4f);
    }

    static int lighten(int color, float f) {
        return blend(color | 0xFF000000, 0xFFFFFFFF, f);
    }

    /** Scales RGB by {@code f} (0..1). */
    static int darken(int color, float f) {
        return Color.rgb(Math.round(Color.red(color) * f), Math.round(Color.green(color) * f), Math.round(Color.blue(color) * f));
    }

    private static float luminance(int c) {
        return (0.2126f * Color.red(c) + 0.7152f * Color.green(c) + 0.0722f * Color.blue(c)) / 255f;
    }

    /** RGB mix of {@code color} into {@code base} at {@code amount}; keeps base alpha. */
    static int blend(int base, int color, float amount) {
        float inv = 1f - amount;
        return Color.argb(Color.alpha(base),
                Math.round(Color.red(base) * inv + Color.red(color) * amount),
                Math.round(Color.green(base) * inv + Color.green(color) * amount),
                Math.round(Color.blue(base) * inv + Color.blue(color) * amount));
    }

    static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | (Math.max(0, Math.min(255, alpha)) << 24);
    }
}
