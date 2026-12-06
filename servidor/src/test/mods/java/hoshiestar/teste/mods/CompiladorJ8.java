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

/**
 * Chama o javac do JDK 8 como processo a parte (os testes de mutacao rodam na JVM do JDK 21, mas o jar e compilado pelo
 * javac 8, entao o "controle" so tem sentido se as fontes sem mutacao forem compiladas pelo mesmo compilador).
 * O caminho do javac vem da propriedade -Dhoshie.javac8=&lt;JDK 8&gt;/bin/javac (o .bash passa). Sem ela, ou se o
 * compilador nao for o 1.8, devolve null (o teste de mutacao FALHA, nao pula).
 */
public final class CompiladorJ8 {
    private CompiladorJ8() {
    }

    /** O caminho do javac 8, ou null se faltar a propriedade, o arquivo nao existir ou nao for o javac 1.8. */
    public static String achar() throws Exception {
        String p = System.getProperty("hoshie.javac8");
        if (p == null || p.isEmpty() || !new File(p).canExecute()) {
            return null;
        }
        ByteArrayOutputStream v = new ByteArrayOutputStream();
        int rc = rodar(p, v, "-version");
        return rc == 0 && v.toString("UTF-8").contains("javac 1.8.") ? p : null;
    }

    /** Roda o javac com os argumentos; a saida (padrao e erro juntas) vai para {@code saida}; devolve o codigo de saida. */
    public static int rodar(String javac, ByteArrayOutputStream saida, String... args) throws Exception {
        List<String> cmd = new ArrayList<String>();
        cmd.add(javac);
        for (String a : args) {
            cmd.add(a);
        }
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        Process p = pb.start();
        p.getOutputStream().close();
        InputStream in = p.getInputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            saida.write(buf, 0, n);
        }
        in.close();
        return p.waitFor();
    }
}
