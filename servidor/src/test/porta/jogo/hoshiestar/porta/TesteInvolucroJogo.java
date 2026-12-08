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

import co.aikar.timings.NullTimingHandler;
import hoshiestar.config.HoshiestarConfig;
import hoshiestar.embutidos.Correcoes;
import hoshiestar.ponte21.JogoPorta;
import hoshiestar.ponte21.PortaPonte;
import hoshiestar.ponte21.Ticket;
import hoshiestar.teste.Verifica;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.AnvilChunkLoader;
import net.minecraft.world.gen.ChunkProviderServer;
import org.bukkit.craftbukkit.v1_7_R4.CraftWorld;
import org.bukkit.craftbukkit.v1_7_R4.util.LongHash;

import java.io.File;
import java.lang.reflect.Field;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Degrau C, passo 5: os INVOLUCROS REAIS ({@code ChunkProviderServer.loadChunk(II,Runnable)} e
 * {@code CraftWorld.loadChunk(x, z, false)}, as classes compiladas pelo build rapido com as linhas {@code // Hoshiestar}) contra
 * uma porta falsa que devolve o bilhete que o teste manda. Sem servidor: os objetos do jogo nascem por
 * {@code Unsafe.allocateInstance} (como em {@code TesteAdiadosJogo}). Prova:
 * <ul>
 * <li>regra I14 (decisao 66e): bilhete de volta ({@code releia}) com o chunk ja no mapa: o involucro RELE o mapa, usa esse
 * objeto, nao carrega e nao publica de novo; vale no caminho do disco (CPS, onde o {@code originalLoadChunk} nao salvaria) e em
 * {@code CraftWorld.loadChunk}; a saida do bilhete roda uma vez;</li>
 * <li>ENTREGUE/DEVOLVER devolvem o objeto, CANCELADO devolve null sem rodar o {@code Runnable}; o pedido assincrono passa o
 * {@code Runnable} e {@code sincrona == false};</li>
 * <li>try/finally: o bilhete vai a {@code saida} uma vez, tambem quando a carga lanca;</li>
 * <li>ordem: entrada, depois (se carrega) o comeco do corpo; desligado: nenhum gancho roda e o comportamento e o de hoje.</li>
 * </ul>
 * {@code TesteInvolucroJogo <ligado|desligado> <pasta>}; o hoshiestar.yml da pasta de trabalho da o valor de {@code Porta.LIGADO}.
 */
public final class TesteInvolucroJogo {

    static final Charset UTF8 = Charset.forName("UTF-8");
    static Verifica v;
    static final sun.misc.Unsafe U;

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
        } else if (f.getType() == boolean.class) {
            U.putBoolean(o, off, (Boolean) val);
        } else {
            U.putObject(o, off, val);
        }
    }

    /** Loader que diz "o chunk esta no disco" (para o caminho do disco do CPS). */
    public static class LoaderFalso extends AnvilChunkLoader {
        public LoaderFalso() {
            super(null);
        }

        @Override
        public boolean chunkExists(World w, int x, int z) {
            return true;
        }
    }

    static final class JogoFalso implements JogoPorta {
        @Override
        public Thread threadPrincipal() {
            return Thread.currentThread();
        }

        @Override
        public Object gerenciadorDePlugins() {
            return null;
        }

        @Override
        public void guardaB(Object mundo) {
        }

        @Override
        public Object carregarNaPrincipal(Object mundo, int x, int z) {
            return null;
        }

        @Override
        public int dimensao(Object mundo) {
            return 0;
        }

        @Override
        public String nomeDoMundo(Object mundo) {
            return "jogo";
        }

        @Override
        public void aviso(String texto, Throwable erro) {
        }
    }

    /** A porta falsa: o que o teste manda no proximo {@code entrada}, e o que foi chamado. */
    static final class PortaFalsa implements PortaPonte {
        final List<String> chamadas = new ArrayList<String>();
        int acao = Ticket.EXECUTAR;
        boolean releia;
        Object objeto;
        /** Roda dentro de {@code entrada} (a principal carrega X enquanto a thread espera). */
        Runnable efeito;
        boolean ultimaSincrona;
        Object ultimoRunnable;

        void zerar() {
            chamadas.clear();
            acao = Ticket.EXECUTAR;
            releia = false;
            objeto = null;
            efeito = null;
        }

        @Override
        public void iniciar(JogoPorta jogo) {
        }

        @Override
        public Object novoMundo(String nome, String modo, long a, long p, long r, boolean t, boolean g, boolean e, Object mundoDoJogo) {
            return "mundo-falso";
        }

        @Override
        public boolean removerMundo(Object mundo) {
            return true;
        }

        @Override
        public Ticket entrada(Object mundo, int x, int z, boolean sincrona, Object runnable) {
            chamadas.add("entrada(" + x + "," + z + ")");
            ultimaSincrona = sincrona;
            ultimoRunnable = runnable;
            if (efeito != null) {
                efeito.run();
            }
            Ticket t = new Ticket();
            t.mundo = mundo;
            t.acao = acao;
            t.releia = releia;
            t.objeto = objeto;
            return t;
        }

        @Override
        public Ticket corpo(Object mundo, Ticket t, int x, int z, Object objeto, int lugar) {
            chamadas.add("corpo(" + x + "," + z + ",lugar=" + lugar + ")");
            return t != null ? t : new Ticket();
        }

        @Override
        public void saida(Ticket t) {
            chamadas.add("saida");
        }

        @Override
        public void objetoMontado(Object mundo, int x, int z, Object objeto) {
            chamadas.add("objetoMontado");
        }

        @Override
        public void vaiPublicar(Object mundo, int x, int z, boolean ocupadaPorOutro) {
            chamadas.add("vaiPublicar");
        }

        @Override
        public void pronto(Object mundo, int x, int z) {
            chamadas.add("pronto");
        }

        @Override
        public void descarregando(Object mundo, int x, int z) {
            chamadas.add("descarregando");
        }

        @Override
        public void fora(Object mundo, int x, int z) {
            chamadas.add("fora");
        }

        @Override
        public int cancelar(Object mundo, int x, int z, Object runnable) {
            return 0;
        }

        @Override
        public boolean emDescarga(Object mundo, int x, int z) {
            return false;
        }

        @Override
        public List<String> estado() {
            return Collections.emptyList();
        }

        @Override
        public List<String> pilhas(int n) {
            return Collections.emptyList();
        }

        @Override
        public List<String> quem(int x, int z) {
            return Collections.emptyList();
        }

        @Override
        public long contador(Object mundo, String nome) {
            return 0;
        }
    }

    static WorldServer ws;
    static ChunkProviderServer cps;
    static CraftWorld cw;
    static PortaFalsa porta = new PortaFalsa();

    static void montar() throws Exception {
        ws = cru(WorldServer.class);
        cps = cru(ChunkProviderServer.class);
        thermos.wrapper.ChunkBlockHashMap mapa = new thermos.wrapper.ChunkBlockHashMap();
        por(cps, "loadedChunkHashMap_KC", new thermos.wrapper.VanillaChunkHashMap(mapa));
        por(cps, "chunksToUnload", new org.bukkit.craftbukkit.v1_7_R4.util.LongHashSet());
        por(cps, "worldObj", ws);
        por(ws, "theChunkProviderServer", cps);
        por(ws, "chunkProvider", cps);
        co.aikar.timings.WorldTimingsHandler h = cru(co.aikar.timings.WorldTimingsHandler.class);
        por(h, "syncChunkLoadTimer", NullTimingHandler.NULL);
        por(ws, "timings", h);
        cw = cru(CraftWorld.class);
        por(cw, "world", ws);
    }

    static Chunk novoChunk(int x, int z) throws Exception {
        Chunk c = cru(Chunk.class);
        por(c, "xPosition", x);
        por(c, "zPosition", z);
        return c;
    }

    static void noMapa(Chunk c) {
        cps.loadedChunkHashMap_KC.add(LongHash.toLong(c.xPosition, c.zPosition), c);
    }

    static Chunk doMapa(int x, int z) {
        return cps.loadedChunkHashMap_KC.rawThermos().get(x, z);
    }

    /** Roda o involucro; se lancar, registra como FALHA de assercao (a mutacao do I14 deve ser pega por uma asserção clara, nao por um NPE solto). */
    static Chunk carregar(String o, int x, int z, Runnable r) {
        try {
            return cps.loadChunk(x, z, r);
        } catch (Throwable t) {
            v.sim(false, o + ": CPS.loadChunk lancou " + t + " (o involucro nao devia carregar: devia reler o mapa e devolver o objeto que la esta)");
            return null;
        }
    }

    static boolean carregarCw(String o, int x, int z) {
        try {
            return cw.loadChunk(x, z, false);
        } catch (Throwable t) {
            v.sim(false, o + ": CraftWorld.loadChunk lancou " + t + " (devia reler o mapa e nao carregar)");
            return false;
        }
    }

    static String lista() {
        return porta.chamadas.toString();
    }

    public static void main(String[] args) throws Exception {
        boolean ligado = args[0].equals("ligado");
        v = new Verifica("TesteInvolucroJogo " + args[0]);
        try {
            Files.write(new File("hoshiestar.yml").toPath(), ("porta:\n  ligado: " + ligado + "\nj21:\n  ligado: true\n").getBytes(UTF8));
            HoshiestarConfig cfg = HoshiestarConfig.carregarPadrao();
            v.igual(ligado, Porta.LIGADO, "o hoshiestar.yml deu o Porta.LIGADO esperado");
            RegistroPorta.registrar(cfg, Correcoes.novoParaTeste());
            GanchosPorta.instalarParaTeste(new JogoFalso(), porta);
            montar();
            if (ligado) {
                ligado();
            } else {
                desligado();
            }
        } catch (Throwable t) {
            v.erro("excecao no teste", t);
        }
        v.fim();
    }

    static void desligado() throws Exception {
        v.sim(!Porta.LIGADO, "desligado: Porta.LIGADO falso");
        // chunk presente: comportamento de hoje, nenhuma chamada a porta
        Chunk c = novoChunk(1, 1);
        noMapa(c);
        porta.zerar();
        v.sim(cps.loadChunk(1, 1, null) == c, "desligado: chunk presente e devolvido");
        v.sim(cw.loadChunk(1, 1, false), "desligado: CraftWorld.loadChunk com o chunk presente devolve true");
        // chunk ausente, sem loader: o original quebra (campos nao montados); a porta nao pode ter sido tocada
        Throwable erro = null;
        try {
            cps.loadChunk(2, 2, null);
        } catch (Throwable t) {
            erro = t;
        }
        v.sim(erro instanceof NullPointerException, "desligado: chunk ausente segue o caminho original (aqui um NullPointerException do campo nao montado): " + erro);
        v.sim(porta.chamadas.isEmpty(), "desligado: nenhum gancho da porta rodou: " + lista());
        v.igual(0, GanchosPorta.mundosConhecidos(), "desligado: nenhum mundo na porta");
    }

    static void ligado() throws Exception {
        v.sim(Porta.LIGADO && !Porta.naoLiga(), "ligado: Porta.LIGADO e a porta liga (registro feito, pacote 65 presente)");

        // ---- I14 no caminho do DISCO do CPS: o loader diz "no disco"; a volta (releia) acha o chunk no mapa
        por(cps, "currentChunkLoader", cru(LoaderFalso.class));
        final Chunk ja = novoChunk(5, 5);
        porta.zerar();
        porta.releia = true;
        porta.efeito = new Runnable() {
            @Override
            public void run() {
                noMapa(ja); // a principal carregou X enquanto a thread esperava
            }
        };
        Chunk r = carregar("(I14, CPS, disco)", 5, 5, null);
        v.sim(r == ja, "(I14, CPS, disco) a volta rele o mapa e devolve o objeto que la esta (nao carrega, nao publica de novo)");
        v.igual("[entrada(5,5), saida]", lista(), "(I14, CPS) so entrada e saida: nenhum corpo comecou, saida uma vez");
        v.sim(doMapa(5, 5) == ja, "(I14, CPS) o mapa continua com o mesmo objeto");

        // mesmo com Runnable (CPS:207-213): o Runnable roda uma vez
        final Chunk ja2 = novoChunk(6, 6);
        porta.zerar();
        porta.releia = true;
        porta.efeito = new Runnable() {
            @Override
            public void run() {
                noMapa(ja2);
            }
        };
        final AtomicInteger roda = new AtomicInteger();
        Runnable rr = new Runnable() {
            @Override
            public void run() {
                roda.incrementAndGet();
            }
        };
        Chunk r2 = carregar("(I14, CPS, Runnable)", 6, 6, rr);
        v.sim(r2 == ja2 && roda.get() == 1, "(I14, CPS, Runnable) devolve o do mapa e roda o Runnable uma vez: " + roda.get());
        v.sim(!porta.ultimaSincrona && porta.ultimoRunnable == rr, "(pedido assincrono) chunk no disco com Runnable: sincrona=false e o Runnable e o mesmo objeto");

        // ---- ENTREGUE / DEVOLVER / CANCELADO
        Chunk ent = novoChunk(7, 7);
        porta.zerar();
        porta.acao = Ticket.ENTREGUE;
        porta.objeto = ent;
        roda.set(0);
        Chunk r3 = cps.loadChunk(7, 7, rr);
        v.sim(r3 == ent && roda.get() == 1 && lista().equals("[entrada(7,7), saida]"), "(ENTREGUE) devolve o objeto da principal, roda o Runnable, nao carrega: " + lista());
        porta.zerar();
        porta.acao = Ticket.DEVOLVER;
        porta.objeto = ent;
        v.sim(cps.loadChunk(8, 8, null) == ent, "(DEVOLVER) devolve o objeto em construcao");
        porta.zerar();
        porta.acao = Ticket.CANCELADO;
        roda.set(0);
        Chunk r4 = cps.loadChunk(9, 9, rr);
        v.sim(r4 == null && roda.get() == 0 && lista().equals("[entrada(9,9), saida]"), "(CANCELADO) devolve null, nao roda o Runnable, a saida roda: " + lista());
        porta.zerar();
        porta.acao = Ticket.DEVOLVER;
        porta.objeto = ent;
        cps.loadChunk(10, 10, null);
        v.sim(porta.ultimaSincrona && porta.ultimoRunnable == null, "(pedido sincrono) sem Runnable: sincrona=true");

        // ---- try/finally e ordem: carrega (EXECUTAR), o corpo comeca e a carga lanca: a saida roda uma vez
        por(cps, "currentChunkLoader", null);
        porta.zerar();
        Throwable erro = null;
        try {
            cps.loadChunk(11, 11, null); // sem loader: originalLoadChunk; o jogo nao esta montado, entao lanca
        } catch (Throwable t) {
            erro = t;
        }
        v.sim(erro instanceof NullPointerException, "(finally) a carga lancou (jogo nao montado): " + erro);
        v.igual("[entrada(11,11), corpo(11,11,lugar=1), saida]", lista(), "(finally) ordem: entrada, comeco do corpo (ORIGINAL), saida mesmo com a excecao");

        // ---- CraftWorld.loadChunk(x, z, false): involucro de CW
        porta.zerar();
        final Chunk cwChunk = novoChunk(20, 20);
        porta.releia = true;
        porta.efeito = new Runnable() {
            @Override
            public void run() {
                noMapa(cwChunk);
            }
        };
        boolean ok = carregarCw("(I14, CW)", 20, 20);
        v.sim(ok && doMapa(20, 20) == cwChunk, "(I14, CW) a volta rele o mapa e nao carrega: devolve true com o objeto que la esta");
        v.igual("[entrada(20,20), saida]", lista(), "(I14, CW) so entrada e saida: o corpo nao comecou");
        porta.zerar();
        boolean ok2 = cw.loadChunk(21, 21, false); // sem loader: safeLoadChunk devolve null; nada a publicar
        v.sim(!ok2, "(CW) chunk que nao esta no disco: false, como hoje");
        v.igual("[entrada(21,21), corpo(21,21,lugar=2), saida]", lista(), "(CW) ordem: entrada, corpo (LUGAR_CW) antes de safeLoadChunk, saida");
        v.sim(porta.ultimaSincrona, "(CW) o pedido e sincrono");
        porta.zerar();
        porta.acao = Ticket.ENTREGUE;
        Chunk ent2 = novoChunk(22, 22);
        porta.objeto = ent2;
        v.sim(cw.loadChunk(22, 22, false) && lista().equals("[entrada(22,22), saida]"), "(ENTREGUE, CW) usa o objeto da principal e nao carrega: " + lista());
        porta.zerar();
    }
}
