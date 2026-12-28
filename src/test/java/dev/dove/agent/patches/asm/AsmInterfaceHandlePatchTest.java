package dev.dove.agent.patches.asm;

import dev.dove.agent.transform.DoveTransformer;
import dev.dove.agent.transform.PatchRegistry;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.MethodNode;

import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Has Forge 1.8.9's own ASM (asm-all 5.0.3, the {@code asm5} test configuration) copy a class, patched and not. */
class AsmInterfaceHandlePatchTest {

    /** As Replay Mod's event callbacks: a lambda in an interface's constant. */
    interface WithLambda {
        java.util.function.IntSupplier SEVEN = () -> 7;
    }

    static final class NotAnInterface {
        static final java.util.function.IntSupplier SEVEN = () -> 7;
    }

    @Test
    void unpatchedAsm5BreaksInterfaceLambdas() throws Exception {
        byte[] copy = copy(WithLambda.class, false);

        assertFalse(lambda(copy).isInterface());
        assertThrows(IncompatibleClassChangeError.class, () -> seven(WithLambda.class, copy));
    }

    @Test
    void patchedAsm5KeepsThemWorking() throws Exception {
        byte[] copy = copy(WithLambda.class, true);

        assertTrue(lambda(copy).isInterface());
        assertEquals(7, seven(WithLambda.class, copy));
    }

    @Test
    void lambdasInClassesAreUnchanged() throws Exception {
        byte[] copy = copy(NotAnInterface.class, true);

        assertFalse(lambda(copy).isInterface());
        assertEquals(7, seven(NotAnInterface.class, copy));
    }

    /** {@code type}'s class file, read and written by ASM 5.0.3. */
    private static byte[] copy(Class<?> type, boolean patch) throws Exception {
        byte[] bytes = java8(type);
        try (Asm5Loader asm = new Asm5Loader(patch)) {
            Class<?> visitor = asm.loadClass("org.objectweb.asm.ClassVisitor");
            Object writer = asm.loadClass("org.objectweb.asm.ClassWriter").getConstructor(int.class).newInstance(0);
            Class<?> reader = asm.loadClass("org.objectweb.asm.ClassReader");
            reader.getMethod("accept", visitor, int.class).invoke(reader.getConstructor(byte[].class).newInstance((Object) bytes), writer, 0);
            return (byte[]) writer.getClass().getMethod("toByteArray").invoke(writer);
        }
    }

    /** {@code type} as a Java 8 class file: ASM 5 reads nothing newer, and copies the nest attributes without fixing them. */
    private static byte[] java8(Class<?> type) throws Exception {
        try (InputStream in = type.getResourceAsStream(type.getName().substring(type.getPackageName().length() + 1) + ".class")) {
            ClassNode node = new ClassNode();
            new ClassReader(in.readAllBytes()).accept(node, 0);
            node.version = Opcodes.V1_8;
            node.nestHostClass = null;
            node.nestMembers = null;
            ClassWriter writer = new ClassWriter(0);
            node.accept(writer);
            return writer.toByteArray();
        }
    }

    /** The handle to the class's lambda, as the class file has it. */
    private static Handle lambda(byte[] bytes) {
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        for (MethodNode method : node.methods) {
            for (AbstractInsnNode insn : method.instructions) {
                if (insn instanceof InvokeDynamicInsnNode indy) {
                    Handle handle = (Handle) indy.bsmArgs[1];
                    assertEquals(Opcodes.H_INVOKESTATIC, handle.getTag());
                    return handle;
                }
            }
        }
        throw new AssertionError("no lambda");
    }

    private static int seven(Class<?> type, byte[] bytes) throws Exception {
        Class<?> copy = new ClassLoader(type.getClassLoader()) {
            Class<?> define() {
                return defineClass(type.getName(), bytes, 0, bytes.length);
            }
        }.define();
        var field = copy.getDeclaredField("SEVEN");
        field.setAccessible(true);
        return ((java.util.function.IntSupplier) field.get(null)).getAsInt();
    }

    /** ASM 5.0.3 alone, its ClassWriter patched or as it is. */
    private static final class Asm5Loader extends URLClassLoader {
        private final boolean patch;

        Asm5Loader(boolean patch) throws Exception {
            super(new URL[]{Path.of(System.getProperty("asm5.jar")).toUri().toURL()}, ClassLoader.getPlatformClassLoader());
            this.patch = patch;
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            if (!patch || !name.equals("org.objectweb.asm.ClassWriter")) {
                return super.findClass(name);
            }
            String internal = name.replace('.', '/');
            try (InputStream in = getResourceAsStream(internal + ".class")) {
                PatchRegistry registry = new PatchRegistry();
                registry.register(new AsmInterfaceHandlePatch());
                byte[] patched = new DoveTransformer(registry).transform(this, internal, null, null, in.readAllBytes());
                assertNotNull(patched, "AsmInterfaceHandlePatch did not apply");
                return defineClass(name, patched, 0, patched.length);
            } catch (java.io.IOException e) {
                throw new ClassNotFoundException(name, e);
            }
        }
    }
}
