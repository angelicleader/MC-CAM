package io.github.angelicleader.mccam;

import java.util.*;
import static io.github.angelicleader.mccam.Scene.*;

/** CPU voxel traversal in camera space. The editor never reads the live level. */
final class Viewport {
    static final int W = 288, H = 162;
    private static final double FOCAL = 128.0;
    private static final int FAR = 100;
    private final Scene scene;
    private final int[] palette;
    private final float[] depth = new float[W * H];
    // Resolve overlays once per section, instead of allocating a key for every voxel on every ray.
    private final Map<Cell, byte[]> edits = new HashMap<>();
    private byte[] overlay;
    private final Deque<Edit> history = new ArrayDeque<>();
    private record Edit(Cell cell, Integer previous) {}
    final Set<String> hidden = new HashSet<>();
    final int[] pixels = new int[W * H];
    double x, y, z, yaw, pitch;
    boolean follow = true, fog;
    int time, weather;
    private double sy, cy, sp, cp, light;
    private int sky, hitX, hitY, hitZ, side, step;
    private double distance;
    private int cacheX = Integer.MIN_VALUE, cacheY, cacheZ;
    private byte[] cached;

    Viewport(Scene scene, int[] palette) {
        this.scene = scene;
        this.palette = palette;
        fog = scene.fog;
        time = scene.time;
        weather = scene.weather;
        follow(scene.actors(0).getFirst());
    }

    private void follow(Actor p) {
        x = p.x(); y = p.y(); z = p.z();
        yaw = p.yaw(); pitch = p.pitch();
    }

    void move(double forward, double right, double up, double turn, double tilt) {
        if (forward == 0 && right == 0 && up == 0 && turn == 0 && tilt == 0) return;
        follow = false;
        yaw += turn;
        pitch = Math.clamp(pitch + tilt, -89, 89);
        double a = Math.toRadians(yaw);
        x -= forward * Math.sin(a) + right * Math.cos(a);
        z += forward * Math.cos(a) - right * Math.sin(a);
        y += up;
    }

    void render(int ms) {
        scene.seek(ms);
        cacheX = Integer.MIN_VALUE;
        List<Actor> actors = scene.actors(ms);
        if (follow) follow(actors.getFirst());
        sy = Math.sin(Math.toRadians(yaw)); cy = Math.cos(Math.toRadians(yaw));
        sp = Math.sin(Math.toRadians(pitch)); cp = Math.cos(Math.toRadians(pitch));
        sky = switch (time) {
            case 2 -> 0xffffa26e;
            case 3 -> 0xff172441;
            default -> weather == 2 ? 0xff9caab8 : 0xff92ccf8;
        };
        light = (time == 3 ? .47 : time == 2 ? .82 : 1) * (weather == 2 ? .76 : 1);
        for (int j = 0, i = 0; j < H; j++) for (int k = 0; k < W; k++, i++) {
            int id = ray(k, j);
            depth[i] = (float) distance;
            if (id == 0) {
                pixels[i] = shade(sky, .8 + .25 * j / H);
            } else {
                double shade = side == 1 ? (step < 0 ? 1 : .55) : side == 0 ? .82 : .69;
                if (((hitX ^ hitY ^ hitZ) & 1) != 0) shade *= .955;
                int color = shade(palette[id], light * shade);
                pixels[i] = fog ? mix(color, sky, Math.min(1, distance / 80)) : color;
            }
        }
        for (int i = follow ? 1 : 0; i < actors.size(); i++) {
            Actor a = actors.get(i);
            if (!hidden.contains(a.name())) avatar(a, i == 0);
        }
        if (weather == 2) {
            for (int i = 1; i < 145; i++) {
                int col = i * 827 % W, row = (ms / 5 + i * 521) % (H - 5);
                for (int k = 0; k < 5; k++) {
                    int pos = (row + k) * W + col;
                    pixels[pos] = mix(pixels[pos], 0xffb8d7fc, .4);
                }
            }
        }
    }

    private void avatar(Actor a, boolean own) {
        double dx = a.x() - x, dy = a.y() - y - .72, dz = a.z() - z;
        double forward = dz * cy - dx * sy;
        double d = forward * cp - dy * sp;
        if (d < .4 || d > FAR) return;
        double scale = FOCAL / d;
        double u = W / 2.0 - (dx * cy + dz * sy) * scale;
        double v = H / 2.0 - (dy * cp + forward * sp) * scale;
        int shirt = own ? 0xff36f5c3 : 0xfff89e4a;
        for (int j = Math.max(0, (int) (v - .95 * scale)); j <= Math.min(H - 1, v + .9 * scale); j++) {
            double h = (j - v) / scale;
            double w = (h < -.42 ? .26 : h > .18 ? .25 : .42) * scale;
            for (int i = Math.max(0, (int) (u - w)); i <= Math.min(W - 1, u + w); i++) {
                int pos = j * W + i;
                if (d > depth[pos]) continue;
                depth[pos] = (float) d;
                int color = h < -.8 ? 0xff593f37 : h < -.42 ? 0xfff3bf98 : h > .18 ? 0xff354873 : shirt;
                pixels[pos] = shade(color, i < u ? .85 : 1);
            }
        }
    }

    private static int shade(int rgb, double f) {
        return 0xff000000 | (int) (((rgb >> 16) & 255) * f) << 16
                | (int) (((rgb >> 8) & 255) * f) << 8 | (int) ((rgb & 255) * f);
    }
    private static int mix(int a, int b, double f) {
        return 0xff000000 | ((shade(a, 1 - f) & 0xffffff) + (shade(b, f) & 0xffffff));
    }

    private int block(int bx, int by, int bz) {
        if (cacheX != bx >> 4 || cacheY != by >> 4 || cacheZ != bz >> 4) {
            cacheX = bx >> 4; cacheY = by >> 4; cacheZ = bz >> 4;
            cached = scene.sectionAt(cacheX, cacheY, cacheZ);
            overlay = edits.isEmpty() ? null : edits.get(new Cell(cacheX, cacheY, cacheZ));
        }
        int index = (bx & 15) | ((bz & 15) << 4) | ((by & 15) << 8);
        if (overlay != null && overlay[index] != 0) return overlay[index] - 1;
        return cached == null ? 0 : cached[index] & 63;
    }

    private int ray(int u, int v) {
        double right = (u + .5 - W / 2.) / FOCAL, up = (H / 2. - v - .5) / FOCAL;
        double horiz = cp + up * sp;
        double dx = -sy * horiz - right * cy, dy = -sp + up * cp, dz = cy * horiz - right * sy;
        int bx = (int) Math.floor(x), by = (int) Math.floor(y), bz = (int) Math.floor(z);
        int sx = dx > 0 ? 1 : -1, syStep = dy > 0 ? 1 : -1, sz = dz > 0 ? 1 : -1;
        double ax = 1 / Math.max(1e-10, Math.abs(dx)), ay = 1 / Math.max(1e-10, Math.abs(dy));
        double az = 1 / Math.max(1e-10, Math.abs(dz));
        double tx = ax * (sx > 0 ? bx + 1 - x : x - bx);
        double ty = ay * (syStep > 0 ? by + 1 - y : y - by);
        double tz = az * (sz > 0 ? bz + 1 - z : z - bz);
        while (true) {
            if (tx < ty && tx < tz) {
                bx += sx; distance = tx; tx += ax; side = 0; step = sx;
            } else if (ty < tz) {
                by += syStep; distance = ty; ty += ay; side = 1; step = syStep;
            } else {
                bz += sz; distance = tz; tz += az; side = 2; step = sz;
            }
            if (distance > FAR) return 0;
            int id = block(bx, by, bz);
            if (id != 0) {
                hitX = bx; hitY = by; hitZ = bz;
                return id;
            }
        }
    }

    boolean edit(int u, int v, int paint) {
        if (ray(u, v) == 0) return false;
        if (paint != 0) {
            if (side == 0) hitX -= step;
            if (side == 1) hitY -= step;
            if (side == 2) hitZ -= step;
        }
        Cell key = new Cell(hitX, hitY, hitZ);
        history.push(new Edit(key, change(key, paint + 1)));
        return true;
    }

    void undo() {
        if (history.isEmpty()) return;
        Edit edit = history.pop();
        change(edit.cell, edit.previous);
    }

    private int change(Cell p, int value) {
        Cell section = new Cell(p.x() >> 4, p.y() >> 4, p.z() >> 4);
        byte[] layer = edits.computeIfAbsent(section, ignored -> new byte[4096]);
        int index = (p.x() & 15) | ((p.z() & 15) << 4) | ((p.y() & 15) << 8);
        int previous = layer[index];
        layer[index] = (byte) value;
        cacheX = Integer.MIN_VALUE;
        return previous;
    }
}
