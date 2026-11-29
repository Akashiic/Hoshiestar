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
package hoshiestar.paralelo;

import hoshiestar.teste.Verifica;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import java.io.File;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * Bytecode: o interruptor e {@code static final}, as classes do paralelo nao citam o Minecraft, e (com o build rapido
 * feito) os unicos pontos do jogo que chamam o paralelo sao o {@code FMLCommonHandler.getEffectiveSide}, uma vez, depois do
 * teste original do nome "Server thread", e (passo 2) o gancho do {@code congelar} no
 * {@code MinecraftServer.updateTimeLightAndEntities}, sempre atras de {@code Congelar.TESTE} ({@code static final}).
 *
 * <p>{@code TesteParaleloBytecode <pasta com as classes compiladas pelo teste> [<pasta de classes do build rapido>]}.
 */
public final class TesteParaleloBytecode {

    private static final Charset LATIN1 = Charset.forName("ISO-8859-1");
    private static final String[] MC_FREE = {"Paralelo", "Parametros", "Recusas", "Recusas$Fatos", "RegistroParalelo",
        "ComandoParalelo", "Congelar",
        // nucleo de concorrencia (passo 5): nenhuma dependencia do jogo
        "Ambiente", "Andamento", "Andamento$Fecho", "Andamento$Fim", "Barreira", "Barreira$EsperaPortao", "Barreira$Foto",
        "Despejo", "Fase", "Fase$Estado", "Operacao", "Pedido", "Preso", "ThreadRegiao", "Trabalhador", "Trabalho",
        // passo 3: classificacao, guardas, invariantes, fatos do jogo, travas, painel
        "Classificador", "Classificador$Visao", "Guardas", "Guardas$Op", "Guardas$Res", "Invariantes", "Invariantes$Foto",
        "ColetaFatos", "ColetaFatos$Bruto", "ColetaFatos$Resultado", "Travas", "Travas$Trava", "Registro", "Registro$Saida",
        "Painel", "Painel$Foto",
        // passo 4: lote, adiados, sombra_ordenada e juncao
        "Adiado", "Lote", "Lote$Ticador", "Ordenada", "Ordenada$Contexto", "Ordenada$1", "Juncao", "Juncao$Acao", "Juncao$Falha",
        "Juncao$Resultado", "Juncao$1", "Injecao",
        // passo 6: a fase paralela ligada ao jogo por interface (o jogo so entra pelo Jogo)
        "Jogo", "FaseParalela", "FaseParalela$1", "FaseParalela$Delegada", "FaseParalela$Regioes", "FaseParalela$Resultado", "FaseParalela$NaBarreira", "Diagnostico"};

    /** Classes do jogo (no build rapido) que chamam o paralelo, e so elas. */
    static final List<String> CITAM = java.util.Arrays.asList("cpw/mods/fml/common/FMLCommonHandler.class",
        "cpw/mods/fml/common/eventhandler/EventBus.class", "net/minecraft/network/NetHandlerPlayServer.class",
        "net/minecraft/server/MinecraftServer.class", "net/minecraft/world/World.class", "net/minecraft/world/WorldServer.class",
        "net/minecraft/world/gen/ChunkProviderServer.class", "org/bukkit/plugin/SimplePluginManager.class",
        "org/spigotmc/RestartCommand.class", "thermos/thermite/ThermiteRandom.class");

    /**
     * O que os adaptadores do modo sombra podem chamar no jogo e nos mods: so leitura (passo 3: "sombra nao muda o
     * comportamento do jogo"). Nomes MCP (classes do build rapido). Escrita em campo que nao e do hoshiestar e proibida.
     */
    static final java.util.Set<String> LEITURAS = new java.util.HashSet<String>(java.util.Arrays.asList(
        "net/minecraft/tileentity/TileEntity.isInvalid", "net/minecraft/tileentity/TileEntity.getWorldObj",
        "net/minecraft/world/World.getBlock", "net/minecraft/world/World.hoshieTilesPendentes",
        "net/minecraft/world/WorldServer.hoshieAgendados", "net/minecraft/world/gen/ChunkProviderServer.chunkExists",
        "net/minecraft/world/gen/ChunkProviderServer.provideChunk", "thermos/wrapper/VanillaChunkHashMap.rawThermos",
        "thermos/wrapper/ChunkBlockHashMap.hoshieVersao", "io/github/crucible/util/WorldChangeHolder.isCapturing",
        "net/minecraft/world/ChunkPosition.<init>", "net/minecraftforge/common/DimensionManager.getIDs",
        "net/minecraftforge/common/DimensionManager.getWorld", "net/minecraft/launchwrapper/LaunchClassLoader.getTransformers",
        "org/bukkit/event/Event.getHandlers", "org/bukkit/event/HandlerList.getRegisteredListeners", "org/bukkit/event/Event.isAsynchronous"));

    public static void main(String[] args) throws Exception {
        Verifica v = new Verifica("TesteParaleloBytecode");
        try {
            File dir = new File(args[0]);
            interruptor(v, dir);
            semMinecraft(v, dir);
            if (args.length > 1 && new File(args[1], "cpw/mods/fml/common/FMLCommonHandler.class").isFile()) {
                jogo(v, new File(args[1]));
            } else {
                System.out.println("  AVISO: parte do jogo PULADA (sem a pasta de classes do build rapido)");
            }
        } catch (Throwable t) {
            v.erro("excecao no teste", t);
        }
        v.fim();
    }

    static ClassNode ler(File dir, String nome) throws Exception {
        ClassNode cn = new ClassNode();
        new ClassReader(Files.readAllBytes(new File(dir, nome + ".class").toPath())).accept(cn, 0);
        return cn;
    }

    static void interruptor(Verifica v, File dir) throws Exception {
        ClassNode p = ler(dir, "hoshiestar/paralelo/Paralelo");
        int achados = 0;
        for (FieldNode f : p.fields) {
            if (f.name.equals("LIGADO")) {
                achados++;
                v.sim((f.access & Opcodes.ACC_STATIC) != 0 && (f.access & Opcodes.ACC_FINAL) != 0 && f.desc.equals("Z")
                        && (f.access & Opcodes.ACC_PUBLIC) != 0, "Paralelo.LIGADO e 'public static final boolean'");
            }
        }
        v.igual(1, achados, "um campo LIGADO em Paralelo");
        // o valor e atribuido uma so vez, no inicializador estatico (um PUTSTATIC de LIGADO, em <clinit>)
        int puts = 0;
        for (MethodNode m : p.methods) {
            for (AbstractInsnNode i : m.instructions.toArray()) {
                if (i.getOpcode() == Opcodes.PUTSTATIC && ((org.objectweb.asm.tree.FieldInsnNode) i).name.equals("LIGADO")) {
                    puts++;
                    v.igual("<clinit>", m.name, "LIGADO so e atribuido no inicializador estatico");
                }
            }
        }
        v.igual(1, puts, "uma atribuicao de LIGADO");
        // passo 2: Congelar.TESTE (propriedade -Dhoshiestar.paralelo.teste) tambem e 'public static final boolean', atribuido em <clinit>
        ClassNode c = ler(dir, "hoshiestar/paralelo/Congelar");
        int tf = 0, tp = 0;
        for (FieldNode f : c.fields) {
            if (f.name.equals("TESTE")) {
                tf++;
                v.sim((f.access & Opcodes.ACC_STATIC) != 0 && (f.access & Opcodes.ACC_FINAL) != 0 && f.desc.equals("Z")
                        && (f.access & Opcodes.ACC_PUBLIC) != 0, "Congelar.TESTE e 'public static final boolean'");
            }
        }
        for (MethodNode m : c.methods) {
            for (AbstractInsnNode i : m.instructions.toArray()) {
                if (i.getOpcode() == Opcodes.PUTSTATIC && ((org.objectweb.asm.tree.FieldInsnNode) i).name.equals("TESTE")) {
                    tp++;
                    v.igual("<clinit>", m.name, "TESTE so e atribuido no inicializador estatico");
                }
            }
        }
        v.igual(1, tf, "um campo TESTE em Congelar");
        v.igual(1, tp, "uma atribuicao de TESTE");
        // ehThreadDeRegiao testa LIGADO antes de olhar o nome (desligado nao toca em nada)
        for (MethodNode m : p.methods) {
            if (m.name.equals("ehThreadDeRegiao")) {
                AbstractInsnNode a = m.instructions.getFirst();
                while (a != null && a.getOpcode() < 0) {
                    a = a.getNext();
                }
                v.sim(a != null && a.getOpcode() == Opcodes.GETSTATIC && ((org.objectweb.asm.tree.FieldInsnNode) a).name.equals("LIGADO"),
                        "ehThreadDeRegiao comeca testando LIGADO");
            }
        }
    }

    static void semMinecraft(Verifica v, File dir) throws Exception {
        for (String n : MC_FREE) {
            String bytes = new String(Files.readAllBytes(new File(dir, "hoshiestar/paralelo/" + n + ".class").toPath()), LATIN1);
            boolean limpo = !bytes.contains("net/minecraft/") && !bytes.contains("org/bukkit/") && !bytes.contains("cpw/mods/")
                    && !bytes.contains("org/spigotmc/");
            v.sim(limpo, n + " nao cita Minecraft, Bukkit, Forge nem Spigot (roda na fase de coremod)");
        }
    }

    static void jogo(Verifica v, File build) throws Exception {
        ClassNode fml = ler(build, "cpw/mods/fml/common/FMLCommonHandler");
        MethodNode ge = null;
        for (MethodNode m : fml.methods) {
            if (m.name.equals("getEffectiveSide") && m.desc.equals("()Lcpw/mods/fml/relauncher/Side;")) {
                ge = m;
            }
        }
        v.sim(ge != null, "FMLCommonHandler.getEffectiveSide existe");
        int chamadas = 0, iLdc = -1, iHook = -1, k = 0;
        int iEquals = -1;
        for (AbstractInsnNode i : ge.instructions.toArray()) {
            if (i instanceof LdcInsnNode && "Server thread".equals(((LdcInsnNode) i).cst)) {
                iLdc = k;
            }
            if (i instanceof MethodInsnNode) {
                MethodInsnNode mi = (MethodInsnNode) i;
                if (mi.owner.equals("java/lang/String") && mi.name.equals("equals")) {
                    iEquals = k;
                }
                if (mi.owner.equals("hoshiestar/paralelo/Paralelo")) {
                    chamadas++;
                    iHook = k;
                    v.sim(mi.name.equals("ehThreadDeRegiao") && mi.desc.equals("(Ljava/lang/Thread;)Z"),
                            "a chamada e Paralelo.ehThreadDeRegiao(Thread)");
                }
            }
            k++;
        }
        v.igual(1, chamadas, "uma chamada ao paralelo em getEffectiveSide");
        v.sim(iLdc >= 0 && iEquals > iLdc && iHook > iEquals, "o teste original do nome 'Server thread' vem antes do gancho (" + iLdc + " < " + iEquals + " < " + iHook + ")");
        // so estas classes do jogo citam o paralelo: getEffectiveSide, congelar (passo 2) e as linhas do passo 3
        List<String> citam = new ArrayList<String>();
        varrer(new File(build, "cpw"), "cpw", citam);
        varrer(new File(build, "net"), "net", citam);
        varrer(new File(build, "org/bukkit"), "org/bukkit", citam);
        varrer(new File(build, "org/spigotmc"), "org/spigotmc", citam);
        varrer(new File(build, "thermos"), "thermos", citam);
        v.igual(CITAM, citam, "so as classes esperadas citam hoshiestar/paralelo entre as classes do jogo");
        congelar(v, build);
        atrasDoInterruptor(v, build);
        sombraSoLe(v, build);
        guardasAtivas(v, build);
        reinicio(v, build);
    }

    /**
     * Revisao do passo 6, I1. O vigia do Spigot, com o script de reinicio existindo, chama {@code RestartCommand.restart} na
     * propria thread, e ele expulsa os jogadores ANTES de pedir a saida da JVM; a expulsao chega a {@code World.removeEntity},
     * guardado, e com a fase rodando ficaria no portao sem ninguem para chamar a regra de parada. Por isso a regra de parada
     * e chamada em {@code restart(boolean)}: dentro do ramo "o script existe" (depois de {@code File.isFile}), uma vez so,
     * atras de {@code Paralelo.LIGADO}, e ANTES da primeira expulsao ({@code kickPlayerFromServer}).
     */
    static void reinicio(Verifica v, File build) throws Exception {
        ClassNode rc = ler(build, "org/spigotmc/RestartCommand");
        int iArquivo = -1, iLigado = -1, iRegra = -1, iExpulsa = -1, vezes = 0, noutros = 0;
        for (MethodNode m : rc.methods) {
            List<AbstractInsnNode> l = reais(m);
            boolean alvo = m.name.equals("restart") && m.desc.equals("(Z)V");
            for (int k = 0; k < l.size(); k++) {
                AbstractInsnNode i = l.get(k);
                if (chama(i, "hoshiestar/paralelo/GanchosParalelo", "antesDeReiniciar")) {
                    if (!alvo) {
                        noutros++;
                        continue;
                    }
                    vezes++;
                    iRegra = k;
                    AbstractInsnNode a = k >= 2 ? l.get(k - 2) : null;
                    if (a != null && a.getOpcode() == Opcodes.GETSTATIC && ((org.objectweb.asm.tree.FieldInsnNode) a).name.equals("LIGADO")
                            && l.get(k - 1).getOpcode() == Opcodes.IFEQ) {
                        iLigado = k - 2;
                    }
                }
                if (alvo && iArquivo < 0 && chama(i, "java/io/File", "isFile")) {
                    iArquivo = k;
                }
                if (alvo && iExpulsa < 0 && chama(i, "net/minecraft/network/NetHandlerPlayServer", "kickPlayerFromServer")) {
                    iExpulsa = k;
                }
            }
        }
        v.sim(vezes == 1 && noutros == 0, "RestartCommand.restart(boolean) chama a regra de parada do paralelo uma vez (" + vezes + "), e so ele (" + noutros + ")");
        v.sim(iExpulsa >= 0 && iArquivo >= 0, "RestartCommand.restart(boolean) ainda testa o script (File.isFile) e expulsa os jogadores (kickPlayerFromServer)");
        v.sim(iArquivo >= 0 && iLigado > iArquivo && iRegra == iLigado + 2 && iRegra < iExpulsa,
                "a regra de parada vem dentro do ramo 'o script existe', logo depois de Paralelo.LIGADO + IFEQ, e ANTES de o primeiro jogador ser expulso (isFile "
                        + iArquivo + " < LIGADO " + iLigado + " < regra " + iRegra + " < expulsao " + iExpulsa + ")");
    }

    /** O que as operacoes delegadas e o adaptador do modo paralelo (passo 6) podem chamar no jogo. Nomes MCP. */
    static final java.util.Set<String> PARALELO = new java.util.HashSet<String>(java.util.Arrays.asList(
        // as operacoes delegadas: o proprio metodo original, um por classe Op
        "net/minecraft/world/World.getBlock", "net/minecraft/world/World.getTileEntity", "net/minecraft/world/World.setBlock",
        "net/minecraft/world/World.setBlockMetadataWithNotify", "net/minecraft/world/World.notifyBlockOfNeighborChange",
        "net/minecraft/world/World.addEntity", "net/minecraft/world/World.removeEntity", "net/minecraft/world/World.func_147448_a",
        "net/minecraft/world/World.setTileEntity", "net/minecraft/world/World.removeTileEntity",
        "net/minecraft/world/World.markTileEntityChunkModified", "net/minecraft/world/World.func_147453_f",
        "net/minecraft/world/World.addTileEntity", "net/minecraft/world/WorldServer.saveAllChunks",
        "net/minecraft/server/MinecraftServer.hoshieSalvarTudo", "net/minecraft/world/gen/ChunkProviderServer.loadChunk",
        "net/minecraft/world/gen/ChunkProviderServer.provideChunk", "net/minecraft/network/NetHandlerPlayServer.sendPacket",
        "org/bukkit/plugin/PluginManager.callEvent", "cpw/mods/fml/common/eventhandler/EventBus.post", "thermos/thermite/ThermiteRandom.next",
        // ParaleloJogo: o tick do tile, o monitor, a thread principal, e os 'injetar' de teste
        "net/minecraft/tileentity/TileEntity.updateEntity", "net/minecraft/tileentity/TileEntity.getWorldObj",
        "net/minecraft/tileentity/TileEntity.func_145828_a", "org/bukkit/Bukkit.getServer", "org/bukkit/Bukkit.isPrimaryThread",
        "org/bukkit/Server.getPluginManager", "net/minecraft/world/World.getSpawnPoint", "net/minecraft/world/World.getBlockMetadata",
        "net/minecraft/world/gen/ChunkProviderServer.chunkExists", "net/minecraft/crash/CrashReport.makeCrashReport",
        "net/minecraft/crash/CrashReport.makeCategory", "net/minecraft/util/ReportedException.<init>"));

    /** O contexto da thread do servidor (um valor so): nenhum caminho de thread de regiao pode le-lo nem escreve-lo (m10). */
    static final java.util.Set<String> SO_DO_SERVIDOR = new java.util.HashSet<String>(java.util.Arrays.asList(
        "hoshiestar/paralelo/GanchosParalelo.loteDaVez", "hoshiestar/paralelo/GanchosParalelo.chaveCache",
        "hoshiestar/paralelo/GanchosParalelo.regiaoCache", "hoshiestar/paralelo/GanchosParalelo.ANTES", "hoshiestar/paralelo/GanchosParalelo.DEPOIS",
        "hoshiestar/paralelo/Guardas.regiaoAberta", "hoshiestar/paralelo/Guardas.loteAberto", "hoshiestar/paralelo/Registro.tileDaVez",
        "hoshiestar/paralelo/Registro.vezX", "hoshiestar/paralelo/Registro.vezY", "hoshiestar/paralelo/Registro.vezZ",
        "hoshiestar/paralelo/Registro.violouNaVez", "hoshiestar/paralelo/Registro.violacoesTick", "hoshiestar/paralelo/Registro.sujas",
        "hoshiestar/paralelo/GanchosParalelo.PAINEL"));

    static boolean ehRodando(List<AbstractInsnNode> l, int k) {
        // "fase == RODANDO": ICONST_2 seguido de IF_ICMPNE, nas instrucoes logo antes da chamada (os argumentos vem depois do teste)
        for (int j = k - 1; j >= Math.max(1, k - 12); j--) {
            if (l.get(j).getOpcode() == Opcodes.IF_ICMPNE && l.get(j - 1).getOpcode() == Opcodes.ICONST_2) {
                return true;
            }
        }
        return false;
    }

    /**
     * Passo 6, guardas em modo ativo. (1) Nas tres classes das guardas ({@code GanchosParalelo}, {@code GanchosAdiados},
     * {@code GanchosEventos}) toda entrada na camada ativa ({@code ParaleloJogo.guarda/guardaSemPosicao/leitura/loteParaAdiar},
     * {@code FaseParalela.guarda}, {@code eventoBukkitNaFase}) vem logo depois do teste {@code fase == RODANDO}; as
     * "segundas chamadas" dos patches ({@code postDelegado}, {@code sorteioDelegado}, {@code chunkDaGuarda},
     * {@code eventoBukkitNaFase}) sao os unicos outros lugares que delegam. (2) So a {@code FaseParalela} escreve
     * {@code Guardas.fase = RODANDO}. Com (1) e (2), fora do modo paralelo toda guarda devolve falso (o metodo original roda
     * ali mesmo): o modo sombra continua sem mudar o jogo. (3) {@code Barreira.pedir} e {@code Barreira.portao} tem UM ponto
     * de chamada cada ({@code FaseParalela.delegar} e {@code FaseParalela.esperarNoPortao}) e o monitor passado e sempre o
     * campo {@code FaseParalela.monitor} (decisao 39f). (4) Os caminhos de thread de regiao ({@code ParaleloJogo},
     * {@code Delegados}, {@code FaseParalela}) nao leem nem escrevem o contexto da thread do servidor (m10), e o cache de
     * regiao das guardas ativas so escreve campos do {@code Lote}. (5) O que esses adaptadores chamam no jogo esta na lista
     * {@link #PARALELO}; nenhum escreve em campo do jogo.
     */
    static void guardasAtivas(Verifica v, File build) throws Exception {
        java.util.Set<String> ativos = new java.util.HashSet<String>(java.util.Arrays.asList(
            "hoshiestar/paralelo/ParaleloJogo.guarda", "hoshiestar/paralelo/ParaleloJogo.guardaSemPosicao", "hoshiestar/paralelo/ParaleloJogo.leitura",
            "hoshiestar/paralelo/ParaleloJogo.loteParaAdiar", "hoshiestar/paralelo/FaseParalela.guarda",
            "hoshiestar/paralelo/GanchosEventos.eventoBukkitNaFase"));
        java.util.Set<String> delegam = new java.util.HashSet<String>(java.util.Arrays.asList(
            "hoshiestar/paralelo/FaseParalela.delegar", "hoshiestar/paralelo/Delegados.loadChunk"));
        java.util.Set<String> segundas = new java.util.HashSet<String>(java.util.Arrays.asList("postDelegado", "sorteioDelegado", "chunkDaGuarda",
            "eventoBukkitNaFase"));
        List<String> semTeste = new ArrayList<String>(), verdadeiros = new ArrayList<String>();
        int entradas = 0;
        for (String c : new String[] {"GanchosParalelo", "GanchosAdiados", "GanchosEventos"}) {
            ClassNode cn = ler(build, "hoshiestar/paralelo/" + c);
            for (MethodNode m : cn.methods) {
                List<AbstractInsnNode> l = reais(m);
                for (int k = 0; k < l.size(); k++) {
                    if (!(l.get(k) instanceof MethodInsnNode)) {
                        continue;
                    }
                    MethodInsnNode mi = (MethodInsnNode) l.get(k);
                    String alvo = mi.owner + "." + mi.name;
                    if (ativos.contains(alvo)) {
                        entradas++;
                        if (!ehRodando(l, k) && !segundas.contains(m.name)) {
                            semTeste.add(c + "." + m.name + " -> " + mi.name);
                        }
                    }
                    if (delegam.contains(alvo) && !segundas.contains(m.name)) {
                        semTeste.add(c + "." + m.name + " delega fora das segundas chamadas -> " + mi.name);
                    }
                }
                // guardas booleanas do GanchosParalelo (menos o despacho): 'true' so pode vir da camada ativa
                if (c.equals("GanchosParalelo") && m.desc.endsWith(")Z") && !m.name.equals("despachar") && !m.name.equals("captura")) {
                    for (int k = 0; k < l.size(); k++) {
                        if (l.get(k).getOpcode() != Opcodes.IRETURN) {
                            continue;
                        }
                        AbstractInsnNode a = l.get(k - 1);
                        boolean ok = a.getOpcode() == Opcodes.ICONST_0 || chama(a, "hoshiestar/paralelo/ParaleloJogo", "guarda")
                                || chama(a, "hoshiestar/paralelo/ParaleloJogo", "guardaSemPosicao") || chama(a, "hoshiestar/paralelo/ParaleloJogo", "leitura")
                                || chama(a, "hoshiestar/paralelo/GanchosParalelo", "guarda");
                        if (!ok) {
                            verdadeiros.add(m.name);
                        }
                    }
                }
            }
        }
        v.sim(entradas >= 10, "guardas ativas: entradas na camada ativa encontradas nas classes das guardas: " + entradas);
        v.igual(new ArrayList<String>(), semTeste, "guardas ativas: toda entrada na camada ativa vem logo depois de 'fase == RODANDO' (ou e a segunda chamada de um patch)");
        v.igual(new ArrayList<String>(), verdadeiros, "guardas do GanchosParalelo: 'true' so sai da camada ativa (fora do modo paralelo, sempre falso)");
        // (2) quem escreve Guardas.fase = RODANDO; (3) pontos de chamada de pedir e portao; (4) contexto da thread do servidor
        List<String> escreveRodando = new ArrayList<String>(), pedir = new ArrayList<String>(), portao = new ArrayList<String>(),
                tocaNoServidor = new ArrayList<String>(), escritas = new ArrayList<String>(), chamadas = new ArrayList<String>(),
                cacheFora = new ArrayList<String>();
        boolean monitorNoPedir = false, monitorNoPortao = false;
        File d = new File(build, "hoshiestar/paralelo");
        File[] fs = d.listFiles();
        java.util.Arrays.sort(fs);
        for (File f : fs) {
            String n = f.getName();
            if (!n.endsWith(".class")) {
                continue;
            }
            ClassNode cn = ler(build, "hoshiestar/paralelo/" + n.substring(0, n.length() - 6));
            boolean regiao = n.startsWith("ParaleloJogo") || n.startsWith("Delegados") || n.startsWith("FaseParalela")
                    || n.startsWith("GanchosEventos$Op");
            boolean jogoParalelo = n.startsWith("ParaleloJogo") || n.startsWith("Delegados") || n.startsWith("GanchosEventos$Op");
            for (MethodNode m : cn.methods) {
                List<AbstractInsnNode> l = reais(m);
                for (int k = 0; k < l.size(); k++) {
                    AbstractInsnNode i = l.get(k);
                    int op = i.getOpcode();
                    if (i instanceof org.objectweb.asm.tree.FieldInsnNode) {
                        org.objectweb.asm.tree.FieldInsnNode fi = (org.objectweb.asm.tree.FieldInsnNode) i;
                        if (op == Opcodes.PUTSTATIC && fi.owner.equals("hoshiestar/paralelo/Guardas") && fi.name.equals("fase")
                                && k > 0 && l.get(k - 1).getOpcode() == Opcodes.ICONST_2) {
                            escreveRodando.add(cn.name + "." + m.name);
                        }
                        if (regiao && SO_DO_SERVIDOR.contains(fi.owner + "." + fi.name)) {
                            tocaNoServidor.add(cn.name + "." + m.name + " -> " + fi.owner + "." + fi.name);
                        }
                        if (jogoParalelo && (op == Opcodes.PUTFIELD || op == Opcodes.PUTSTATIC) && !fi.owner.startsWith("hoshiestar/")) {
                            escritas.add(cn.name + "." + m.name + " -> " + fi.owner + "." + fi.name);
                        }
                        if (cn.name.equals("hoshiestar/paralelo/FaseParalela") && m.name.equals("regiao") && (op == Opcodes.PUTFIELD || op == Opcodes.PUTSTATIC)
                                && !fi.owner.equals("hoshiestar/paralelo/Lote")) {
                            cacheFora.add(fi.owner + "." + fi.name);
                        }
                    }
                    if (!(i instanceof MethodInsnNode)) {
                        continue;
                    }
                    MethodInsnNode mi = (MethodInsnNode) i;
                    if (mi.owner.equals("hoshiestar/paralelo/Barreira") && mi.name.equals("pedir") && !cn.name.equals("hoshiestar/paralelo/Barreira")) {
                        pedir.add(cn.name + "." + m.name);
                        AbstractInsnNode a = l.get(k - 2); // ... monitor, sujar, INVOKE
                        monitorNoPedir = a.getOpcode() == Opcodes.GETFIELD && ((org.objectweb.asm.tree.FieldInsnNode) a).name.equals("monitor")
                                && ((org.objectweb.asm.tree.FieldInsnNode) a).owner.equals("hoshiestar/paralelo/FaseParalela");
                    }
                    if (mi.owner.equals("hoshiestar/paralelo/Barreira") && mi.name.equals("portao") && !cn.name.equals("hoshiestar/paralelo/Barreira")) {
                        portao.add(cn.name + "." + m.name);
                        AbstractInsnNode a = l.get(k - 1); // ... monitor, INVOKE
                        monitorNoPortao = a.getOpcode() == Opcodes.GETFIELD && ((org.objectweb.asm.tree.FieldInsnNode) a).name.equals("monitor")
                                && ((org.objectweb.asm.tree.FieldInsnNode) a).owner.equals("hoshiestar/paralelo/FaseParalela");
                    }
                    if (regiao && mi.owner.equals("hoshiestar/paralelo/GanchosParalelo") && (mi.name.equals("regiaoDoBloco") || mi.name.equals("contextoTile")
                            || mi.name.equals("fimTileDoLote") || mi.name.equals("checar") || mi.name.equals("esquecerTile"))) {
                        tocaNoServidor.add(cn.name + "." + m.name + " -> GanchosParalelo." + mi.name);
                    }
                    if (regiao && mi.owner.equals("hoshiestar/paralelo/Registro")) {
                        tocaNoServidor.add(cn.name + "." + m.name + " -> Registro." + mi.name);
                    }
                    if (jogoParalelo) {
                        boolean jogo = mi.owner.startsWith("net/minecraft") || mi.owner.startsWith("cpw/") || mi.owner.startsWith("org/bukkit")
                                || mi.owner.startsWith("thermos/") || mi.owner.startsWith("io/github/crucible") || mi.owner.startsWith("org/spigotmc");
                        if (jogo && !PARALELO.contains(mi.owner + "." + mi.name)) {
                            chamadas.add(cn.name + "." + m.name + " -> " + mi.owner + "." + mi.name);
                        }
                    }
                }
            }
        }
        v.igual(java.util.Arrays.asList("hoshiestar/paralelo/FaseParalela.rodar"), escreveRodando, "so FaseParalela.rodar escreve Guardas.fase = RODANDO");
        v.igual(java.util.Arrays.asList("hoshiestar/paralelo/FaseParalela.delegar"), pedir, "um so ponto de chamada de Barreira.pedir: FaseParalela.delegar");
        v.igual(java.util.Arrays.asList("hoshiestar/paralelo/FaseParalela.esperarNoPortao"), portao, "um so ponto de chamada de Barreira.portao: FaseParalela.esperarNoPortao");
        v.sim(monitorNoPedir, "o pedido delegado declara o monitor do gerenciador de plugins (o campo FaseParalela.monitor e o argumento de Barreira.pedir)");
        v.sim(monitorNoPortao, "o portao declara o monitor do gerenciador de plugins (o campo FaseParalela.monitor e o argumento de Barreira.portao)");
        v.igual(new ArrayList<String>(), tocaNoServidor, "os caminhos de thread de regiao nao tocam no contexto da thread do servidor (m10)");
        v.igual(new ArrayList<String>(), cacheFora, "o cache de regiao das guardas ativas so escreve campos do Lote (nunca um cache compartilhado)");
        v.igual(new ArrayList<String>(), escritas, "adaptadores do modo paralelo nao escrevem em campo do jogo nem de mod");
        v.igual(new ArrayList<String>(), chamadas, "adaptadores do modo paralelo so chamam no jogo a lista revisada (o metodo original de cada operacao delegada)");
        // o ticador do modo paralelo: a marca do vigia so no ramo da thread do servidor (depois do retorno do ramo da thread de regiao)
        boolean achouTicador = false;
        for (File f : fs) {
            String n = f.getName();
            if (!n.startsWith("ParaleloJogo$") || !n.endsWith(".class")) {
                continue;
            }
            ClassNode cn = ler(build, "hoshiestar/paralelo/" + n.substring(0, n.length() - 6));
            for (MethodNode m : cn.methods) {
                if (!m.name.equals("ticar")) {
                    continue;
                }
                List<AbstractInsnNode> l = reais(m);
                int iInst = -1, iRet = -1, iMarca = -1, iUpd = -1;
                for (int k = 0; k < l.size(); k++) {
                    AbstractInsnNode i = l.get(k);
                    if (i.getOpcode() == Opcodes.INSTANCEOF && iInst < 0) {
                        iInst = k;
                    }
                    if (i.getOpcode() == Opcodes.RETURN && iRet < 0) {
                        iRet = k;
                    }
                    if (chama(i, "hoshiestar/vigia/Marcas", "tile") && iMarca < 0) {
                        iMarca = k;
                    }
                    if (chama(i, "net/minecraft/tileentity/TileEntity", "updateEntity") && iUpd < 0) {
                        iUpd = k;
                    }
                }
                achouTicador = true;
                v.sim(iInst >= 0 && iInst < iUpd && iUpd < iRet && iRet < iMarca,
                        "ticador do modo paralelo: o ramo da thread de regiao tica e volta ANTES da marca do vigia (instanceof " + iInst + ", updateEntity "
                                + iUpd + ", return " + iRet + ", Marcas.tile " + iMarca + ")");
            }
        }
        v.sim(achouTicador, "ticador do modo paralelo encontrado (ParaleloJogo$N.ticar)");
        // aviso do passo 5 (secao 8.6): o Ambiente.agora() da fase e chamado por um trabalhador enquanto a thread do servidor roda
        // uma operacao; so pode ser relogio (nenhuma chamada ao jogo, nenhum estado nosso)
        ClassNode amb = ler(build, "hoshiestar/paralelo/FaseParalela$1");
        List<String> noRelogio = new ArrayList<String>();
        boolean temAgora = false;
        for (MethodNode m : amb.methods) {
            if (m.name.equals("agora")) {
                temAgora = true;
                for (AbstractInsnNode i : reais(m)) {
                    if (i instanceof MethodInsnNode) {
                        noRelogio.add(((MethodInsnNode) i).owner + "." + ((MethodInsnNode) i).name);
                    }
                    if (i instanceof org.objectweb.asm.tree.FieldInsnNode) {
                        noRelogio.add("campo " + ((org.objectweb.asm.tree.FieldInsnNode) i).name);
                    }
                }
            }
        }
        v.sim(temAgora, "o Ambiente da FaseParalela (FaseParalela$1) tem o metodo agora");
        v.igual(java.util.Arrays.asList("java/lang/System.nanoTime"), noRelogio, "Ambiente.agora() da fase e so System.nanoTime() (nenhum estado do jogo)");
    }

    /**
     * Passo 3: em toda classe do jogo, cada chamada aos ganchos do paralelo vem logo depois de GETSTATIC
     * {@code Paralelo.LIGADO} seguido de IFEQ (desligado = um teste de campo static final, que o JIT apaga). As do
     * {@code Congelar} (atras de {@code Congelar.TESTE}) e a do getEffectiveSide (conferida acima) ficam de fora.
     */
    static void atrasDoInterruptor(Verifica v, File build) throws Exception {
        int total = 0, semTeste = 0;
        List<String> sem = new ArrayList<String>();
        for (String arq : CITAM) {
            String nome = arq.substring(0, arq.length() - 6);
            if (nome.endsWith("FMLCommonHandler")) {
                continue;
            }
            ClassNode cn = ler(build, nome);
            for (MethodNode m : cn.methods) {
                List<AbstractInsnNode> l = new ArrayList<AbstractInsnNode>();
                for (AbstractInsnNode i : m.instructions.toArray()) {
                    if (i.getOpcode() >= 0) {
                        l.add(i);
                    }
                }
                for (int k = 0; k < l.size(); k++) {
                    if (!(l.get(k) instanceof MethodInsnNode)) {
                        continue;
                    }
                    MethodInsnNode mi = (MethodInsnNode) l.get(k);
                    if (!mi.owner.startsWith("hoshiestar/paralelo/") || mi.owner.equals("hoshiestar/paralelo/Congelar")) {
                        continue;
                    }
                    total++;
                    boolean ok = false;
                    for (int j = k - 1; j >= Math.max(0, k - 14); j--) {
                        AbstractInsnNode a = l.get(j);
                        if (a.getOpcode() == Opcodes.GETSTATIC && ((org.objectweb.asm.tree.FieldInsnNode) a).owner.equals("hoshiestar/paralelo/Paralelo")
                                && ((org.objectweb.asm.tree.FieldInsnNode) a).name.equals("LIGADO") && l.get(j + 1).getOpcode() == Opcodes.IFEQ) {
                            ok = true;
                            break;
                        }
                    }
                    if (!ok) {
                        semTeste++;
                        sem.add(nome + "." + m.name + "->" + mi.name);
                    }
                }
            }
        }
        v.sim(total >= 40, "ganchos do passo 3 encontrados nas classes do jogo: " + total);
        v.igual(0, semTeste, "toda chamada aos ganchos do paralelo vem logo depois de Paralelo.LIGADO + IFEQ " + sem);
    }

    /** O que OrdenadaJogo e GanchosAdiados (o modo sombra_ordenada, passo 4) podem chamar no jogo. Nomes MCP. */
    static final java.util.Set<String> ORDENADA = new java.util.HashSet<String>(java.util.Arrays.asList(
        "net/minecraft/tileentity/TileEntity.updateEntity", "net/minecraft/tileentity/TileEntity.isInvalid",
        "net/minecraft/tileentity/TileEntity.getWorldObj", "net/minecraft/tileentity/TileEntity.func_145828_a",
        "net/minecraft/world/World.markBlockForUpdate", "net/minecraft/world/World.markBlockRangeForRenderUpdate",
        "net/minecraft/world/World.func_147479_m", "net/minecraft/world/World.playSoundAtEntity", "net/minecraft/world/World.playSoundToNearExcept",
        "net/minecraft/world/World.playSoundEffect", "net/minecraft/world/World.playRecord", "net/minecraft/world/World.spawnParticle",
        "net/minecraft/world/World.playBroadcastSound", "net/minecraft/world/World.playAuxSFXAtEntity",
        "net/minecraft/world/World.destroyBlockInWorldPartially", "net/minecraft/world/World.func_147480_a",
        "net/minecraft/world/WorldServer.scheduleBlockUpdateWithPriority", "net/minecraft/world/WorldServer.func_147446_b",
        "net/minecraft/world/WorldServer.addBlockEvent", "net/minecraft/world/gen/ChunkProviderServer.loadChunk",
        "net/minecraft/world/gen/ChunkProviderServer.chunkExists", "net/minecraft/world/gen/ChunkProviderServer.provideChunk",
        "thermos/wrapper/VanillaChunkHashMap.rawThermos", "thermos/wrapper/ChunkBlockHashMap.get", "net/minecraft/world/ChunkPosition.<init>",
        "net/minecraft/crash/CrashReport.makeCrashReport", "net/minecraft/crash/CrashReport.makeCategory",
        "net/minecraft/crash/CrashReportCategory.addCrashSection", "net/minecraft/util/ReportedException.<init>",
        "net/minecraft/inventory/IInventory.getSizeInventory", "net/minecraft/inventory/IInventory.getStackInSlot"));

    /**
     * Passo 3 e 4, "o modo sombra nao muda o comportamento do jogo": (1) {@code despachar} so devolve falso, a nao ser o
     * resultado de {@code OrdenadaJogo.despachar}, que so e chamado com {@code GanchosParalelo.ordenada} verdadeiro; (2) os
     * adaptadores do modo sombra nao escrevem em campo de classe que nao e do hoshiestar e chamam no jogo so metodos de
     * leitura (lista {@link #LEITURAS}); (3) o que muda o jogo (sombra_ordenada) fica em {@code OrdenadaJogo} e
     * {@code GanchosAdiados}, so com metodos da lista {@link #ORDENADA}; (4) {@code GanchosParalelo} so entra em
     * {@code OrdenadaJogo} (despachar, novoTick, fimDoLaco) depois de testar {@code ordenada}; (5) so {@code OrdenadaJogo}
     * abre um lote ({@code loteDaVez} nao nulo, {@code Guardas.loteAberto} verdadeiro): sem lote, todo gancho de
     * {@code GanchosAdiados} devolve falso, e cada verdadeiro dele vem depois de {@code Lote.adiar}.
     */
    static void sombraSoLe(Verifica v, File build) throws Exception {
        ClassNode gp = ler(build, "hoshiestar/paralelo/GanchosParalelo");
        MethodNode desp = null;
        for (MethodNode m : gp.methods) {
            if (m.name.equals("despachar")) {
                desp = m;
            }
        }
        v.sim(desp != null && desp.desc.endsWith(")Z"), "GanchosParalelo.despachar devolve boolean");
        int ireturn = 0, ireturnOk = 0;
        for (AbstractInsnNode i : desp.instructions.toArray()) {
            if (i.getOpcode() == Opcodes.IRETURN) {
                ireturn++;
                AbstractInsnNode a = i.getPrevious();
                while (a != null && a.getOpcode() < 0) {
                    a = a.getPrevious();
                }
                if (a != null && (a.getOpcode() == Opcodes.ICONST_0 || chama(a, "hoshiestar/paralelo/OrdenadaJogo", "despachar"))) {
                    ireturnOk++;
                }
            }
        }
        v.sim(ireturn > 0 && ireturn == ireturnOk, "despachar: todo retorno e 'false' ou o resultado de OrdenadaJogo.despachar (" + ireturnOk + " de " + ireturn + ")");
        List<String> semTeste = new ArrayList<String>();
        int chamadasOrdenada = 0;
        for (MethodNode m : gp.methods) {
            List<AbstractInsnNode> l = reais(m);
            for (int k = 0; k < l.size(); k++) {
                if (chama(l.get(k), "hoshiestar/paralelo/OrdenadaJogo", "despachar") || chama(l.get(k), "hoshiestar/paralelo/OrdenadaJogo", "novoTick")
                        || chama(l.get(k), "hoshiestar/paralelo/OrdenadaJogo", "fimDoLaco")) {
                    chamadasOrdenada++;
                    boolean ok = false;
                    for (int j = k - 1; j >= Math.max(0, k - 14); j--) {
                        AbstractInsnNode a = l.get(j);
                        if (a.getOpcode() == Opcodes.GETSTATIC && ((org.objectweb.asm.tree.FieldInsnNode) a).owner.equals("hoshiestar/paralelo/GanchosParalelo")
                                && ((org.objectweb.asm.tree.FieldInsnNode) a).name.equals("ordenada") && l.get(j + 1).getOpcode() == Opcodes.IFEQ) {
                            ok = true;
                            break;
                        }
                    }
                    if (!ok) {
                        semTeste.add(m.name + "->" + ((MethodInsnNode) l.get(k)).name);
                    }
                }
            }
        }
        v.igual(3, chamadasOrdenada, "GanchosParalelo chama OrdenadaJogo.despachar, novoTick e fimDoLaco uma vez cada");
        v.igual(new ArrayList<String>(), semTeste, "cada uma vem logo depois de 'GanchosParalelo.ordenada' + IFEQ");
        List<String> escritas = new ArrayList<String>(), chamadas = new ArrayList<String>(), abreLote = new ArrayList<String>();
        File d = new File(build, "hoshiestar/paralelo");
        File[] fs = d.listFiles();
        java.util.Arrays.sort(fs);
        int adiadosVerdadeiro = 0, adiadosSemAdiar = 0;
        for (File f : fs) {
            String n = f.getName();
            if (!n.endsWith(".class")) {
                continue;
            }
            // GanchosEventos$Op*: as operacoes delegadas do passo 6 (conferidas em guardasAtivas, com a lista PARALELO)
            boolean sombra = n.startsWith("GanchosParalelo") || (n.startsWith("GanchosEventos") && !n.startsWith("GanchosEventos$Op"))
                    || n.startsWith("ColetaFatosJogo");
            boolean ordenada = n.startsWith("OrdenadaJogo") || n.startsWith("GanchosAdiados");
            ClassNode cn = ler(build, "hoshiestar/paralelo/" + n.substring(0, n.length() - 6));
            for (MethodNode m : cn.methods) {
                List<AbstractInsnNode> l = reais(m);
                boolean adiou = false;
                for (int k = 0; k < l.size(); k++) {
                    AbstractInsnNode i = l.get(k);
                    int op = i.getOpcode();
                    // (5) quem abre lote
                    if (op == Opcodes.PUTSTATIC) {
                        org.objectweb.asm.tree.FieldInsnNode fi = (org.objectweb.asm.tree.FieldInsnNode) i;
                        boolean nulo = k > 0 && (l.get(k - 1).getOpcode() == Opcodes.ACONST_NULL || l.get(k - 1).getOpcode() == Opcodes.ICONST_0);
                        if (((fi.owner.equals("hoshiestar/paralelo/GanchosParalelo") && fi.name.equals("loteDaVez"))
                                || (fi.owner.equals("hoshiestar/paralelo/Guardas") && fi.name.equals("loteAberto"))) && !nulo && !n.startsWith("OrdenadaJogo")) {
                            abreLote.add(cn.name + "." + m.name + " -> " + fi.name);
                        }
                    }
                    if (!sombra && !ordenada) {
                        continue;
                    }
                    if ((op == Opcodes.PUTFIELD || op == Opcodes.PUTSTATIC) && !((org.objectweb.asm.tree.FieldInsnNode) i).owner.startsWith("hoshiestar/")) {
                        escritas.add(cn.name + "." + m.name + " -> " + ((org.objectweb.asm.tree.FieldInsnNode) i).owner + "." + ((org.objectweb.asm.tree.FieldInsnNode) i).name);
                    }
                    if (i instanceof MethodInsnNode) {
                        MethodInsnNode mi = (MethodInsnNode) i;
                        boolean jogo = mi.owner.startsWith("net/minecraft") || mi.owner.startsWith("cpw/") || mi.owner.startsWith("org/bukkit")
                                || mi.owner.startsWith("thermos/") || mi.owner.startsWith("io/github/crucible") || mi.owner.startsWith("org/spigotmc");
                        java.util.Set<String> lista = sombra ? LEITURAS : ORDENADA;
                        if (jogo && !lista.contains(mi.owner + "." + mi.name) && !(ordenada && LEITURAS.contains(mi.owner + "." + mi.name))) {
                            chamadas.add(cn.name + "." + m.name + " -> " + mi.owner + "." + mi.name);
                        }
                        if (mi.owner.equals("java/lang/reflect/Field") && mi.name.startsWith("set") && !mi.name.equals("setAccessible")) {
                            escritas.add(cn.name + "." + m.name + " -> Field." + mi.name);
                        }
                        if (mi.owner.equals("hoshiestar/paralelo/Lote") && mi.name.equals("adiar")) {
                            adiou = true;
                        }
                    }
                    // (5) GanchosAdiados: 'true' so depois de Lote.adiar
                    if (cn.name.equals("hoshiestar/paralelo/GanchosAdiados") && op == Opcodes.IRETURN && k > 0 && l.get(k - 1).getOpcode() == Opcodes.ICONST_1) {
                        adiadosVerdadeiro++;
                        if (!adiou) {
                            adiadosSemAdiar++;
                        }
                    }
                }
            }
        }
        v.igual(new ArrayList<String>(), escritas, "adaptadores do paralelo nao escrevem em campo do jogo nem de mod");
        v.igual(new ArrayList<String>(), chamadas, "adaptadores do modo sombra so leem o jogo; os do sombra_ordenada so chamam a lista revisada");
        v.igual(new ArrayList<String>(), abreLote, "so OrdenadaJogo abre um lote (loteDaVez e loteAberto)");
        v.sim(adiadosVerdadeiro >= 15 && adiadosSemAdiar == 0, "GanchosAdiados: cada 'true' vem depois de Lote.adiar (" + adiadosVerdadeiro + " retornos, " + adiadosSemAdiar + " sem adiar)");
        // GanchosEventos.eventoBukkit: so pode devolver verdadeiro depois de ler Guardas.loteAberto
        ClassNode ge = ler(build, "hoshiestar/paralelo/GanchosEventos");
        for (MethodNode m : ge.methods) {
            if (m.name.equals("eventoBukkit")) {
                boolean leu = false, ok = true;
                for (AbstractInsnNode i : reais(m)) {
                    if (i.getOpcode() == Opcodes.GETSTATIC && ((org.objectweb.asm.tree.FieldInsnNode) i).name.equals("loteAberto")) {
                        leu = true;
                    }
                    if (i.getOpcode() == Opcodes.IRETURN) {
                        AbstractInsnNode a = i.getPrevious();
                        while (a != null && a.getOpcode() < 0) {
                            a = a.getPrevious();
                        }
                        // passo 6: o retorno de eventoBukkitNaFase (so alcancado com a fase em RODANDO: conferido em guardasAtivas) tambem vale
                        if (a != null && a.getOpcode() != Opcodes.ICONST_0 && !leu && !chama(a, "hoshiestar/paralelo/GanchosEventos", "eventoBukkitNaFase")) {
                            ok = false;
                        }
                    }
                }
                v.sim(leu && ok, "GanchosEventos.eventoBukkit: retorno que nao e 'false' so depois de ler Guardas.loteAberto (ou no modo paralelo, com a fase rodando)");
            }
        }
    }

    static List<AbstractInsnNode> reais(MethodNode m) {
        List<AbstractInsnNode> l = new ArrayList<AbstractInsnNode>();
        for (AbstractInsnNode i : m.instructions.toArray()) {
            if (i.getOpcode() >= 0) {
                l.add(i);
            }
        }
        return l;
    }

    static boolean chama(AbstractInsnNode i, String owner, String nome) {
        return i instanceof MethodInsnNode && ((MethodInsnNode) i).owner.equals(owner) && ((MethodInsnNode) i).name.equals(nome);
    }

    /**
     * Passo 2: no MinecraftServer, toda chamada ao paralelo e ao {@code Congelar} (nada de Paralelo, Barreira...), e cada
     * chamada vem logo depois de um GETSTATIC {@code Congelar.TESTE} seguido de IFEQ (desligado = so o teste do campo).
     */
    static void congelar(Verifica v, File build) throws Exception {
        ClassNode ms = ler(build, "net/minecraft/server/MinecraftServer");
        int chamadas = 0, guardadas = 0, getstatics = 0;
        List<String> nomes = new ArrayList<String>();
        for (MethodNode m : ms.methods) {
            AbstractInsnNode ultimoTeste = null;
            for (AbstractInsnNode i : m.instructions.toArray()) {
                if (i.getOpcode() == Opcodes.GETSTATIC && ((org.objectweb.asm.tree.FieldInsnNode) i).owner.equals("hoshiestar/paralelo/Congelar")) {
                    org.objectweb.asm.tree.FieldInsnNode f = (org.objectweb.asm.tree.FieldInsnNode) i;
                    getstatics++;
                    v.sim(f.owner.equals("hoshiestar/paralelo/Congelar") && f.name.equals("TESTE"), "campo lido no MinecraftServer e Congelar.TESTE (" + f.owner + "." + f.name + ")");
                    AbstractInsnNode prox = i.getNext();
                    while (prox != null && prox.getOpcode() < 0) {
                        prox = prox.getNext();
                    }
                    v.sim(prox != null && prox.getOpcode() == Opcodes.IFEQ, "Congelar.TESTE seguido de IFEQ em " + m.name);
                    ultimoTeste = i;
                }
                if (i instanceof MethodInsnNode && ((MethodInsnNode) i).owner.equals("hoshiestar/paralelo/Congelar")) {
                    MethodInsnNode mi = (MethodInsnNode) i;
                    chamadas++;
                    nomes.add(m.name + "->" + mi.name);
                    v.sim(mi.owner.equals("hoshiestar/paralelo/Congelar"), "chamada do MinecraftServer ao paralelo e ao Congelar (" + mi.owner + ")");
                    if (m.name.equals("updateTimeLightAndEntities") || m.name.equals("func_71190_q")) {
                        if (ultimoTeste != null) {
                            guardadas++;
                        }
                    }
                }
            }
        }
        // antesDosMundos e congelado no laco (atras de TESTE); congeladoEm e alvo so dentro do salvamento (que so roda atras de TESTE)
        v.igual(2, getstatics, "dois testes de Congelar.TESTE no MinecraftServer (antes do laco dos mundos e dentro dele)");
        v.sim(chamadas == 4, "quatro chamadas ao Congelar no MinecraftServer: " + nomes);
        v.igual(2, guardadas, "as duas chamadas do tick vem depois de um teste de Congelar.TESTE");
    }

    private static void varrer(File d, String rel, List<String> citam) throws Exception {
        File[] fs = d.listFiles();
        if (fs == null) {
            return;
        }
        java.util.Arrays.sort(fs);
        for (File f : fs) {
            if (f.isDirectory()) {
                varrer(f, rel + "/" + f.getName(), citam);
            } else if (f.getName().endsWith(".class")
                    && new String(Files.readAllBytes(f.toPath()), LATIN1).contains("hoshiestar/paralelo")) {
                citam.add(rel + "/" + f.getName());
            }
        }
    }
}
