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
package hoshiestar.teste.mods;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Chama um javac como processo a parte, com PRAZO. Dois usos:
 * <ul>
 * <li>o javac do JDK 8 ({@link #achar()}, propriedade -Dhoshie.javac8=&lt;JDK 8&gt;/bin/javac): os testes de mutacao rodam na
 * JVM do JDK 21, mas o jar e compilado pelo javac 8, entao o "controle" so tem sentido se as fontes sem mutacao forem
 * compiladas pelo mesmo compilador;</li>
 * <li>o javac do JDK 21 ({@link #achar21()}, propriedade -Dhoshie.javac21=&lt;JDK 21&gt;/bin/javac), para o pacote
 * {@code hoshiestar.j21} (bytecode 65; Degrau C, passo 4).</li>
 * </ul>
 * Sem a propriedade, ou se o compilador nao for da versao pedida, devolve null (o teste de mutacao FALHA, nao pula).
 * <p>
 * Prazo (pendencia 30): um javac travado nao prende mais o teste. A saida e lida em outra thread (daemon) enquanto a
 * principal espera ate o prazo; vencido o prazo o processo e morto ({@code destroyForcibly}) e o codigo de saida e
 * {@link #SAIDA_PRAZO}, com uma linha no fim da saida. Java 8 so (este arquivo e compilado pelo javac 8).
 */
public final class CompiladorJ8 {
    /** Codigo de saida devolvido quando o prazo venceu e o processo foi morto (nenhum javac devolve este valor). */
    public static final int SAIDA_PRAZO = -9999;
    /** Prazo padrao, em segundos, de {@link #rodar(String, ByteArrayOutputStream, String...)}. */
    public static final long PRAZO_PADRAO_S = 300;
    private static final long PRAZO_VERSAO_S = 60;

    private CompiladorJ8() {
    }

    /** O caminho do javac 8, ou null se faltar a propriedade, o arquivo nao existir ou nao for o javac 1.8. */
    public static String achar() throws Exception {
        return achar("hoshie.javac8", "javac 1.8.");
    }

    /** O caminho do javac 21, ou null se faltar a propriedade hoshie.javac21, o arquivo nao existir ou nao for o javac 21. */
    public static String achar21() throws Exception {
        return achar("hoshie.javac21", "javac 21.");
    }

    private static String achar(String propriedade, String prefixoDaVersao) throws Exception {
        String p = System.getProperty(propriedade);
        if (p == null || p.isEmpty() || !new File(p).canExecute()) {
            return null;
        }
        ByteArrayOutputStream v = new ByteArrayOutputStream();
        int rc = rodarComPrazo(p, v, PRAZO_VERSAO_S, "-version");
        return rc == 0 && v.toString("UTF-8").contains(prefixoDaVersao) ? p : null;
    }

    /** Roda o javac com os argumentos e o prazo padrao; a saida (padrao e erro juntas) vai para {@code saida}; devolve o codigo de saida. */
    public static int rodar(String javac, ByteArrayOutputStream saida, String... args) throws Exception {
        return rodarComPrazo(javac, saida, PRAZO_PADRAO_S, args);
    }

    /**
     * Como {@link #rodar}, com prazo em segundos. Prazo vencido: mata o processo, escreve uma linha em {@code saida} e devolve
     * {@link #SAIDA_PRAZO}. Qualquer comando serve (os testes usam um "javac" falso que dorme).
     */
    public static int rodarComPrazo(String javac, final ByteArrayOutputStream saida, long prazoS, String... args) throws Exception {
        List<String> cmd = new ArrayList<String>();
        cmd.add(javac);
        for (String a : args) {
            cmd.add(a);
        }
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        final Process p = pb.start();
        p.getOutputStream().close();
        Thread leitor = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    InputStream in = p.getInputStream();
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        synchronized (saida) {
                            saida.write(buf, 0, n);
                        }
                    }
                    in.close();
                } catch (java.io.IOException e) {
                    // pipe fechado ao matar o processo: fim da leitura
                }
            }
        }, "compilador-leitor");
        leitor.setDaemon(true);
        leitor.start();
        boolean acabou = p.waitFor(prazoS, TimeUnit.SECONDS);
        if (!acabou) {
            p.destroyForcibly();
            p.waitFor(10, TimeUnit.SECONDS);
            leitor.join(5000);
            String msg = "\n[CompiladorJ8] prazo de " + prazoS + " s vencido: processo morto (" + javac + ")\n";
            synchronized (saida) {
                saida.write(msg.getBytes("UTF-8"));
            }
            return SAIDA_PRAZO;
        }
        leitor.join(30000);
        return p.exitValue();
    }
}
