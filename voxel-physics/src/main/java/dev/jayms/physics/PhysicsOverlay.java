package dev.jayms.physics;

import static dev.jayms.physics.PhysicsDiagnostics.Phase.*;

import dev.jayms.ui.Overlay;
import java.util.ArrayList;
import java.util.Locale;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

/** Screen-space annotations for the lab's rigid-body views. */
final class PhysicsOverlay {
    private PhysicsOverlay() {}

    static void draw(Overlay ui, Matrix4f camera, int width, int height, PhysicsScene scene,
                     PhysicsClock clock, PhysicsDiagnostics diagnostics) {
        var t = diagnostics.latest();
        int top = height - 163;
        ui.rectangle(0, top, width, 96, .025f, .08f, .12f, .96f);
        ui.text("O  1s overload     Frame " + clock.executed() + "/" + PhysicsClock.LIMIT
                + " ticks     Deferred " + clock.deferredTicks()
                + (t == null ? "     Waiting for tick" : "     CCD " + t.ccdImpacts() + "/" + PhysicsWorld.CCD_LIMIT
                + "     Unserved " + Math.round(t.ccdUnservedSeconds() * 1e6) + " us"), 18, top + 9, 1.3f);
        if (t == null) return;
        var worst = diagnostics.worst();
        ui.text(String.format(Locale.ROOT, "Tick %d    %.3f ms     Worst %d    %.3f ms     %s %.3f ms",
                t.index(), t.totalNanos() / 1e6, worst.index(), worst.totalNanos() / 1e6, worst.slowest(),
                worst.nanos().get(worst.slowest()) / 1e6), 18, top + 31, 1.3f, 1, .78f, .35f, 1);
        var n = t.nanos();
        ui.text("us    Integrate " + n.get(INTEGRATION) / 1000 + "   CCD " + n.get(CCD) / 1000
                + "   Broadphase " + n.get(BROADPHASE) / 1000 + "   Contacts " + n.get(CONTACTS) / 1000
                + "   Joints " + n.get(JOINTS) / 1000 + "   Triggers " + n.get(TRIGGERS) / 1000
                + "   Sleep " + n.get(SLEEP) / 1000, 18, top + 53, 1.18f);
        ui.text("Bodies " + t.bodyIds().size() + "   Sleeping " + t.sleeping() + "   Joints " + t.joints()
                + "   Overlaps " + t.overlaps() + "   Contact visits " + t.contactVisits() + "   Normals "
                + t.samples().size() + (t.truncated() ? " (truncated)" : ""), 18, top + 75, 1.2f);
        if (scene.scene == 3 || scene.scene == 4 || scene.activeWorld().bodies.size() != t.bodyIds().size()) return;
        int header = scene.scene == 5 || scene.lastFailure == null ? 105 : 137;
        for (var c : t.samples()) {
            var start = new Vector3f(c.x(), c.y(), c.z());
            var a = project(camera, width, height, start);
            var b = project(camera, width, height, start.fma(.85f, new Vector3f(c.nx(), c.ny(), c.nz())));
            if (a == null || b == null || Math.min(a.y, b.y) < header + 5 || Math.max(a.y, b.y) > top - 5)
                continue;
            ui.line(a.x, a.y, b.x, b.y, 3, 1, .78f, .15f, 1);
            ui.rectangle(a.x - 2, a.y - 2, 5, 5, 1, .33f, .08f, 1);
            float scale = 6 / Math.max(1, (float) Math.hypot(b.x - a.x, b.y - a.y));
            float dx = (b.x - a.x) * scale, dy = (b.y - a.y) * scale;
            for (int side = -1; side <= 1; side += 2)
                ui.line(b.x, b.y, b.x - dx + side * dy * .6f, b.y - dy - side * dx * .6f,
                        3, 1, .78f, .15f, 1);
        }
        // Dynamic and kinematic labels have priority in crowded views.
        // Leave space around the structural-failure marker as well.
        var placed = new ArrayList<Label>();
        if (scene.scene != 5 && scene.lastFailure != null) {
            var p = project(camera, width, height, scene.lastFailure.cell().center());
            if (p != null) placed.add(new Label(p.x, p.y, 24, 24));
        }
        for (int pass = 0; pass < 2; pass++) {
            for (int i = 0; i < t.bodyIds().size(); i++) {
                var body = scene.activeWorld().bodies.get(i);
                if ((body.inverseMass > 0 || body.kinematic) != (pass == 0)) continue;
                var p = project(camera, width, height, body.position);
                if (p == null || p.y < header + 10 || p.y > top - 10) continue;
                String id = Integer.toString(t.bodyIds().get(i));
                float half = ui.textWidth(id, 1.2f) / 2f + 3;
                if (p.x < half || p.x > width - half) continue;
                var label = new Label(p.x, p.y, half, 8);
                if (placed.stream().anyMatch(label::intersects)) continue;
                placed.add(label);
                ui.rectangle(p.x - half, p.y - 8, half * 2, 16, .03f, .05f, .09f, .9f);
                ui.text(id, p.x - half + 3, p.y - 5, 1.2f, .7f, 1, 1, 1);
            }
        }
    }

    private record Label(float x, float y, float halfWidth, float halfHeight) {
        boolean intersects(Label other) {
            return Math.abs(x - other.x) < halfWidth + other.halfWidth + 2
                    && Math.abs(y - other.y) < halfHeight + other.halfHeight + 2;
        }
    }

    private static Vector4f project(Matrix4f camera, int width, int height, Vector3f point) {
        var p = camera.transform(new Vector4f(point, 1));
        if (p.w <= 0 || Math.abs(p.z) > p.w || Math.abs(p.x) > p.w) return null;
        p.x = width * (.5f + .5f * p.x / p.w);
        p.y = height * (.5f - .5f * p.y / p.w);
        return p;
    }
}
