package dev.jayms.ui;

import dev.jayms.DistantTerrainRenderer.Stats;
import dev.jayms.RenderDebug;
import dev.jayms.render.GraphicsProfile;
import dev.jayms.render.GraphicsProfile.Key;
import dev.jayms.render.GraphicsTransaction;
import java.util.List;
import static dev.jayms.render.GraphicsProfile.Key.*;
import static org.lwjgl.glfw.GLFW.*;

/** A world-only draft. Rendering samples profile() while this panel owns input. */
public final class LodHud {
    public enum Command { NONE, CANCEL, SAVE, UNHANDLED }
    private record Row(Key key, String title, String unit, String hint) {}
    private static final List<Row> ROWS = List.of(
            new Row(LOD, "Screen error", " px", "Lower pixels request finer terrain."),
            new Row(DETAIL, "Near detail", " bl", "Raise to draw more full chunks nearby."),
            new Row(HORIZON, "Horizon", " bl", "A longer view needs more tiles."),
            new Row(TERRAIN_CACHE, "Terrain cache", " MiB", "More memory can keep finer tiles ready."),
            new Row(SCENERY, "V6 scenery", "", "Sets grass, shrubs and loose stones."),
            new Row(SHADOW_DISTANCE, "Shadow reach", " bl", "Only applies when shadows are enabled."),
            new Row(RELIEF, "Adaptive relief", "", "Refine adds detail. Balanced also trims flats."),
            new Row(SPLIT_MARGIN, "Split margin", "%", "Lower adapts sooner when relief is on."),
            new Row(MAX_STEP, "Max target step", " bl", "Lower is finer. Parents cover loading tiles."),
            new Row(EXACT_RADIUS, "Exact surface", " bl", "Request one sample per block this far."),
            new Row(FULL_RADIUS, "Full geometry", " bl", "Detailed worlds only. Capped by Near detail."),
            new Row(TRANSITION, "Tile fade", " ms", "Zero switches ready tiles instantly."),
            new Row(LOOKAHEAD, "Look ahead", " bl", "Prioritize the route ahead. Zero disables."),
            new Row(SLOPE_LIGHT, "Slope lighting", "%", "Soften distant Alpine terrace lighting."),
            new Row(GROUND_TEXTURE, "Ground texture", "%", "Contrast of distant natural ground."));
    private static final int WIDTH = 348, TOP = 142, ROW = 27, FOOT = 92;
    public record Layout(float scale, int x, int y, int visible) {
        int footer() { return TOP + visible * ROW; }
    }

    private GraphicsProfile saved, draft;
    private boolean comparing, colours;
    private int selected, offset;
    private float density = 1;
    private String failure = "";

    public boolean open() { return draft != null; }
    public GraphicsProfile profile() { return comparing ? saved : draft; }
    public boolean colours() { return colours; }
    public int selected() { return selected; }
    public int offset() { return offset; }

    public void open(GraphicsProfile original) {
        saved = draft = original;
        comparing = colours = false;
        selected = offset = 0;
        failure = "";
    }

    public void close() {
        saved = draft = null;
        comparing = colours = false;
    }

    public boolean save(GraphicsTransaction<?> transaction) {
        if (comparing) {
            comparing = false;
            return false;
        }
        if (!transaction.saveTerrain(draft)) {
            failure = transaction.message();
            return false;
        }
        close();
        return true;
    }

    public void density(float value) {
        density = Float.isFinite(value) ? Math.max(1, Math.min(value, 3)) : 1;
    }

    public Layout layout(int width, int height) {
        float scale = Math.min(density, Math.min(Math.max(1,width)/(WIDTH+24f),
                Math.max(1,height)/(TOP+FOOT+ROW*4+24f)));
        int visible = Math.max(1, Math.min(ROWS.size(), ((int)(height/scale)-24-TOP-FOOT)/ROW));
        offset = Math.max(0, Math.min(ROWS.size()-visible,
                Math.max(selected-visible+1, Math.min(selected, offset))));
        return new Layout(scale, (int)(width/scale)-WIDTH-12, 12, visible);
    }

    private void change(int direction) {
        Key key = ROWS.get(selected).key;
        int index = key.values.indexOf(draft.get(key)) + direction;
        if (index >= 0 && index < key.values.size()) draft = draft.with(key, key.values.get(index));
        comparing = false;
        failure = "";
    }

    private void preset(boolean fine) {
        comparing = false;
        failure = "";
        if (fine) {
            draft = draft.with(LOD,"3").with(DETAIL,"112").with(RELIEF,"REFINE")
                    .with(MAX_STEP,"8").with(EXACT_RADIUS,"160").with(FULL_RADIUS,"64")
                    .with(SCENERY,"DENSE").with(TERRAIN_CACHE,"256");
        } else {
            for (Row row : ROWS) draft = draft.with(row.key, row.key.initial);
        }
    }

    public void scroll(double delta) {
        selected = Math.max(0, Math.min(ROWS.size()-1, selected - (int)Math.signum(delta)));
    }

    public Command key(int key, int action) {
        if (action == GLFW_RELEASE) return Command.NONE;
        switch (key) {
            case GLFW_KEY_UP -> scroll(1);
            case GLFW_KEY_DOWN -> scroll(-1);
            case GLFW_KEY_LEFT -> change(-1);
            case GLFW_KEY_RIGHT -> change(1);
            default -> { if (action == GLFW_PRESS) return shortcut(key); }
        }
        return Command.NONE;
    }

    private Command shortcut(int key) {
        switch (key) {
            case GLFW_KEY_F -> preset(true);
            case GLFW_KEY_R -> preset(false);
            case GLFW_KEY_C -> colours = !colours;
            case GLFW_KEY_TAB -> comparing = !comparing;
            case GLFW_KEY_ENTER, GLFW_KEY_KP_ENTER -> { return Command.SAVE; }
            case GLFW_KEY_ESCAPE -> { return Command.CANCEL; }
            default -> { return Command.UNHANDLED; }
        }
        return Command.NONE;
    }

    private static final int[] TOOLS = {GLFW_KEY_F, GLFW_KEY_R, GLFW_KEY_C, GLFW_KEY_TAB};

    public Command click(float px, float py, int width, int height) {
        Layout l = layout(width, height);
        int x = (int)(px/l.scale)-l.x, y = (int)(py/l.scale)-l.y;
        if (x < 12 || x >= WIDTH-8) return Command.NONE;
        if (y >= 106 && y < 132 && (x-12)%82 < 78) return shortcut(TOOLS[(x-12)/82]);
        if (y >= TOP && y < l.footer()) {
            selected = offset + (y-TOP)/ROW;
            if (x >= 199 && x < 225) change(-1);
            if (x >= 305 && x < 331) change(1);
        }
        if (y >= l.footer()+52 && y < l.footer()+82) {
            if (x < 168) return Command.CANCEL;
            if (x >= 180 && x < 336) return Command.SAVE;
        }
        return Command.NONE;
    }

    public void draw(Overlay ui, int width, int height, Stats stats, int fps) {
        Layout l = layout(width, height);
        ui.coordinateScale(l.scale);
        try {
            int x = l.x, y = l.y, bottom = y+l.footer();
            ui.rectangle(x+3,y+4,WIDTH,l.footer()+FOOT,.01f,.02f,.04f,.42f);
            ui.rectangle(x,y,WIDTH,l.footer()+FOOT,.025f,.06f,.095f,.97f);
            ui.rectangle(x,y,WIDTH,3,.25f,.87f,.76f,1);
            ui.text("Terrain LOD",x+12,y+11,2);
            accent(ui,comparing ? "SAVED" : "PREVIEW",x+262,y+14,1.35f);
            feedback(ui,x,y,stats,fps);
            button(ui,x+12,y+106,78,26,"F  Fine",false);
            button(ui,x+94,y+106,78,26,"R  Reset",false);
            button(ui,x+176,y+106,78,26,"C  Colours",colours);
            button(ui,x+258,y+106,78,26,"Tab  A/B",comparing);
            for (int i = 0; i < l.visible; i++) row(ui, x, y+TOP+i*ROW, offset+i);
            if (l.visible < ROWS.size()) {
                float unit = l.visible*ROW/(float)ROWS.size();
                ui.rectangle(x+341,y+TOP+unit*offset,3,unit*l.visible,.27f,.81f,.74f,1);
            }
            accent(ui,failure.isEmpty() ? ROWS.get(selected).hint : failure,x+12,bottom+7,1.18f);
            ui.text("Arrows edit  /  Wheel selects  /  bl = blocks",x+12,bottom+28,1.1f);
            button(ui,x+12,bottom+52,156,30,"Esc   Cancel",false);
            button(ui,x+180,bottom+52,156,30,comparing ? "Enter   Preview" : "Enter   Save",true);
        } finally {
            ui.coordinateScale(1);
        }
    }

    private void row(Overlay ui, int x, int y, int i) {
        Row row = ROWS.get(i);
        String raw = profile().get(row.key);
        String value = row.key == TRANSITION && raw.equals("0") ? "OFF" : raw+row.unit;
        if (i == selected) ui.rectangle(x+6,y,WIDTH-14,25,.065f,.25f,.30f,1);
        else if (i%2 == 0) ui.rectangle(x+6,y,WIDTH-14,25,.055f,.105f,.15f,1);
        if (!raw.equals(saved.get(row.key))) ui.rectangle(x+6,y,3,25,.25f,.87f,.76f,1);
        ui.text(row.title,x+14,y+6,1.35f);
        button(ui,x+199,y+1,26,23,"-",false);
        button(ui,x+305,y+1,26,23,"+",false);
        ui.text(value,x+265-ui.textWidth(value,1.25f)/2f,y+6,1.25f);
    }

    private static void feedback(Overlay ui, int x, int y, Stats stats, int fps) {
        ui.text((fps < 0 ? "--" : fps == 0 ? "<1" : fps)+" FPS   /   "+stats.submitted()+" tiles   /   "
                +stats.pending()+" loading",x+12,y+36,1.25f);
        String line = "Cache "+(stats.bytes()>>20)+" / "+(stats.maxBytes()>>20)
                +" MiB     "+stats.deferred()+" deferred";
        if (stats.pressure()) ui.text(line,x+12,y+53,1.15f,1,.75f,.38f,1);
        else accent(ui,line,x+12,y+53,1.15f);
        for (int i=0; i<RenderDebug.PALETTE.size(); i++) {
            var c = RenderDebug.PALETTE.get(i);
            int left = x+13+i*47;
            ui.rectangle(left,y+71,40,3,c.r(),c.g(),c.b(),1);
            ui.text((1<<i)+"x",left,y+77,1);
            ui.text(""+stats.lodDraws().get(i),left,y+89,1.12f);
        }
    }

    private static void accent(Overlay ui, String text, int x, int y, float scale) {
        ui.text(text,x,y,scale,.38f,.93f,.82f,1);
    }

    private static void button(Overlay ui, int x, int y, int w, int h, String label, boolean on) {
        if (on) ui.rectangle(x,y,w,h,.1f,.42f,.4f,1);
        else ui.rectangle(x,y,w,h,.09f,.18f,.25f,1);
        float scale = w < 40 ? 1.7f : w < 100 ? 1.13f : 1.35f;
        ui.text(label,x+(w-ui.textWidth(label,scale))/2f,y+(h-10*scale)/2f,scale);
    }
}
