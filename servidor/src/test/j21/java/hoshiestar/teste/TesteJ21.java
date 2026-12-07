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
package hoshiestar.teste;

import hoshiestar.teste.mods.CompiladorJ8;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * Testes do pacote Java 21 (Degrau C, passo 4), sobre o server.jar FINAL (as classes saem do jar, nao de recompilacao).
 * Compilado e rodado pelo javac/java 21 (src/test/j21/teste-j21.bash).
 * <pre>
 * TesteJ21 &lt;server.jar&gt; &lt;pasta de trabalho&gt; &lt;pasta src/main/java21&gt;   (-Dhoshie.javac21=&lt;javac 21&gt;)
 * </pre>
 * O que prova: (1) contagem de classes por versao de bytecode; (2) toda classe hoshiestar/ fora de hoshiestar/j21/ esta em
 * 52, e a regra FALHA com um jar sintetico que tenha uma 65 fora do pacote; (3) hoshiestar/j21/Sonda existe e esta em 65;
 * (4) a fachada Ponte21 acha a Sonda com o interruptor ligado e recusa com motivo desligado (sem carregar nenhuma classe nem
 * recurso j21); recusa com motivo para classe ausente e para versao que a JVM nao aceita; (5) a Sonda usa API do 21: compila
 * com --release 21 e nao com --release 17; (6) CompiladorJ8 com prazo e a variante 21.
 */
public final class TesteJ21 {
    static int falhas;

    static void conferir(boolean ok, String o) {
        System.out.println("[j21] " + (ok ? "ok    " : "FALHOU") + " " + o);
        if (!ok) {
            falhas++;
        }
    }

    static int major(byte[] b) {
        return ((b[6] & 0xff) << 8) | (b[7] & 0xff);
    }

    static byte[] ler(ZipFile z, ZipEntry e) throws Exception {
        try (InputStream in = z.getInputStream(e)) {
            return in.readAllBytes();
        }
    }

    /** Contagem de classes por versao de bytecode (todas as classes do jar). */
    static Map<Integer, Integer> contagem(File jar) throws Exception {
        Map<Integer, Integer> c = new TreeMap<>();
        try (ZipFile z = new ZipFile(jar)) {
            for (ZipEntry e : Collections.list(z.entries())) {
                if (e.getName().endsWith(".class")) {
                    c.merge(major(ler(z, e)), 1, Integer::sum);
                }
            }
        }
        return c;
    }

    /** A regra: toda classe hoshiestar/* fora de hoshiestar/j21/ tem de estar em bytecode 52. Devolve as violacoes. */
    static List<String> violacoes(File jar) throws Exception {
        List<String> v = new ArrayList<>();
        try (ZipFile z = new ZipFile(jar)) {
            for (ZipEntry e : Collections.list(z.entries())) {
                String n = e.getName();
                if (n.startsWith("hoshiestar/") && n.endsWith(".class") && !n.startsWith("hoshiestar/j21/")) {
                    int m = major(ler(z, e));
                    if (m != 52) {
                        v.add(n + " major " + m);
                    }
                }
            }
        }
        return v;
    }

    static File jarSintetico(File arq, Map<String, byte[]> entradas) throws Exception {
        try (ZipOutputStream o = new ZipOutputStream(new FileOutputStream(arq))) {
            for (Map.Entry<String, byte[]> e : entradas.entrySet()) {
                o.putNextEntry(new ZipEntry(e.getKey()));
                o.write(e.getValue());
                o.closeEntry();
            }
        }
        return arq;
    }

    static void gravar(File base, String nome, byte[] dados) throws Exception {
        File f = new File(base, nome);
        f.getParentFile().mkdirs();
        Files.write(f.toPath(), dados);
    }

    /** Class loader que anota cada classe e cada recurso pedido (o pai e so o da plataforma: tudo do jar vem daqui). */
    static final class Gravador extends URLClassLoader {
        final List<String> pedidos = Collections.synchronizedList(new ArrayList<String>());

        Gravador(File dir) throws Exception {
            super(new URL[] {dir.toURI().toURL()}, ClassLoader.getPlatformClassLoader());
        }

        @Override
        protected Class<?> loadClass(String nome, boolean resolver) throws ClassNotFoundException {
            pedidos.add(nome);
            return super.loadClass(nome, resolver);
        }

        @Override
        public URL getResource(String nome) {
            pedidos.add("recurso:" + nome);
            return super.getResource(nome);
        }

        @Override
        public InputStream getResourceAsStream(String nome) {
            pedidos.add("recurso:" + nome);
            return super.getResourceAsStream(nome);
        }

        boolean tocouJ21() {
            synchronized (pedidos) {
                for (String p : pedidos) {
                    if (p.startsWith("hoshiestar.j21") || p.startsWith("recurso:hoshiestar/j21")) {
                        return true;
                    }
                }
            }
            return false;
        }
    }

    /** O resultado da fachada, lido por reflexao (a fachada vem do class loader de teste, nao do classpath). */
    static final class Res {
        final Object sonda;
        final String motivo;
        final int major;

        Res(Object r) throws Exception {
            sonda = r.getClass().getField("sonda").get(r);
            motivo = (String) r.getClass().getField("motivo").get(r);
            major = r.getClass().getField("major").getInt(r);
        }
    }

    static Res carregar(Gravador cl, boolean ligado, String nome) throws Exception {
        Class<?> p = Class.forName("hoshiestar.ponte21.Ponte21", true, cl);
        Method m = p.getMethod("carregar", boolean.class, String.class, ClassLoader.class);
        return new Res(m.invoke(null, ligado, nome, cl));
    }

    public static void main(String[] a) throws Exception {
        File jar = new File(a[0]);
        File work = new File(a[1]);
        File fontes21 = new File(a[2]);
        conferir(jar.isFile(), "server.jar existe: " + jar);
        if (!jar.isFile()) {
            System.out.println("[j21] java.version=" + System.getProperty("java.version") + " falhas=" + falhas);
            System.exit(1);
        }

        // 1. contagem por versao
        Map<Integer, Integer> cont = contagem(jar);
        System.out.println("[j21] MEDIDA classes por versao de bytecode no jar: " + cont);
        conferir(cont.getOrDefault(52, 0) > 0, "o jar tem classes em bytecode 52");

        // 2. regra: fora de hoshiestar/j21/, tudo hoshiestar/* e 52
        List<String> v = violacoes(jar);
        conferir(v.isEmpty(), "toda classe hoshiestar/* fora de hoshiestar/j21/ esta em 52 (violacoes: " + v + ")");

        // 3. a Sonda no jar
        byte[] sonda;
        List<String> j21 = new ArrayList<>();
        Map<String, byte[]> ponte = new TreeMap<>();
        try (ZipFile z = new ZipFile(jar)) {
            ZipEntry es = z.getEntry("hoshiestar/j21/Sonda.class");
            conferir(es != null, "hoshiestar/j21/Sonda.class esta no jar");
            if (es == null) {
                System.out.println("[j21] java.version=" + System.getProperty("java.version") + " falhas=" + falhas);
                System.exit(1);
            }
            sonda = ler(z, es);
            for (ZipEntry e : Collections.list(z.entries())) {
                String n = e.getName();
                if (n.startsWith("hoshiestar/j21/") && n.endsWith(".class")) {
                    j21.add(n);
                    conferir(major(ler(z, e)) == 65, n + " esta em bytecode 65 (lido: " + major(ler(z, e)) + ")");
                }
                if (n.startsWith("hoshiestar/ponte21/") && n.endsWith(".class")) {
                    ponte.put(n, ler(z, e));
                }
            }
        }
        conferir(cont.getOrDefault(65, 0) == j21.size() && !j21.isEmpty(),
                "as classes 65 do jar sao so as de hoshiestar/j21/ (" + j21.size() + " de " + cont.getOrDefault(65, 0) + ")");
        conferir(ponte.containsKey("hoshiestar/ponte21/Ponte21.class") && ponte.containsKey("hoshiestar/ponte21/Sonda21.class"),
                "a fachada hoshiestar/ponte21 (Ponte21, Sonda21) esta no jar, em 52");
        for (Map.Entry<String, byte[]> e : ponte.entrySet()) {
            conferir(major(e.getValue()) == 52, e.getKey() + " em 52");
        }

        // 2b. a regra FALHA com classe 65 fora do pacote (jar sintetico) e passa com a 65 dentro do pacote
        File sint = new File(work, "sintetico");
        sint.mkdirs();
        Map<String, byte[]> ruim = new TreeMap<>();
        ruim.put("hoshiestar/Falso.class", sonda); // 65 fora de hoshiestar/j21/
        conferir(!violacoes(jarSintetico(new File(sint, "ruim.jar"), ruim)).isEmpty(), "a regra FALHA para classe 65 em hoshiestar/Falso.class (jar sintetico)");
        Map<String, byte[]> ruim2 = new TreeMap<>();
        ruim2.put("hoshiestar/ponte21/Falso.class", sonda);
        conferir(!violacoes(jarSintetico(new File(sint, "ruim2.jar"), ruim2)).isEmpty(), "a regra FALHA para classe 65 em hoshiestar/ponte21/ (jar sintetico)");
        Map<String, byte[]> bom = new TreeMap<>();
        bom.put("hoshiestar/j21/Sonda.class", sonda);
        bom.put("hoshiestar/ponte21/Sonda21.class", ponte.get("hoshiestar/ponte21/Sonda21.class"));
        bom.put("io/outro/Qualquer.class", sonda); // fora de hoshiestar/: a regra nao e sobre ele
        conferir(violacoes(jarSintetico(new File(sint, "bom.jar"), bom)).isEmpty(), "a regra passa com a 65 dentro de hoshiestar/j21/ (jar sintetico)");

        // 4. a fachada, com as classes extraidas do jar
        File ex = new File(work, "extraido");
        for (Map.Entry<String, byte[]> e : ponte.entrySet()) {
            gravar(ex, e.getKey(), e.getValue());
        }
        gravar(ex, "hoshiestar/j21/Sonda.class", sonda);

        Gravador off = new Gravador(ex);
        Res r = carregar(off, false, "hoshiestar.j21.Sonda");
        conferir(r.sonda == null && r.motivo != null && r.motivo.contains("desligado") && r.motivo.contains("j21.ligado"),
                "interruptor desligado = recusa com motivo: " + r.motivo);
        conferir(!off.tocouJ21(), "desligado: nenhuma classe nem recurso hoshiestar.j21 foi pedido ao class loader (pedidos: " + off.pedidos + ")");

        Gravador on = new Gravador(ex);
        Res ok = carregar(on, true, "hoshiestar.j21.Sonda");
        conferir(ok.sonda != null && ok.motivo == null, "interruptor ligado: a fachada acha a Sonda (motivo: " + ok.motivo + ")");
        conferir(ok.major == 65, "major lido do arquivo pela fachada = 65 (lido: " + ok.major + ")");
        if (ok.sonda != null) {
            conferir(ok.sonda.getClass().getClassLoader() == on, "a Sonda veio do class loader do jar, nao do classpath do teste");
            Object[] x = (Object[]) ok.sonda.getClass().getMethod("executar", Object.class).invoke(ok.sonda, new Object[] {null});
            conferir(x.length == 3 && ((Integer) x[0]) == Runtime.version().feature() && ((Integer) x[1]) == 3 && "j21j21".equals(x[2]),
                    "a Sonda roda com API do 21 (feature=" + x[0] + ", reversed().getFirst()=" + x[1] + ", repeat=" + x[2] + ")");
        }

        Res aus = carregar(new Gravador(ex), true, "hoshiestar.j21.Inexistente");
        conferir(aus.sonda == null && aus.motivo != null && aus.motivo.contains("ClassNotFoundException"), "classe 65 ausente = recusa com motivo: " + aus.motivo);

        File semPacote = new File(work, "sem-pacote");
        for (Map.Entry<String, byte[]> e : ponte.entrySet()) {
            gravar(semPacote, e.getKey(), e.getValue());
        }
        Res sp = carregar(new Gravador(semPacote), true, "hoshiestar.j21.Sonda");
        conferir(sp.sonda == null && sp.motivo != null && sp.motivo.contains("ClassNotFoundException"), "jar sem o pacote j21 = recusa com motivo: " + sp.motivo);

        File versao99 = new File(work, "versao99");
        for (Map.Entry<String, byte[]> e : ponte.entrySet()) {
            gravar(versao99, e.getKey(), e.getValue());
        }
        byte[] b99 = sonda.clone();
        b99[6] = 0;
        b99[7] = 99;
        gravar(versao99, "hoshiestar/j21/Sonda.class", b99);
        Res v99 = carregar(new Gravador(versao99), true, "hoshiestar.j21.Sonda");
        conferir(v99.sonda == null && v99.motivo != null && v99.motivo.contains("UnsupportedClassVersionError"),
                "classe que a JVM nao aceita (major 99) = recusa com motivo: " + v99.motivo);

        // estado do boot: iniciar() / motivoDeRecusa()
        Gravador est = new Gravador(ex);
        Class<?> pc = Class.forName("hoshiestar.ponte21.Ponte21", true, est);
        Method motivo = pc.getMethod("motivoDeRecusa");
        Method iniciar = pc.getMethod("iniciar", boolean.class);
        conferir(motivo.invoke(null) != null, "antes de iniciar(): motivoDeRecusa() diz que nao foi avaliada: " + motivo.invoke(null));
        iniciar.invoke(null, false);
        conferir(String.valueOf(motivo.invoke(null)).contains("desligado"), "iniciar(false): motivoDeRecusa() = " + motivo.invoke(null));
        iniciar.invoke(null, true);
        conferir(motivo.invoke(null) == null, "iniciar(true) com o pacote no class loader: motivoDeRecusa() = null (porta pode ligar)");
        Gravador est2 = new Gravador(semPacote);
        Class<?> pc2 = Class.forName("hoshiestar.ponte21.Ponte21", true, est2);
        pc2.getMethod("iniciar", boolean.class).invoke(null, true);
        conferir(pc2.getMethod("motivoDeRecusa").invoke(null) != null, "iniciar(true) sem o pacote: motivoDeRecusa() = " + pc2.getMethod("motivoDeRecusa").invoke(null));

        // 5. API do 21: o mesmo fonte compila com --release 21 e NAO com --release 17; a variante 21 do CompiladorJ8
        String javac21 = CompiladorJ8.achar21();
        conferir(javac21 != null, "CompiladorJ8.achar21() acha o javac 21 (-Dhoshie.javac21=" + System.getProperty("hoshie.javac21") + ")");
        if (javac21 != null) {
            File fonte = new File(fontes21, "hoshiestar/j21/Sonda.java");
            ByteArrayOutputStream s21 = new ByteArrayOutputStream();
            int rc21 = CompiladorJ8.rodar(javac21, s21, "--release", "21", "-proc:none", "-encoding", "UTF-8", "-cp", new File(ex, "").getPath(),
                    "-d", new File(work, "c21").getPath(), fonte.getPath());
            conferir(rc21 == 0, "Sonda compila com --release 21 (saida: " + s21.toString("UTF-8").trim() + ")");
            ByteArrayOutputStream s17 = new ByteArrayOutputStream();
            int rc17 = CompiladorJ8.rodar(javac21, s17, "--release", "17", "-proc:none", "-encoding", "UTF-8", "-cp", new File(ex, "").getPath(),
                    "-d", new File(work, "c17").getPath(), fonte.getPath());
            conferir(rc17 != 0 && s17.toString("UTF-8").contains("reversed"), "Sonda NAO compila com --release 17: usa API do 21 (rc=" + rc17 + ")");
        }
        String propAntes = System.getProperty("hoshie.javac8");
        System.setProperty("hoshie.javac8", String.valueOf(javac21));
        conferir(javac21 == null || CompiladorJ8.achar() == null, "CompiladorJ8.achar() recusa um javac que nao e o 1.8");
        if (propAntes == null) {
            System.clearProperty("hoshie.javac8");
        } else {
            System.setProperty("hoshie.javac8", propAntes);
        }

        // 6. prazo (pendencia 30): um "javac" falso que dorme
        File dorme = new File(work, "javac-falso-dorme");
        Files.write(dorme.toPath(), "#!/usr/bin/env bash\necho comecou\nsleep 120\n".getBytes(StandardCharsets.UTF_8));
        dorme.setExecutable(true);
        ByteArrayOutputStream sd = new ByteArrayOutputStream();
        long t0 = System.nanoTime();
        int rcd = CompiladorJ8.rodarComPrazo(dorme.getPath(), sd, 2, "-x");
        long seg = (System.nanoTime() - t0) / 1_000_000_000L;
        conferir(rcd == CompiladorJ8.SAIDA_PRAZO && seg < 30 && sd.toString("UTF-8").contains("prazo de 2 s vencido") && sd.toString("UTF-8").contains("comecou"),
                "javac falso que dorme 120 s: prazo de 2 s vence, processo morto, saida parcial guardada (rc=" + rcd + ", " + seg + " s)");
        File rapido = new File(work, "javac-falso-rapido");
        Files.write(rapido.toPath(), "#!/usr/bin/env bash\necho \"args=$*\"\nexit 3\n".getBytes(StandardCharsets.UTF_8));
        rapido.setExecutable(true);
        ByteArrayOutputStream sr = new ByteArrayOutputStream();
        int rcr = CompiladorJ8.rodar(rapido.getPath(), sr, "a", "b");
        conferir(rcr == 3 && sr.toString("UTF-8").contains("args=a b"), "sem estourar o prazo, devolve o codigo de saida e a saida do processo (rc=" + rcr + ")");

        System.out.println("[j21] java.version=" + System.getProperty("java.version") + " falhas=" + falhas);
        System.exit(falhas == 0 ? 0 : 1);
    }
}
