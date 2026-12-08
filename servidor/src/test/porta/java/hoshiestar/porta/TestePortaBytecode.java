/*
 * Hoshiestar: servidor hibrido Forge + Bukkit para Minecraft 1.7.10, fork do Crucible.
 * Copyright (C) 2026 Projeto Hoshiestar
 *
 * Este programa e software livre: voce pode redistribui-lo e/ou modifica-lo sob os termos da
 * GNU General Public License publicada pela Free Software Foundation, versao 3 da Licenca ou
 * (a seu criterio) qualquer versao posterior. Distribuido SEM QUALQUER GARANTIA.
 * Veja <https://www.gnu.org/licenses/>.
 *
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package hoshiestar.porta;

import hoshiestar.teste.Verifica;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.MethodNode;

import java.io.File;
import java.nio.charset.Charset;
import java.nio.file.Files;

/**
 * Degrau C, passo 3, no estilo do TesteParaleloBytecode: os tres interruptores de {@link Porta} sao
 * {@code public static final boolean}, atribuidos so no inicializador estatico; as classes da porta e do leitor das listas
 * nao citam o Minecraft nem o Bukkit (so {@code ComandoPortaJogo} e {@code InjecaoJogo}, que nao entram nesta pasta). Com a segunda pasta (classes
 * do build rapido), confere tambem que o comando do jogo foi construido. {@code TestePortaBytecode <classes do teste> [<classes do build>]}.
 */
public final class TestePortaBytecode {

    static final Charset LATIN1 = Charset.forName("ISO-8859-1");

    public static void main(String[] args) throws Exception {
        Verifica v = new Verifica("TestePortaBytecode");
        try {
            File dir = new File(args[0]);
            interruptores(v, dir);
            semMinecraft(v, dir);
            if (args.length > 1 && new File(args[1], "hoshiestar/porta/Porta.class").isFile()) {
                File jogo = new File(args[1]);
                interruptores(v, jogo);
                v.sim(new File(jogo, "hoshiestar/porta/ComandoPortaJogo.class").isFile(), "(build) ComandoPortaJogo construido");
                v.sim(new File(jogo, "hoshiestar/porta/InjecaoJogo.class").isFile(), "(build) InjecaoJogo construido");
                injecao(v, jogo);
                semMinecraft(v, jogo);
            } else {
                System.out.println("  AVISO: parte do build rapido PULADA (sem a pasta de classes)");
            }
        } catch (Throwable t) {
            v.erro("excecao no teste", t);
        }
        v.fim();
    }

    static void interruptores(Verifica v, File dir) throws Exception {
        ClassNode p = new ClassNode();
        new ClassReader(Files.readAllBytes(new File(dir, "hoshiestar/porta/Porta.class").toPath())).accept(p, 0);
        for (String nome : new String[] {"LIGADO", "LEITURA_LIGADA", "GRAVACAO_LIGADA"}) {
            int achados = 0;
            for (FieldNode f : p.fields) {
                if (f.name.equals(nome)) {
                    achados++;
                    v.sim((f.access & Opcodes.ACC_STATIC) != 0 && (f.access & Opcodes.ACC_FINAL) != 0 && (f.access & Opcodes.ACC_PUBLIC) != 0
                            && f.desc.equals("Z"), "Porta." + nome + " e 'public static final boolean'");
                }
            }
            v.igual(1, achados, "um campo " + nome);
            int puts = 0;
            for (MethodNode m : p.methods) {
                for (AbstractInsnNode i : m.instructions.toArray()) {
                    if (i.getOpcode() == Opcodes.PUTSTATIC && ((FieldInsnNode) i).name.equals(nome)) {
                        puts++;
                        v.igual("<clinit>", m.name, nome + " so e atribuido no inicializador estatico");
                    }
                }
            }
            v.igual(1, puts, nome + " e atribuido uma vez");
        }
    }

    /** Passo 2: o interruptor das ferramentas e 'public static final boolean' atribuido so no <clinit>; o servidor so o consulta antes de chamar. */
    static void injecao(Verifica v, File dir) throws Exception {
        ClassNode p = new ClassNode();
        new ClassReader(Files.readAllBytes(new File(dir, "hoshiestar/porta/InjecaoPorta.class").toPath())).accept(p, 0);
        int achados = 0;
        for (FieldNode f : p.fields) {
            if (f.name.equals("TESTE")) {
                achados++;
                v.sim((f.access & Opcodes.ACC_STATIC) != 0 && (f.access & Opcodes.ACC_FINAL) != 0 && (f.access & Opcodes.ACC_PUBLIC) != 0 && f.desc.equals("Z"),
                        "InjecaoPorta.TESTE e 'public static final boolean'");
            }
        }
        v.igual(1, achados, "um campo TESTE");
        int puts = 0;
        for (MethodNode m : p.methods) {
            for (AbstractInsnNode i : m.instructions.toArray()) {
                if (i.getOpcode() == Opcodes.PUTSTATIC && ((FieldInsnNode) i).name.equals("TESTE")) {
                    puts++;
                    v.igual("<clinit>", m.name, "TESTE so e atribuido no inicializador estatico");
                }
            }
        }
        v.igual(1, puts, "TESTE e atribuido uma vez");
    }

    static void semMinecraft(Verifica v, File dir) throws Exception {
        String[] pastas = {"hoshiestar/porta", "hoshiestar/regioes"};
        int vistas = 0;
        for (String pasta : pastas) {
            File[] fs = new File(dir, pasta).listFiles();
            if (fs == null) {
                continue;
            }
            for (File f : fs) {
                if (!f.getName().endsWith(".class") || f.getName().startsWith("ComandoPortaJogo") || f.getName().startsWith("InjecaoJogo") || f.getName().startsWith("JogoPortaMc") || f.getName().startsWith("Teste")) {
                    continue;
                }
                vistas++;
                String s = new String(Files.readAllBytes(f.toPath()), LATIN1);
                v.sim(!s.contains("net/minecraft") && !s.contains("org/bukkit") && !s.contains("cpw/mods"), pasta + "/" + f.getName() + " nao cita o Minecraft nem o Bukkit");
            }
        }
        v.sim(vistas > 8, "classes conferidas: " + vistas);
    }
}
