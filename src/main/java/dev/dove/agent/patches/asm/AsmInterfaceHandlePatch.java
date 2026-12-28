package dev.dove.agent.patches.asm;

import dev.dove.agent.transform.Bytecode;
import dev.dove.agent.transform.ClassPatch;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

import java.util.Set;

/**
 * Forge 1.8.9's ASM 5.0 does not remember whether a method handle's owner is an interface, and
 * writes every handle but {@code H_INVOKEINTERFACE} as a plain Methodref. A lambda in an interface
 * (in a constant, a default or a static method) is a static method of that interface, so once Forge
 * has rewritten such a class its handle has the wrong kind of reference. Java 8 let that pass;
 * since Java 9 it is an {@code IncompatibleClassChangeError: Inconsistent constant pool data}, which
 * stopped Replay Mod from loading.
 *
 * <p>ClassWriter now writes a handle to a method of the interface being written as an
 * InterfaceMethodref. ASM 5.1 and later carry the flag in the handle themselves and are left alone.
 */
public final class AsmInterfaceHandlePatch implements ClassPatch {

    private static final String STRING = "Ljava/lang/String;";

    @Override
    public String name() {
        return "AsmInterfaceHandle";
    }

    @Override
    public Set<String> targets() {
        return Set.of(GameAsm.CLASS_WRITER);
    }

    @Override
    public boolean apply(ClassNode node) {
        // newHandleItem(tag, owner, name, desc); the released ASM jar has its name shortened.
        MethodNode newHandle = null;
        MethodInsnNode newMethod = null;
        for (MethodNode method : node.methods) {
            if (method.desc.equals("(I" + STRING + STRING + STRING + ")L" + GameAsm.PACKAGE + "/Item;")) {
                for (AbstractInsnNode insn : method.instructions) {
                    if (insn instanceof MethodInsnNode call && call.name.equals("newMethod")
                            && call.desc.equals("(" + STRING + STRING + STRING + "Z)I")) {
                        newHandle = method;
                        newMethod = call;
                    }
                }
            }
        }
        MethodNode visit = Bytecode.method(node, "visit", "(II" + STRING + STRING + STRING + "[" + STRING + ")V");
        FieldInsnNode access = visit == null ? null : storedFrom(visit, Opcodes.ILOAD, 2, "I");
        FieldInsnNode thisName = visit == null ? null : storedFrom(visit, Opcodes.ALOAD, 3, STRING);
        if (newHandle == null || access == null || thisName == null) {
            return false; // ASM 5.1 or later, or an unknown layout
        }

        // itf |= (access & ACC_INTERFACE) >> 9 & owner.equals(thisName): no branch, so no new stack map frame.
        InsnList own = new InsnList();
        own.add(new VarInsnNode(Opcodes.ALOAD, 0));
        own.add(new FieldInsnNode(Opcodes.GETFIELD, node.name, access.name, access.desc));
        own.add(new IntInsnNode(Opcodes.SIPUSH, Opcodes.ACC_INTERFACE));
        own.add(new InsnNode(Opcodes.IAND));
        own.add(new IntInsnNode(Opcodes.BIPUSH, Integer.numberOfTrailingZeros(Opcodes.ACC_INTERFACE)));
        own.add(new InsnNode(Opcodes.ISHR));
        own.add(new VarInsnNode(Opcodes.ALOAD, 2));
        own.add(new VarInsnNode(Opcodes.ALOAD, 0));
        own.add(new FieldInsnNode(Opcodes.GETFIELD, node.name, thisName.name, thisName.desc));
        own.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/lang/String", "equals", "(Ljava/lang/Object;)Z", false));
        own.add(new InsnNode(Opcodes.IAND));
        own.add(new InsnNode(Opcodes.IOR));
        newHandle.instructions.insertBefore(newMethod, own);
        return true;
    }

    /** The field of type {@code desc} that {@code method} sets straight from the parameter in {@code slot}. */
    private static FieldInsnNode storedFrom(MethodNode method, int load, int slot, String desc) {
        for (AbstractInsnNode insn : method.instructions) {
            if (insn instanceof FieldInsnNode field && field.getOpcode() == Opcodes.PUTFIELD && field.desc.equals(desc)
                    && field.getPrevious() instanceof VarInsnNode from && from.getOpcode() == load && from.var == slot) {
                return field;
            }
        }
        return null;
    }
}
