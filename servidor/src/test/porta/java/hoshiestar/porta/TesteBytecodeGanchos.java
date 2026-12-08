/*
 * Hoshiestar: servidor hibrido Forge + Bukkit para Minecraft 1.7.10, fork do Crucible.
 */
package hoshiestar.porta;

import hoshiestar.teste.Verifica;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Degrau C, passo 5: confere, com javap, a FORMA do bytecode dos ganchos da porta (o que os mods casam, regra R14).
 *
 * Args: {@code <pasta de classes do build rapido (nomes MCP)> [<jar final>]}. As classes do Minecraft (CPS, AnvilChunkLoader) sao
 * binpatch no jar final (so existem sobre o vanilla ofuscado), por isso saem da pasta do build; CIP, CW, VCHM e as nossas saem
 * do jar quando ele e dado. Nao procura nome sintetico de Mixin nem SHA da classe final: confere so a forma.
 * Saida diferente de 0 = alguma forma mudou (e os mods que casam a forma quebrariam).
 */
public final class TesteBytecodeGanchos {
    private static final String JAVAP = System.getProperty("java.home") + File.separator + "bin" + File.separator + "javap";
    private static final Pattern CABECA = Pattern.compile("^  (?!#)[^ ].*\\(.*\\).*;$");
    private static final Pattern INSTR = Pattern.compile("^\\s+(\\d+): (\\S+)(.*)$");
    private static final Pattern TAB = Pattern.compile("^\\s+(\\d+)\\s+(\\d+)\\s+(\\d+)\\s+(.+)$");

    /** Um metodo: assinatura legivel, instrucoes, entradas da tabela de excecoes, locals. */
    static final class Metodo {
        String cabeca;
        final List<String[]> instr = new ArrayList<String[]>();
        final List<String> tabela = new ArrayList<String>();
        int locals = -1;

        int contar(String op) {
            int n = 0;
            for (String[] i : instr) {
                if (i[0].equals(op)) {
                    n++;
                }
            }
            return n;
        }

        int chamadas(String trecho) {
            int n = 0;
            for (String[] i : instr) {
                if (i[1].contains(trecho)) {
                    n++;
                }
            }
            return n;
        }
    }

    static Map<String, Metodo> javap(String cp, String classe) throws Exception {
        Process p = new ProcessBuilder(JAVAP, "-c", "-p", "-v", "-cp", cp, classe).redirectErrorStream(true).start();
        List<String> linhas = new ArrayList<String>();
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            for (String l; (l = r.readLine()) != null; ) {
                linhas.add(l);
            }
        }
        if (p.waitFor() != 0) {
            throw new IllegalStateException("javap falhou em " + classe + ": " + linhas);
        }
        Map<String, Metodo> out = new LinkedHashMap<String, Metodo>();
        Metodo m = null;
        boolean tab = false;
        for (String l : linhas) {
            if (CABECA.matcher(l).matches() && !l.contains(" = ")) {
                m = new Metodo();
                m.cabeca = l.trim();
                out.put(m.cabeca, m);
                tab = false;
                continue;
            }
            if (m == null) {
                continue;
            }
            if (l.trim().startsWith("Exception table")) {
                tab = true;
                continue;
            }
            int k = l.indexOf("locals=");
            if (k >= 0 && m.locals < 0) {
                m.locals = Integer.parseInt(l.substring(k + 7).split("[, ]")[0]);
            }
            if (tab) {
                Matcher t = TAB.matcher(l);
                if (t.matches()) {
                    m.tabela.add(t.group(1) + " " + t.group(2) + " " + t.group(3) + " " + t.group(4));
                    continue;
                }
                if (!l.trim().startsWith("from")) {
                    tab = false;
                }
            }
            Matcher i = INSTR.matcher(l);
            if (i.matches() && !tab) {
                m.instr.add(new String[] {i.group(2), i.group(3).trim()});
            }
        }
        return out;
    }

    static Metodo achar(Map<String, Metodo> ms, String trecho) {
        Metodo r = null;
        for (Map.Entry<String, Metodo> e : ms.entrySet()) {
            if (e.getKey().contains(trecho)) {
                if (r != null) {
                    throw new IllegalStateException("assinatura ambigua: " + trecho);
                }
                r = e.getValue();
            }
        }
        if (r == null) {
            throw new IllegalStateException("metodo nao achado: " + trecho + " em " + ms.keySet());
        }
        return r;
    }

    /** Nos metodos que os mods casam, so chamada invokestatic de GanchosPorta com retorno void. */
    static void soChamadasVoid(Verifica v, Metodo m, String nome) {
        int total = 0;
        boolean ok = true;
        for (String[] i : m.instr) {
            if (i[1].contains("GanchosPorta.")) {
                total++;
                if (!i[0].equals("invokestatic") || !i[1].contains(")V")) {
                    ok = false;
                }
            }
        }
        v.sim(ok, nome + ": toda chamada nossa e invokestatic void (" + total + " chamada(s))");
    }


    /** Quantas instrucoes comecam com o prefixo (astore, astore_0...) ou terminam com ele (ireturn, areturn, return...). */
    static int comPrefixo(Metodo m, String prefixo) {
        int n = 0;
        for (String[] i : m.instr) {
            if (i[0].startsWith(prefixo)) {
                n++;
            }
        }
        return n;
    }

    static int retornos(Metodo m) {
        int n = 0;
        for (String[] i : m.instr) {
            if (i[0].endsWith("return")) {
                n++;
            }
        }
        return n;
    }

    /**
     * R14, a forma inteira de um metodo que os mods casam: os numeros de hoje (do build sem as nossas linhas) de {@code astore*},
     * retornos, {@code athrow}, entradas da tabela de excecoes e variaveis locais. Qualquer variavel, retorno ou try novo muda um deles.
     */
    static void forma(Verifica v, Metodo m, String nome, int astores, int retornos, int athrows, int tabela, int locals) {
        v.igual(astores, comPrefixo(m, "astore"), nome + ": " + astores + " astore* (nenhum a mais)");
        v.igual(retornos, retornos(m), nome + ": " + retornos + " retorno(s) (nenhum a mais)");
        v.igual(athrows, m.contar("athrow"), nome + ": " + athrows + " athrow");
        v.igual(tabela, m.tabela.size(), nome + ": " + tabela + " entrada(s) na tabela de excecoes (nenhuma nova)");
        v.igual(locals, m.locals, nome + ": " + locals + " variaveis locais (nenhuma nova)");
    }

    /**
     * Nos metodos que os mods casam, a unica coisa nossa que pode aparecer e: ler {@code Porta.LIGADO}, chamar {@code Porta.naoLiga()}
     * e chamar {@code GanchosPorta.*} (void). Qualquer outra referencia a {@code hoshiestar/} tem de ser do Degrau B (guardas) ou do observador (ganchos antigos).
     */
    static void soNossoDaPorta(Verifica v, Metodo m, String nome) {
        List<String> intrusos = new ArrayList<String>();
        for (String[] i : m.instr) {
            String o = i[1];
            if (!o.contains("hoshiestar/")) {
                continue;
            }
            boolean ok = (i[0].equals("invokestatic") && o.contains("hoshiestar/porta/GanchosPorta.") && o.endsWith(")V"))
                || (i[0].equals("getstatic") && o.contains("hoshiestar/porta/Porta.LIGADO:Z"))
                || (i[0].equals("invokestatic") && o.contains("hoshiestar/porta/Porta.naoLiga:()Z"))
                || o.contains("hoshiestar/paralelo/") || o.contains("hoshiestar/observador/");
            if (!ok) {
                intrusos.add(i[0] + " " + o);
            }
        }
        v.sim(intrusos.isEmpty(), nome + ": nenhuma referencia a hoshiestar/ alem de Porta.LIGADO, Porta.naoLiga(), GanchosPorta (void) e as guardas do B e do observador: " + intrusos);
    }

    static final java.util.Set<String> COM_GUARDA = new java.util.HashSet<String>(java.util.Arrays.asList(
        "entradaCps", "entradaCw", "etapa2", "corpoOriginal", "vaiPublicar", "pronto", "objetoMontado", "descarregando", "fora", "vchmAdd", "vchmRemove"));

    /**
     * Obrigacao 7 (desligado = nenhuma linha nova roda alem do teste barato): toda chamada de gancho que nao depende de bilhete vem
     * DEPOIS de {@code getstatic Porta.LIGADO} e de {@code Porta.naoLiga()}, e cada par guarda consome UMA chamada (tirar a guarda
     * de uma deixa a chamada sem par).
     */
    static void guardas(Verifica v, Map<String, Metodo> ms, String classe) {
        int hooks = 0;
        List<String> sem = new ArrayList<String>();
        for (Metodo m : ms.values()) {
            boolean viuLigado = false;
            boolean armada = false;
            for (String[] i : m.instr) {
                String o = i[1];
                if (i[0].equals("getstatic") && o.contains("hoshiestar/porta/Porta.LIGADO:Z")) {
                    viuLigado = true;
                } else if (i[0].equals("invokestatic") && o.contains("hoshiestar/porta/Porta.naoLiga:()Z") && viuLigado) {
                    armada = true;
                } else if (i[0].equals("invokestatic") && o.contains("hoshiestar/porta/GanchosPorta.")) {
                    String nome = o.substring(o.indexOf("GanchosPorta.") + 13, o.indexOf(':'));
                    if (COM_GUARDA.contains(nome)) {
                        hooks++;
                        if (!armada) {
                            sem.add(m.cabeca + " -> " + nome);
                        }
                        armada = false;
                        viuLigado = false;
                    }
                }
            }
        }
        v.sim(sem.isEmpty(), classe + ": toda chamada de gancho tem a sua guarda 'Porta.LIGADO && !Porta.naoLiga()' (" + hooks + " chamada(s)): sem guarda: " + sem);
    }

    static String cp(String classes, String jar, String classe) {
        return jar != null && !jar.isEmpty() ? jar : classes;
    }

    static void anyDe(Verifica v, Map<String, Metodo> ms, String classe, String... esperados) {
        TreeSet<String> achados = new TreeSet<String>();
        for (Metodo m : ms.values()) {
            for (String t : m.tabela) {
                if (t.endsWith(" any")) {
                    achados.add(m.cabeca.replaceAll("\\s+throws .*;$", ";"));
                }
            }
        }
        boolean ok = true;
        for (String ach : achados) { // nenhum 'any' fora dos esperados
            boolean achou = false;
            for (String e : esperados) {
                achou |= ach.contains(e);
            }
            ok &= achou;
        }
        for (String e : esperados) { // e cada esperado tem o seu
            boolean achou = false;
            for (String ach : achados) {
                achou |= ach.contains(e);
            }
            ok &= achou;
        }
        v.sim(ok, classe + ": metodos com try/finally ('any' na tabela) sao so os esperados: " + achados);
    }

    public static void main(String[] args) throws Exception {
        Verifica v = new Verifica("TesteBytecodeGanchos");
        String classes = args[0];
        String jar = args.length > 1 && !args[1].isEmpty() ? args[1] : null;
        String primario = classes.substring(classes.lastIndexOf(':') + 1); // "mutada:build" = a mutada tem prioridade no javap
        try {
            Map<String, Metodo> cps = javap(classes, "net.minecraft.world.gen.ChunkProviderServer");
            Map<String, Metodo> acl = javap(classes, "net.minecraft.world.chunk.storage.AnvilChunkLoader");
            Map<String, Metodo> cip = javap(cp(classes, jar, ""), "net.minecraftforge.common.chunkio.ChunkIOProvider");
            Map<String, Metodo> cw = javap(cp(classes, jar, ""), "org.bukkit.craftbukkit.v1_7_R4.CraftWorld");
            Map<String, Metodo> vchm = javap(cp(classes, jar, ""), "thermos.wrapper.VanillaChunkHashMap");

            // R14: originalLoadChunk (o disparo do DragonAPI entra depois do ultimo astore_3; o reparo do Akashic exige UM so)
            Metodo orig = achar(cps, " originalLoadChunk(int, int);");
            v.igual(5, orig.contar("astore_3"), "originalLoadChunk: 5 astore_3 (nenhum a mais)");
            v.igual(1, orig.contar("areturn"), "originalLoadChunk: um areturn");
            v.igual(0, orig.contar("return"), "originalLoadChunk: nenhum return novo");
            v.igual(1, orig.contar("athrow"), "originalLoadChunk: um athrow");
            v.igual(1, orig.tabela.size(), "originalLoadChunk: uma entrada na tabela de excecoes (nenhuma nova)");
            v.igual(10, orig.locals, "originalLoadChunk: 10 variaveis locais (nenhuma nova; os mods acrescentam as deles depois: Hodgepodge 10 a 14)");
            v.igual(1, orig.chamadas("Chunk.populateChunk:"), "populateChunk dentro de originalLoadChunk, uma vez");
            int n = orig.instr.size();
            v.sim(n >= 2 && orig.instr.get(n - 1)[0].equals("areturn") && orig.instr.get(n - 2)[0].equals("aload_3"), "originalLoadChunk termina em aload_3; areturn");
            int ult = -1;
            for (int i = 0; i < n; i++) {
                if (orig.instr.get(i)[0].equals("astore_3")) {
                    ult = i;
                }
            }
            v.sim(ult >= 0 && orig.instr.get(ult + 1)[0].equals("goto"), "logo depois do ultimo astore_3 vem um goto (nada nosso no ponto do disparo)");
            soChamadasVoid(v, orig, "originalLoadChunk");
            v.igual(3, orig.chamadas("GanchosPorta."), "originalLoadChunk: so corpoOriginal, vaiPublicar, pronto");

            forma(v, orig, "originalLoadChunk (forma R14)", 10, 1, 1, 1, 10);
            soNossoDaPorta(v, orig, "originalLoadChunk");

            Metodo safe = achar(cps, " safeLoadChunk(int, int);");
            soChamadasVoid(v, safe, "safeLoadChunk");
            forma(v, safe, "safeLoadChunk (forma R14)", 2, 3, 0, 1, 4);
            soNossoDaPorta(v, safe, "safeLoadChunk");
            v.igual(1, safe.chamadas("GanchosPorta.objetoMontado:"), "safeLoadChunk: um objetoMontado (gancho da falha)");
            boolean nulo = false;
            for (int i = 1; i < safe.instr.size(); i++) {
                if (safe.instr.get(i)[1].contains("GanchosPorta.objetoMontado:") && safe.instr.get(i - 1)[0].equals("aconst_null")) {
                    nulo = true;
                }
            }
            v.sim(nulo, "safeLoadChunk: objetoMontado(x, z, null) na falha");

            Metodo unl = achar(cps, " unloadQueuedChunks()");
            soChamadasVoid(v, unl, "unloadQueuedChunks");
            forma(v, unl, "unloadQueuedChunks (forma R14, onde o DragonAPI aplica o STOPWORLDUNLOAD)", 6, 2, 0, 0, 10);
            soNossoDaPorta(v, unl, "unloadQueuedChunks");
            v.igual(2, unl.chamadas("GanchosPorta."), "unloadQueuedChunks: descarregando e fora");
            v.igual(1, unl.chamadas("DimensionManager.shouldLoadSpawn:(I)Z"), "ancora do DragonAPI: shouldLoadSpawn em unloadQueuedChunks (uma vez)");
            v.igual(1, achar(cps, " unloadChunksIfNotNearSpawn(int, int);").chamadas("DimensionManager.shouldLoadSpawn:(I)Z"), "ancora do DragonAPI: shouldLoadSpawn em unloadChunksIfNotNearSpawn (uma vez)");

            Metodo pop = achar(cps, " populate(net.minecraft.world.chunk.IChunkProvider, int, int);");
            v.igual(1, pop.chamadas("GameRegistry.generateWorld:(IILnet/minecraft/world/World;Lnet/minecraft/world/chunk/IChunkProvider;Lnet/minecraft/world/chunk/IChunkProvider;)V"),
                "ancora: GameRegistry.generateWorld em populate, assinatura exata");
            v.igual(0, pop.chamadas("GanchosPorta."), "populate: nenhum gancho nosso");

            Map<String, Metodo> gr = javap(classes, "cpw.mods.fml.common.registry.GameRegistry");
            v.sim(achar(gr, " generateWorld(int, int, net.minecraft.world.World, net.minecraft.world.chunk.IChunkProvider, net.minecraft.world.chunk.IChunkProvider);")
                .chamadas("IWorldGenerator.generate:(Ljava/util/Random;IILnet/minecraft/world/World;Lnet/minecraft/world/chunk/IChunkProvider;Lnet/minecraft/world/chunk/IChunkProvider;)V") == 1,
                "ancora: IWorldGenerator.generate dentro de GameRegistry.generateWorld, assinatura exata");

            // ACL.loadChunk: so o gancho void
            Metodo al = achar(acl, " loadChunk(net.minecraft.world.World, int, int)");
            soChamadasVoid(v, al, "AnvilChunkLoader.loadChunk");
            v.igual(1, al.chamadas("GanchosPorta."), "AnvilChunkLoader.loadChunk: um gancho (objetoMontado)");
            forma(v, al, "AnvilChunkLoader.loadChunk (forma R14)", 3, 2, 0, 0, 7);
            soNossoDaPorta(v, al, "AnvilChunkLoader.loadChunk");

            // CW e VCHM
            Metodo post = achar(cw, " chunkLoadPostProcess(");
            soChamadasVoid(v, post, "CraftWorld.chunkLoadPostProcess");
            v.igual(2, post.chamadas("GanchosPorta."), "chunkLoadPostProcess: vaiPublicar e pronto");
            soChamadasVoid(v, achar(vchm, jar != null ? " a(long, java.lang.Object);" : " add(long, java.lang.Object);"), "VanillaChunkHashMap.add");
            soChamadasVoid(v, achar(vchm, jar != null ? " d(long);" : " remove(long);"), "VanillaChunkHashMap.remove");
            for (Metodo m : vchm.values()) {
                v.igual(0, m.tabela.size(), "VanillaChunkHashMap: sem tabela de excecoes: " + m.cabeca);
            }

            // try/finally ('any') so nos involucros de forma livre (os outros 'any' sao synchronized que ja existiam)
            anyDe(v, cps, "ChunkProviderServer", " loadChunk(int, int, java.lang.Runnable);", " populate(net.minecraft.world.chunk.IChunkProvider, int, int);", " saveChunks(boolean");
            anyDe(v, cip, "ChunkIOProvider", " callStage2(");
            anyDe(v, cw, "CraftWorld", " loadChunk(int, int, boolean);", " generateTree(");
            anyDe(v, acl, "AnvilChunkLoader", " chunkExists(", " loadChunk__Async(", " addChunkToPending(", " writeNextIO(");
            anyDe(v, vchm, "VanillaChunkHashMap");

            // desligado = nada roda: cada chamada de gancho tem a sua guarda
            guardas(v, cps, "ChunkProviderServer");
            guardas(v, acl, "AnvilChunkLoader");
            guardas(v, cip, "ChunkIOProvider");
            guardas(v, cw, "CraftWorld");
            guardas(v, vchm, "VanillaChunkHashMap");
        } catch (RuntimeException e) {
            v.erro("forma do bytecode mudou ou javap nao achou o metodo", e);
        }

        // RF.write e RF.getChunkDataInputStream: sem codigo de mod
        try {
            Map<String, Metodo> rf = javap(classes, "net.minecraft.world.chunk.storage.RegionFile");
            for (String nome : new String[] {" write(int, int, byte[], int)", " getChunkDataInputStream(int, int)"}) {
                Metodo m = achar(rf, nome);
                boolean limpo = true;
                for (String[] i : m.instr) {
                    if (i[1].contains("cpw/") || (i[1].contains("hoshiestar/") && !i[1].contains("hoshiestar/porta/Injecao")) || i[1].contains("thermos/") || i[1].contains("org/spongepowered") || i[1].contains("Hodgepodge")) {
                        limpo = false;
                    }
                }
                v.sim(limpo && m.instr.size() > 5, "RegionFile" + nome + ": sem codigo de mod (so a ferramenta de teste InjecaoPorta/InjecaoGravacao, do passo 2)");
            }
        } catch (RuntimeException e) {
            v.erro("RegionFile", e);
        }

        // nada de casar por nome sintetico de Mixin nem por SHA da classe final nos nossos
        String[] nossas = {"hoshiestar.porta.GanchosPorta", "hoshiestar.j21.porta.PontePortaImpl", "hoshiestar.j21.porta.PortaMundo"};
        for (String c : nossas) {
            File f = new File(primario, c.replace('.', '/') + ".class");
            if (!f.isFile()) {
                continue;
            }
            String s = new String(Files.readAllBytes(f.toPath()), StandardCharsets.ISO_8859_1);
            v.sim(!s.contains("Mixin") && !s.contains("MessageDigest") && !s.contains("$MixinHelper"), c + ": sem Mixin sintetico nem SHA de classe");
        }
        File g = new File(primario, "hoshiestar/porta/GanchosPorta.class");
        if (g.isFile()) {
            String s = new String(Files.readAllBytes(g.toPath()), StandardCharsets.ISO_8859_1);
            v.sim(!s.contains("hoshiestar/paralelo") && !s.contains("net/minecraft") && !s.contains("org/bukkit"), "GanchosPorta nao cita o B (paralelo) nem o Minecraft");
        }
        v.fim();
    }
}
