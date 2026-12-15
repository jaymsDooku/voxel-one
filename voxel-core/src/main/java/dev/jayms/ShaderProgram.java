package dev.jayms;

import static org.lwjgl.opengl.GL20.*;
import static org.lwjgl.opengl.GL30.GL_INTERLEAVED_ATTRIBS;
import static org.lwjgl.opengl.GL30.glTransformFeedbackVaryings;

import org.joml.Matrix4f;
import org.lwjgl.system.MemoryStack;

import java.io.IOException;
import java.nio.FloatBuffer;

public final class ShaderProgram implements AutoCloseable {

    private final int programId;
    private final java.util.Map<String, Integer> locations = new java.util.HashMap<>();

    private int location(String name) {
        return locations.computeIfAbsent(name, n -> glGetUniformLocation(programId, n));
    }

    public ShaderProgram(String vertexPath, String fragmentPath) {
        this(readFile(vertexPath), readFile(fragmentPath), null);
    }

    public static ShaderProgram brickTraversal() {
        return variant("shaders/fullscreen.vert", "shaders/voxel.frag", "BRICK_TRAVERSAL");
    }

    public static ShaderProgram opaqueDetail() {
        return variant("shaders/voxel.vert", "shaders/voxel.frag", "OPAQUE_DETAIL");
    }

    public static ShaderProgram sky(boolean skipEmptyClouds) {
        return skipEmptyClouds
                ? variant("shaders/fullscreen.vert", "shaders/sky.frag", "SKIP_EMPTY_CLOUDS")
                : new ShaderProgram("shaders/fullscreen.vert", "shaders/sky.frag");
    }

    private static ShaderProgram variant(String vertex, String fragmentPath, String define) {
        String fragment = readFile(fragmentPath);
        int start = fragment.indexOf('\n') + 1;
        return new ShaderProgram(readFile(vertex),
                fragment.substring(0,start) + "#define " + define + " 1\n" + fragment.substring(start), null);
    }

    public static ShaderProgram compute(String path) {
        return new ShaderProgram(readFile(path));
    }

    private ShaderProgram(String computeSource) {
        int shader = compileShader(org.lwjgl.opengl.GL43.GL_COMPUTE_SHADER, computeSource);
        int program = glCreateProgram();
        try {
            glAttachShader(program, shader);
            glLinkProgram(program);
            if (glGetProgrami(program, GL_LINK_STATUS) == GL_FALSE)
                throw new IllegalStateException("Compute link failed: " + glGetProgramInfoLog(program));
            glDetachShader(program, shader);
            programId = program;
        } catch (RuntimeException failure) {
            glDeleteProgram(program);
            throw failure;
        } finally {
            glDeleteShader(shader);
        }
    }

    /** Capture vertex outputs in buffer order without a fragment stage. */
    public static ShaderProgram transformFeedback(String vertexPath, String... outputs) {
        if (outputs.length == 0) throw new IllegalArgumentException("Missing feedback outputs");
        return new ShaderProgram(readFile(vertexPath), null, outputs);
    }

    private ShaderProgram(String vertexSource, String fragmentSource, String[] outputs) {
        int vertex = compileShader(GL_VERTEX_SHADER, vertexSource);
        int fragment = 0;
        int program = 0;
        try {
            if (fragmentSource != null)
                fragment = compileShader(GL_FRAGMENT_SHADER, fragmentSource);
            program = glCreateProgram();
            glAttachShader(program, vertex);
            if (fragment != 0) glAttachShader(program, fragment);
            if (outputs != null)
                glTransformFeedbackVaryings(program, outputs, GL_INTERLEAVED_ATTRIBS);
            glLinkProgram(program);
            if (glGetProgrami(program, GL_LINK_STATUS) == GL_FALSE)
                throw new IllegalStateException(
                        "Shader link failed:\n" + glGetProgramInfoLog(program));

            glDetachShader(program, vertex);
            if (fragment != 0) glDetachShader(program, fragment);
            programId = program;
        } catch (RuntimeException failure) {
            if (program != 0) glDeleteProgram(program);
            throw failure;
        } finally {
            glDeleteShader(vertex);
            if (fragment != 0) glDeleteShader(fragment);
        }
    }

    private int compileShader(int type, String source) {
        int shader = glCreateShader(type);

        glShaderSource(shader, source);
        glCompileShader(shader);

        if (glGetShaderi(shader, GL_COMPILE_STATUS) == GL_FALSE) {
            String log = glGetShaderInfoLog(shader);
            glDeleteShader(shader);

            throw new IllegalStateException("Shader compilation failed:\n" + log);
        }

        return shader;
    }

    public void bind() {
        glUseProgram(programId);
    }

    public void setMatrix4(String name, Matrix4f matrix) {
        int location = location(name);

        try (MemoryStack stack = MemoryStack.stackPush()) {
            FloatBuffer buffer = stack.mallocFloat(16);
            matrix.get(buffer);

            glUniformMatrix4fv(location, false, buffer);
        }
    }

    public void setInt(String name, int value) {
        glUniform1i(location(name), value);
    }

    public void setMatrix3(String name, org.joml.Matrix3f matrix) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            glUniformMatrix3fv(location(name), false, matrix.get(stack.mallocFloat(9)));
        }
    }

    public void setFloat(String name, float value) {
        glUniform1f(location(name), value);
    }

    public void setInts(String name, int[] values) {
        glUniform1iv(location(name), values);
    }

    public void setVector3(String name, float x, float y, float z) {
        int location = location(name);

        glUniform3f(location, x, y, z);
    }

    private static String readFile(String filename) {
        try {
            String resource = filename.replace("src/main/resources/", "");
            try (var input = ShaderProgram.class.getClassLoader().getResourceAsStream(resource)) {
                if (input == null) throw new IOException("Missing resource " + resource);
                String source =
                        new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
                // Shared atmosphere contract; includes are classpath resources, never external
                // files.
                var pattern =
                        java.util.regex.Pattern.compile(
                                "(?m)^#include \"(shaders/[a-zA-Z0-9_.-]+)\"$");
                var matcher = pattern.matcher(source);
                StringBuilder expanded = new StringBuilder();
                while (matcher.find()) {
                    String included = matcher.group(1);
                    if (included.equals(resource))
                        throw new IOException("Recursive shader include");
                    try (var common =
                            ShaderProgram.class.getClassLoader().getResourceAsStream(included)) {
                        if (common == null) throw new IOException("Missing include " + included);
                        String text =
                                new String(
                                        common.readAllBytes(),
                                        java.nio.charset.StandardCharsets.UTF_8);
                        if (text.contains("#include"))
                            throw new IOException("Nested shader include");
                        matcher.appendReplacement(
                                expanded, java.util.regex.Matcher.quoteReplacement(text));
                    }
                }
                matcher.appendTail(expanded);
                if (resource.equals("shaders/voxel.frag")) {
                    int start = expanded.indexOf("\n") + 1;
                    if (Boolean.parseBoolean(System.getProperty("voxel.axisMaterial", "true")))
                        expanded.insert(start, "#define AXIS_MATERIAL 1\n");
                    if (Boolean.parseBoolean(System.getProperty("voxel.skipZeroLight", "true")))
                        expanded.insert(start, "#define SKIP_ZERO_LIGHT 1\n");
                    if (Boolean.parseBoolean(System.getProperty("voxel.coarseLight", "true")))
                        expanded.insert(start, "#define COARSE_LIGHT 1\n");
                    if (Boolean.getBoolean("voxel.shadowSign"))
                        expanded.insert(start, "#define SHADOW_SIGN 1\n");
                }
                return expanded.toString();
            }
        } catch (IOException exception) {
            throw new IllegalStateException("Could not read shader: " + filename, exception);
        }
    }

    @Override
    public void close() {
        glDeleteProgram(programId);
    }
}
