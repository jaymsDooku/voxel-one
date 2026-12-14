package dev.jayms.render;

import static org.lwjgl.opengl.GL33.*;

/** One elapsed query may run alongside timestamp markers for individual passes. */
interface FrameQueries extends GpuTimestampRing.Queries {
    void beginElapsed(int query);

    void endElapsed();

    FrameQueries OPEN_GL =
            new FrameQueries() {
                public int create() {
                    return glGenQueries();
                }

                public void beginElapsed(int query) {
                    glBeginQuery(GL_TIME_ELAPSED, query);
                }

                public void endElapsed() {
                    glEndQuery(GL_TIME_ELAPSED);
                }

                public void stamp(int query) {
                    glQueryCounter(query, GL_TIMESTAMP);
                }

                public boolean available(int query) {
                    return glGetQueryObjecti(query, GL_QUERY_RESULT_AVAILABLE) != 0;
                }

                public long result(int query) {
                    return glGetQueryObjectui64(query, GL_QUERY_RESULT);
                }

                public void delete(int query) {
                    glDeleteQueries(query);
                }
            };
}
