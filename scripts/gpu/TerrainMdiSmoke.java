import static org.lwjgl.glfw.GLFW.glfwInit;
import static org.lwjgl.glfw.GLFW.glfwSetErrorCallback;
import static org.lwjgl.glfw.GLFW.glfwTerminate;
import static org.lwjgl.opengl.GL11.GL_NO_ERROR;
import static org.lwjgl.opengl.GL11.glGetError;

import org.joml.Matrix4f;
import org.lwjgl.glfw.GLFWErrorCallback;

import com.xamlo.core.engine.graphics.components.GpuTerrainMdiBatch;
import com.xamlo.core.engine.graphics.devices.LJWGLWindow;
import com.xamlo.core.engine.graphics.opengl.capabilities.GpuCapabilities;
import com.xamlo.core.engine.graphics.vram.VramBudget;

/**
 * Ручной GPU-smoke terrain MDI для CI.
 *
 * <p>Без {@code --context} проверяет только GL-free сборку плана. С
 * {@code --context} создаёт OpenGL 4.6 core контекст, компилирует
 * {@code terrainMdiVertex/Fragment/CullCompute}, загружает общий VBO/IBO и
 * control-буферы и выполняет compute-culling. Любая ошибка завершает процесс
 * с кодом 1, поэтому CI-gate валится, а не маскирует проблему.</p>
 */
public final class TerrainMdiSmoke {


    private TerrainMdiSmoke() {
    }

    public static void main(String[] args) {
        try {
            checkPlanOnly();
            if (args.length > 0 && "--context".equals(args[0])) {
                runContextSmoke();
            } else {
                System.out.println("[terrain-mdi-smoke] context skipped; pass --context");
            }
        } catch (Throwable throwable) {
            System.err.println("[terrain-mdi-smoke] FAILED: " + throwable.getMessage());
            throwable.printStackTrace(System.err);
            System.exit(1);
        }
    }

    private static void checkPlanOnly() {
        GpuTerrainMdiBatch batch = new GpuTerrainMdiBatch();
        batch.beginUpdate();
        GpuTerrainMdiBatch.GeometrySlice slice =
                batch.appendGeometry(quadVertices(), quadIndices());
        batch.addCommand(1L, 0f, 0f, 0f, 1f, 1f, 0f, 0, 0, 0f,
                slice, slice.firstIndex(), slice.indexCount());
        batch.plan().setCullingEnabled(false);
        batch.commit();
        require(batch.stats().commands() == 1, "plan must contain one command");
        require(batch.stats().mdiDrawCalls() == 1, "plan must produce one MDI draw");
        require(!batch.isUploaded(), "GL-free plan must not be uploaded");
        System.out.println("[terrain-mdi-smoke] GL-free plan: OK");
    }

    private static void runContextSmoke() {
        GLFWErrorCallback errorCallback = GLFWErrorCallback.createPrint(System.err);
        GLFWErrorCallback previous = glfwSetErrorCallback(errorCallback);
        boolean initialized = false;
        LJWGLWindow window = null;
        GpuTerrainMdiBatch batch = null;
        try {
            if (!glfwInit()) {
                throw new IllegalStateException("glfwInit() failed; see GLFW error above");
            }
            initialized = true;
            window = LJWGLWindow.getInstance();
            window.create(320, 240);
            GpuCapabilities capabilities = window.getGpuCapabilities();
            if (capabilities == null || !capabilities.supportsOpenGl46()) {
                throw new IllegalStateException(
                        "Expected OpenGL 4.6, got: "
                                + (capabilities == null ? "null" : capabilities.summary()));
            }
            System.out.println("[terrain-mdi-smoke] context: " + capabilities.summary());

            batch = new GpuTerrainMdiBatch(capabilities, new VramBudget(64L * 1024L * 1024L));
            batch.init();
            batch.beginUpdate();
            GpuTerrainMdiBatch.GeometrySlice slice =
                    batch.appendGeometry(quadVertices(), quadIndices());
            batch.addCommand(2L, 0f, 0f, 0f, 1f, 1f, 0f, 0, 0, 0f,
                    slice, slice.firstIndex(), slice.indexCount());
            batch.plan().setCullingEnabled(false);
            batch.commit();
            if (!batch.upload()) {
                throw new IllegalStateException("terrain MDI upload rejected by VRAM budget");
            }
            batch.dispatchCull(new Matrix4f());
            int error = glGetError();
            if (error != GL_NO_ERROR) {
                throw new IllegalStateException(
                        "glGetError() after terrain MDI upload/cull = 0x"
                                + Integer.toHexString(error));
            }
            System.out.println("[terrain-mdi-smoke] upload + compute cull: OK, bytes="
                    + batch.getEstimatedVramBytes());
        } finally {
            if (batch != null) {
                batch.release();
            }
            if (window != null) {
                window.close();
            }
            if (initialized) {
                glfwTerminate();
            }
            glfwSetErrorCallback(previous);
            errorCallback.free();
        }
    }

    private static float[] quadVertices() {
        return new float[] {
                0f, 0f, 0f, 1f, 1f, 1f, 1f, 0f, 0f,
                1f, 0f, 0f, 1f, 1f, 1f, 1f, 0f, 0f,
                1f, 1f, 0f, 1f, 1f, 1f, 1f, 0f, 0f,
                0f, 1f, 0f, 1f, 1f, 1f, 1f, 0f, 0f,
        };
    }

    private static int[] quadIndices() {
        return new int[] {0, 1, 2, 0, 2, 3};
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalStateException(message);
        }
    }
}
