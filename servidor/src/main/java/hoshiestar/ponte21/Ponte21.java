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
package hoshiestar.ponte21;

import java.io.InputStream;

/**
 * Fachada em bytecode 52 do pacote Java 21 ({@code hoshiestar.j21}, bytecode 65; Degrau C, passo 4). Carrega a classe 65
 * por NOME e reflexao ({@code Class.forName}), nunca a cita no bytecode (o javac 8 recusaria e o reobf nao a le).
 * So JDK: nao cita o Minecraft nem o Bukkit, e roda na fase de coremod.
 * <ul>
 * <li>Interruptor {@code j21.ligado} do hoshiestar.yml (padrao false). Desligado: nenhuma classe {@code hoshiestar.j21.*}
 * e carregada (nem consultada) e o resultado e uma recusa com motivo.</li>
 * <li>Ligado mas a classe 65 ausente ou que nao carrega (JVM antiga, {@code UnsupportedClassVersionError}, jar sem o
 * pacote): recusa com motivo. Nunca lanca.</li>
 * <li>Quem depende de classe 65 (a porta, hoje so ela) recusa ligar enquanto {@link #motivoDeRecusa()} nao for null; o
 * motivo aparece onde as outras recusas da porta aparecem ({@code hoshie porta estado}, log do boot).</li>
 * </ul>
 * Avaliada UMA vez no boot ({@link #iniciar}), sem trava: a escrita e unica, de uma thread, antes de qualquer leitor.
 */
public final class Ponte21 {

    /** A classe de prova do pacote 65 (a primeira; os passos seguintes acrescentam as suas). */
    public static final String SONDA = "hoshiestar.j21.Sonda";
    /** Major do bytecode do Java 21. */
    public static final int MAJOR_21 = 65;

    private static volatile Resultado atual;

    private Ponte21() {
    }

    /** Ou a sonda (ok) ou o motivo da recusa. {@code major}: versao lida do arquivo .class, -1 se nao achou. */
    public static final class Resultado {
        public final Sonda21 sonda;
        public final String motivo;
        public final int major;

        Resultado(Sonda21 sonda, String motivo, int major) {
            this.sonda = sonda;
            this.motivo = motivo;
            this.major = major;
        }
    }

    /**
     * Carrega a classe 65 {@code nome} pela interface {@link Sonda21}. {@code ligado} e o valor de {@code j21.ligado}.
     * Desligado: nao toca no class loader.
     */
    public static Resultado carregar(boolean ligado, String nome, ClassLoader cl) {
        if (!ligado) {
            return new Resultado(null, "j21.ligado: false (interruptor do Java 21 desligado; nenhuma classe 65 e carregada)", -1);
        }
        int major = major(nome, cl);
        try {
            Class<?> c = Class.forName(nome, true, cl);
            if (!Sonda21.class.isAssignableFrom(c)) {
                return new Resultado(null, nome + " nao implementa " + Sonda21.class.getName(), major);
            }
            return new Resultado((Sonda21) c.newInstance(), null, major);
        } catch (Throwable t) {
            return new Resultado(null, nome + " ausente ou nao carregou: " + t, major);
        }
    }

    /** Avalia a classe de prova do pacote 65 ({@link #SONDA}) com o class loader da propria fachada. */
    public static Resultado verificar(boolean ligado) {
        return carregar(ligado, SONDA, Ponte21.class.getClassLoader());
    }

    /** Chamado uma vez, no boot (registro da porta), com {@code j21.ligado}. */
    public static void iniciar(boolean ligado) {
        atual = verificar(ligado);
    }

    /** O resultado do boot, ou null se {@link #iniciar} nao rodou. */
    public static Resultado resultado() {
        return atual;
    }

    /** null = o pacote 65 esta disponivel; senao o motivo legivel da recusa. */
    public static String motivoDeRecusa() {
        Resultado r = atual;
        return r == null ? "fachada do Java 21 nao avaliada (o registro do boot nao rodou)" : r.motivo;
    }

    /** Versao (major) do arquivo .class, lida como recurso do class loader; -1 se nao achou. */
    public static int major(String nome, ClassLoader cl) {
        if (cl == null) {
            return -1;
        }
        try {
            InputStream in = cl.getResourceAsStream(nome.replace('.', '/') + ".class");
            if (in == null) {
                return -1;
            }
            try {
                byte[] b = new byte[8];
                int n = 0;
                while (n < 8) {
                    int r = in.read(b, n, 8 - n);
                    if (r < 0) {
                        return -1;
                    }
                    n += r;
                }
                return ((b[6] & 0xff) << 8) | (b[7] & 0xff);
            } finally {
                in.close();
            }
        } catch (Throwable t) {
            return -1;
        }
    }
}
