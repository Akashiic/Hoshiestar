/*
 * Hoshiestar: servidor hibrido Forge + Bukkit para Minecraft 1.7.10, fork do Crucible.
 */
package net.minecraftforge.common.chunkio;

import hoshiestar.config.HoshiestarConfig;
import hoshiestar.embutidos.Correcoes;
import hoshiestar.j21.porta.PontePortaImpl;
import hoshiestar.j21.porta.PortaMundo;
import hoshiestar.ponte21.JogoPorta;
import hoshiestar.ponte21.PortaPonte;
import hoshiestar.ponte21.Ticket;
import hoshiestar.porta.GanchosPorta;
import hoshiestar.porta.Porta;
import hoshiestar.porta.RegistroPorta;
import hoshiestar.teste.Verifica;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.AnvilChunkLoader;
import net.minecraft.world.gen.ChunkProviderServer;
import org.bukkit.craftbukkit.v1_7_R4.CraftWorld;

import java.io.File;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Degrau C, passo 5 (rodada 2): os tres INVOLUCROS REAIS ({@code CPS.loadChunk}, {@code CraftWorld.loadChunk(x, z, false)},
 * {@code ChunkIOProvider.callStage2}, as classes do build com as linhas {@code // Hoshiestar}) contra o NUCLEO REAL (a fachada
 * {@code PontePortaImpl}), sem servidor. Fica no pacote {@code net.minecraftforge.common.chunkio} porque {@code QueuedChunk} e do
 * pacote. Prova: depois de cada involucro (com carga que lanca e, na etapa 2, tambem com carga que termina) o registro da porta e a
 * pilha da thread estao vazios (o {@code finally} tirou a entrada), e a etapa 2 que termina conta "vai publicar" e "pronto".
 * {@code TesteEtapa2Real <pasta de trabalho>}.
 */
public final class TesteEtapa2Real {
    static final sun.misc.Unsafe U;
    static Verifica v;

    static {
        try {
            Field fu = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            fu.setAccessible(true);
            U = (sun.misc.Unsafe) fu.get(null);
        } catch (Exception e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    @SuppressWarnings("unchecked")
    static <T> T cru(Class<T> c) throws Exception {
        return (T) U.allocateInstance(c);
    }

    static Field campo(Class<?> c, String n) throws Exception {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            try {
                Field f = k.getDeclaredField(n);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException e) {
                // sobe
            }
        }
        throw new NoSuchFieldException(c + "." + n);
    }

    static void por(Object o, String n, Object val) throws Exception {
        Field f = campo(o.getClass(), n);
        long off = U.objectFieldOffset(f);
        if (f.getType() == int.class) {
            U.putInt(o, off, (Integer) val);
        } else if (f.getType() == long.class) {
            U.putLong(o, off, (Long) val);
        } else if (f.getType() == boolean.class) {
            U.putBoolean(o, off, (Boolean) val);
        } else {
            U.putObject(o, off, val);
        }
    }

    static final class Jogo implements JogoPorta {
        final Thread principal = Thread.currentThread();

        public Thread threadPrincipal() {
            return principal;
        }

        public Object gerenciadorDePlugins() {
            return null;
        }

        public void guardaB(Object mundo) {
        }

        public Object carregarNaPrincipal(Object mundo, int x, int z) {
            return null;
        }

        public int dimensao(Object mundo) {
            return 0;
        }

        public String nomeDoMundo(Object mundo) {
            return "jogo";
        }

        public void aviso(String texto, Throwable erro) {
        }
    }

    /** A fachada real por tras, anotando a ordem das chamadas dos ganchos (o teste confere a ordem da etapa 2). */
    static final class Registro implements PortaPonte {
        final PontePortaImpl real;
        final List<String> log = new CopyOnWriteArrayList<String>();

        Registro(PontePortaImpl real) {
            this.real = real;
        }

        public void iniciar(JogoPorta jogo) { real.iniciar(jogo); }
        public Object novoMundo(String nome, String modo, long a, long p, long r, boolean t, boolean g, boolean e, Object w) { return real.novoMundo(nome, modo, a, p, r, t, g, e, w); }
        public boolean removerMundo(Object mundo) { return real.removerMundo(mundo); }
        public Ticket entrada(Object mundo, int x, int z, boolean s, Object r) { log.add("entrada"); return real.entrada(mundo, x, z, s, r); }
        public Ticket corpo(Object mundo, Ticket t, int x, int z, Object o, int lugar) { log.add("corpo" + lugar); return real.corpo(mundo, t, x, z, o, lugar); }
        public void saida(Ticket t) { log.add("saida"); real.saida(t); }
        public void objetoMontado(Object mundo, int x, int z, Object o) { real.objetoMontado(mundo, x, z, o); }
        public void vaiPublicar(Object mundo, int x, int z, boolean oc) { log.add("vaiPublicar" + (oc ? "+" : "")); real.vaiPublicar(mundo, x, z, oc); }
        public void pronto(Object mundo, int x, int z) { log.add("pronto"); real.pronto(mundo, x, z); }
        public void descarregando(Object mundo, int x, int z) { real.descarregando(mundo, x, z); }
        public void fora(Object mundo, int x, int z) { real.fora(mundo, x, z); }
        public int cancelar(Object mundo, int x, int z, Object r) { return real.cancelar(mundo, x, z, r); }
        public boolean emDescarga(Object mundo, int x, int z) { return real.emDescarga(mundo, x, z); }
        public List<String> estado() { return real.estado(); }
        public List<String> pilhas(int n) { return real.pilhas(n); }
        public List<String> quem(int x, int z) { return real.quem(x, z); }
        public long contador(Object mundo, String nome) { return real.contador(mundo, nome); }
    }

    /** Chunk que nao faz o que exige o mundo de verdade (a etapa 2 chama estes dois). */
    public static class ChunkFalso extends Chunk {
        public ChunkFalso() {
            super(null, 0, 0);
        }

        @Override
        public void onChunkLoad() {
        }

        @Override
        public void populateChunk(net.minecraft.world.chunk.IChunkProvider a, net.minecraft.world.chunk.IChunkProvider b, int x, int z) {
        }
    }

    /** Loader cujo loadEntities nao faz nada (a etapa 2 que termina). */
    public static class LoaderQuieto extends AnvilChunkLoader {
        public LoaderQuieto() {
            super(null);
        }

        @Override
        public void loadEntities(World w, net.minecraft.nbt.NBTTagCompound c, Chunk ch) {
        }
    }

    static void por(boolean ok, String nome, String det) {
        v.sim(ok, nome + "  [" + det + "]");
    }

    public static void main(String[] args) throws Exception {
        v = new Verifica("TesteEtapa2Real");
        try {
            executar();
        } catch (Throwable t) {
            v.erro("excecao no teste", t);
        }
        v.fim();
    }

    static void executar() throws Exception {
        Files.write(new File("hoshiestar.yml").toPath(), "porta:\n  ligado: true\nj21:\n  ligado: true\n".getBytes("UTF-8"));
        HoshiestarConfig cfg = HoshiestarConfig.carregarPadrao();
        RegistroPorta.registrar(cfg, Correcoes.novoParaTeste());
        PontePortaImpl real = new PontePortaImpl();
        Registro reg = new Registro(real);
        GanchosPorta.instalarParaTeste(new Jogo(), reg);
        v.sim(Porta.LIGADO && !Porta.naoLiga(), "a porta liga");

        WorldServer ws = cru(WorldServer.class);
        ChunkProviderServer cps = cru(ChunkProviderServer.class);
        por(cps, "loadedChunkHashMap_KC", new thermos.wrapper.VanillaChunkHashMap(new thermos.wrapper.ChunkBlockHashMap()));
        por(cps, "chunksToUnload", new org.bukkit.craftbukkit.v1_7_R4.util.LongHashSet());
        por(cps, "worldObj", ws);
        por(cps, "loadedChunks", new java.util.ArrayList<Object>());
        por(ws, "theChunkProviderServer", cps);
        por(ws, "chunkProvider", cps);
        por(ws, "worldInfo", cru(net.minecraft.world.storage.WorldInfo.class));
        co.aikar.timings.WorldTimingsHandler h = cru(co.aikar.timings.WorldTimingsHandler.class);
        por(h, "syncChunkLoadTimer", co.aikar.timings.NullTimingHandler.NULL);
        por(h, "syncChunkLoadStructuresTimer", co.aikar.timings.NullTimingHandler.NULL);
        por(ws, "timings", h);
        CraftWorld cw = cru(CraftWorld.class);
        por(cw, "world", ws);

        // 1. CPS.loadChunk, a carga lanca (jogo nao montado)
        Throwable e1 = null;
        try {
            cps.loadChunk(11, 11, null);
        } catch (Throwable t) {
            e1 = t;
        }
        PortaMundo m = real.portas().mundos().get(0);
        por(e1 != null && m.tamanhoRegistro() == 0 && m.pilhaDaThreadAtual() == 0, "CPS.loadChunk real + nucleo real, carga que lanca: registro e pilha vazios depois do finally",
            "lancou=" + e1 + " registro=" + m.tamanhoRegistro() + " pilha=" + m.pilhaDaThreadAtual());
        por(m.contadores().foto().getOrDefault("pedidos", 0L) >= 1, "CPS.loadChunk: o pedido foi contado", m.contadores().foto().toString());

        // 2. CIP.callStage2 como o tick assincrono chama (sem entrada do involucro), a etapa 2 lanca (loader null)
        ChunkIOProvider cip = new ChunkIOProvider();
        Chunk c = cru(ChunkFalso.class);
        por(c, "xPosition", 30);
        por(c, "zPosition", 30);
        Throwable e2 = null;
        try {
            cip.callStage2(new QueuedChunk(30, 30, null, ws, cps), c);
        } catch (Throwable t) {
            e2 = t;
        }
        por(e2 != null && m.tamanhoRegistro() == 0 && m.pilhaDaThreadAtual() == 0, "CIP.callStage2 real, etapa 2 que lanca: a entrada criada pelo corpo saiu no finally",
            "lancou=" + e2 + " registro=" + m.tamanhoRegistro() + " pilha=" + m.pilhaDaThreadAtual() + " entradas=" + m.entradas());
        for (int i = 0; i < 100; i++) {
            try {
                cip.callStage2(new QueuedChunk(40 + i, 0, null, ws, cps), c);
            } catch (Throwable t) {
                // esperado
            }
        }
        por(m.tamanhoRegistro() == 0 && m.pilhaDaThreadAtual() == 0, "100 x callStage2 que lanca: registro e pilha continuam vazios", "registro=" + m.tamanhoRegistro() + " pilha=" + m.pilhaDaThreadAtual());

        // 3. CIP.callStage2 que TERMINA, com OUTRO objeto ja no mapa da coordenada (publicacao por cima): a ordem dos ganchos e a contagem
        LoaderQuieto lq = cru(LoaderQuieto.class);
        QueuedChunk q = new QueuedChunk(50, 50, lq, ws, cps);
        q.compound = new net.minecraft.nbt.NBTTagCompound();
        Chunk velho = cru(ChunkFalso.class);
        por(velho, "xPosition", 50);
        por(velho, "zPosition", 50);
        cps.loadedChunkHashMap_KC.add(org.bukkit.craftbukkit.v1_7_R4.util.LongHash.toLong(50, 50), velho);
        Chunk ok = cru(ChunkFalso.class);
        por(ok, "xPosition", 50);
        por(ok, "zPosition", 50);
        long porCimaAntes = m.contadores().foto().getOrDefault("publicacao_por_cima", 0L);
        reg.log.clear();
        Throwable e3 = null;
        try {
            cip.callStage2(q, ok);
        } catch (Throwable t) {
            e3 = t;
        }
        por(e3 == null, "CIP.callStage2 real que termina (etapa 2 completa)", "lancou=" + e3);
        por(reg.log.toString().equals("[corpo0, vaiPublicar+, pronto, saida]"), "callStage2: ordem etapa2 (corpo, lugar 0), vai publicar (ocupada por outro), pronto, saida do finally", reg.log.toString());
        por(m.contadores().foto().getOrDefault("publicacao_por_cima", 0L) == porCimaAntes + 1, "callStage2 por cima de outro objeto: a publicacao por cima foi contada", m.contadores().foto().toString());
        por(cps.loadedChunkHashMap_KC.rawThermos().get(50, 50) == ok, "callStage2 publicou o chunk no mapa", "mapa=" + cps.loadedChunkHashMap_KC.rawThermos().get(50, 50));
        por(m.tamanhoRegistro() == 0 && m.pilhaDaThreadAtual() == 0, "callStage2 que termina: registro e pilha vazios (a saida do finally rodou)", "registro=" + m.tamanhoRegistro() + " pilha=" + m.pilhaDaThreadAtual() + " entradas=" + m.entradas());
        // 4. CW.loadChunk(x, z, false): chunk fora do disco -> false; registro e pilha vazios
        boolean r3 = cw.loadChunk(21, 21, false);
        por(!r3 && m.tamanhoRegistro() == 0 && m.pilhaDaThreadAtual() == 0, "CW.loadChunk real + nucleo real, chunk fora do disco: false, registro e pilha vazios",
            "registro=" + m.tamanhoRegistro() + " pilha=" + m.pilhaDaThreadAtual());

        // 5. chunk == null (a leitura falhou): nenhum gancho nosso roda (volta a carga normal, que passa por originalLoadChunk)
        reg.log.clear();
        try {
            cip.callStage2(new QueuedChunk(51, 51, lq, ws, cps), null);
        } catch (Throwable t) {
            // originalLoadChunk com o jogo nao montado lanca
        }
        por(!reg.log.contains("corpo0") && !reg.log.contains("vaiPublicar") && !reg.log.contains("pronto"), "callStage2 com chunk null: nenhum gancho da etapa 2 (o ramo e o do originalLoadChunk)", reg.log.toString());
    }

}
