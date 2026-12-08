/*
 * Hoshiestar: servidor hibrido Forge + Bukkit para Minecraft 1.7.10, fork do Crucible.
 */
package hoshiestar.porta;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

import java.nio.file.Files;
import java.nio.file.Paths;

/**
 * So para o teste de mutacao a mao (passo 5): copia uma classe e muda UM metodo, de um dos jeitos que quebram os mods que casam
 * o bytecode. Args: entrada.class saida.class nomeDoMetodo [modo]. Modos: {@code astore} (padrao: {@code aconst_null; astore N}
 * novo, uma variavel local nova), {@code return} (um {@code return} novo logo no comeco), {@code try} (uma entrada nova na tabela de
 * excecoes, em volta do corpo todo), {@code semligado} (a ULTIMA leitura de {@code Porta.LIGADO} vira {@code iconst_1}: um gancho
 * sem a guarda do interruptor).
 */
public final class MutaBytecode {
    public static void main(String[] a) throws Exception {
        String modo = a.length > 3 ? a[3] : "astore";
        ClassNode cn = new ClassNode();
        new ClassReader(Files.readAllBytes(Paths.get(a[0]))).accept(cn, 0);
        int feitos = 0;
        for (MethodNode m : cn.methods) {
            if (!m.name.equals(a[2])) {
                continue;
            }
            switch (modo) {
                case "astore": {
                    InsnList l = new InsnList();
                    l.add(new InsnNode(Opcodes.ACONST_NULL));
                    l.add(new VarInsnNode(Opcodes.ASTORE, m.maxLocals));
                    m.instructions.insert(l);
                    m.maxLocals++;
                    feitos++;
                    break;
                }
                case "return": {
                    InsnList l = new InsnList();
                    org.objectweb.asm.Type r = org.objectweb.asm.Type.getReturnType(m.desc);
                    if (r.getSort() == org.objectweb.asm.Type.VOID) {
                        l.add(new InsnNode(Opcodes.RETURN));
                    } else if (r.getSort() == org.objectweb.asm.Type.OBJECT || r.getSort() == org.objectweb.asm.Type.ARRAY) {
                        l.add(new InsnNode(Opcodes.ACONST_NULL));
                        l.add(new InsnNode(Opcodes.ARETURN));
                    } else {
                        l.add(new InsnNode(Opcodes.ICONST_0));
                        l.add(new InsnNode(Opcodes.IRETURN));
                    }
                    m.instructions.insert(l);
                    feitos++;
                    break;
                }
                case "try": {
                    org.objectweb.asm.tree.LabelNode ini = new org.objectweb.asm.tree.LabelNode();
                    org.objectweb.asm.tree.LabelNode fim = new org.objectweb.asm.tree.LabelNode();
                    m.instructions.insert(ini);
                    m.instructions.insertBefore(m.instructions.getLast(), fim);
                    m.tryCatchBlocks.add(new org.objectweb.asm.tree.TryCatchBlockNode(ini, fim, fim, "java/lang/RuntimeException"));
                    feitos++;
                    break;
                }
                case "semligado": {
                    org.objectweb.asm.tree.AbstractInsnNode alvo = null;
                    for (org.objectweb.asm.tree.AbstractInsnNode i : m.instructions) {
                        if (i instanceof org.objectweb.asm.tree.FieldInsnNode && i.getOpcode() == Opcodes.GETSTATIC
                                && ((org.objectweb.asm.tree.FieldInsnNode) i).name.equals("LIGADO")) {
                            alvo = i;
                        }
                    }
                    if (alvo != null) {
                        m.instructions.set(alvo, new InsnNode(Opcodes.ICONST_1));
                        feitos++;
                    }
                    break;
                }
                default:
                    throw new IllegalArgumentException("modo desconhecido: " + modo);
            }
        }
        if (feitos == 0) {
            throw new IllegalStateException("metodo nao achado (ou sem o que mudar): " + a[2] + " " + modo);
        }
        ClassWriter cw = new ClassWriter(0);
        cn.accept(cw);
        Files.write(Paths.get(a[1]), cw.toByteArray());
    }
}
