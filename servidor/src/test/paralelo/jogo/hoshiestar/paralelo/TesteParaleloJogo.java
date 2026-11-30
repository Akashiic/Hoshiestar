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
import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.ChunkPosition;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.gen.ChunkProviderServer;
import net.minecraft.world.storage.WorldInfo;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.plugin.EventExecutor;
import org.bukkit.plugin.RegisteredListener;
import org.bukkit.plugin.SimplePluginManager;

import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.TreeSet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static hoshiestar.paralelo.ApoioJogo.REG;
import static hoshiestar.paralelo.ApoioJogo.campo;
import static hoshiestar.paralelo.ApoioJogo.cru;
import static hoshiestar.paralelo.ApoioJogo.por;

/**
 * Passo 6: o modo {@code paralelo} de ponta a ponta nas classes REAIS do build rapido, sem subir o servidor: despacho,
 * threads de regiao ticando os lotes, pontos adiados anotados no lote da propria thread, pedidos delegados pelos metodos
 * de verdade do jogo ({@code markTileEntityChunkModified}, {@code getTileEntity}, {@code callEvent}, {@code EventBus.post},
 * sorteio no {@code world.rand}, {@code loadChunk}), a politica {@code parar} que nunca some (revisao 2 do passo 4, n1,
 * nos dois modos), os {@code injetar} de teste e a regra de parada. Da revisao do passo 6: o reinicio pelo script chamado
 * pela thread do vigia do Spigot (I1), a parada com a thread do servidor presa numa operacao delegada e o
 * {@code SimplePluginManager.disablePlugins()} de verdade (I2), e o diagnostico das tres guardas com a fase fechada (m1).
 *
 * <p>Precisa do hoshiestar.yml da pasta de trabalho com paralelo.ligado e de {@code -Dhoshiestar.paralelo.teste=true}.
 */
public final class TesteParaleloJogo {

    static Verifica v;
    static WorldServer ws;
    static CpsP cps;
    static thermos.wrapper.ChunkBlockHashMap mapa;
    static SimplePluginManager spm;
    static Thread servidor;
    static Block bloco;
    static Field fMundoDaFase, fMundo;

    interface Acao {
        void rodar(Tile t) throws Throwable;
    }

    /** Tile do teste. */
    public static class Tile extends TileEntity {
        public String nome;
        public int regiao;
        public final AtomicInteger ticks = new AtomicInteger();
        public volatile Thread ticouEm;
        public volatile Acao acao;
        /** O contexto visto de dentro do tick. */
        public volatile int faseNoTick = -1, regiaoDoLoteDaThread = -9, regiaoAbertaDoServidor = -9;
        public volatile boolean loteDoServidorNulo, tileDoServidorNulo;

        @Override
        public void updateEntity() {
            ticks.incrementAndGet();
            ticouEm = Thread.currentThread();
            faseNoTick = Guardas.fase;
            Lote l = FaseParalela.atual == null ? null : FaseParalela.atual.loteDaThread();
            regiaoDoLoteDaThread = l == null ? -1 : l.regiao;
            regiaoAbertaDoServidor = Guardas.regiaoAberta;
            loteDoServidorNulo = GanchosParalelo.loteDaVez == null;
            tileDoServidorNulo = Registro.tileDaVez == null;
            Acao a = acao;
            if (a != null) {
                try {
                    a.rodar(this);
                } catch (RuntimeException e) {
                    throw e;
                } catch (Error e) {
                    throw e;
                } catch (Throwable t) {
                    throw new RuntimeException(t);
                }
            }
        }
    }

    /** Excecao de mod com o {@code toString} e o {@code getMessage} quebrados (revisao 2 do passo 4, n1). */
    public static class ExcecaoQuebrada extends RuntimeException {
        private static final long serialVersionUID = 1L;

        @Override
        public String toString() {
            throw new IllegalStateException("toString da excecao do mod lancou");
        }

        @Override
        public String getMessage() {
            throw new IllegalStateException("getMessage da excecao do mod lancou");
        }
    }

    /** Provedor de chunks que anota quem pediu cada carga (a carga de verdade nao roda fora do jogo). */
    public static class CpsP extends ChunkProviderServer {
        public final List<String> cargas = Collections.synchronizedList(new ArrayList<String>());
        public volatile Chunk devolver;

        public CpsP() {
            super(null, null, null); // nunca chamado: o teste cria sem construtor
        }

        @Override
        public Chunk loadChunk(int x, int z, Runnable r) {
            // o patch do loadChunk de verdade fica ANTES deste corpo; aqui o teste faz o papel do "corpo original"
            cargas.add(x + "," + z + " por " + Thread.currentThread().getName());
            return devolver;
        }
    }

    static int x(int regiao, int k) {
        return regiao * 256 + 16 + 2 * k;
    }

    /**
     * Revisao final do passo 9, I1: bloco cujo {@code getMaterial} (chamado pelo {@code WorldServer.func_147446_b} de verdade
     * DEPOIS da guarda e ANTES de por o tick na fila) segura a thread {@link #segurarEm} ate {@link #soltar}. Assim a escrita
     * de uma thread de fora que ja passou pela guarda cai exatamente onde o teste quer.
     */
    public static class BlocoQueSegura extends Block {
        static volatile Thread segurarEm;
        static volatile CountDownLatch entrou, soltar;

        protected BlocoQueSegura() {
            super(null); // nunca chamado: o teste cria sem construtor
        }

        @Override
        public Material getMaterial() {
            if (Thread.currentThread() == segurarEm) {
                entrou.countDown();
                try {
                    soltar.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            return null;
        }
    }

    static Tile tile(String nome, int regiao, int k) throws Exception {
        Tile t = cru(Tile.class);
        por(t, "ticks", new AtomicInteger());
        t.nome = nome;
        t.regiao = regiao;
        t.xCoord = x(regiao, k);
        t.yCoord = 4;
        t.zCoord = 8;
        t.setWorldObj(ws);
        chunk(t.xCoord >> 4, 0).chunkTileEntityMap.put(new ChunkPosition(t.xCoord & 15, 4, 8), t);
        return t;
    }

    static Chunk chunk(int cx, int cz) throws Exception {
        Chunk c = mapa.get(cx, cz);
        if (c == null) {
            c = cru(Chunk.class);
            por(c, "xPosition", cx);
            por(c, "zPosition", cz);
            c.chunkTileEntityMap = new HashMap<Object, Object>();
            mapa.put(c);
        }
        return c;
    }

    static final FaseParalela.Regioes REGIOES = new FaseParalela.Regioes() {
        @Override
        public int regiaoDaSecao(int secX, int secZ) {
            return secZ == 0 && secX >= 0 && secX < 8 ? secX : -1;
        }
    };

    static void montar() throws Exception {
        ws = cru(WorldServer.class);
        cps = cru(CpsP.class);
        por(cps, "cargas", Collections.synchronizedList(new ArrayList<String>()));
        bloco = cru(Block.class);
        mapa = new thermos.wrapper.ChunkBlockHashMap();
        por(ws, "worldAccesses", new ArrayList<Object>(Arrays.asList(ApoioJogo.ACESSO)));
        por(ws, "loadedTileEntityList", new ArrayList<Object>());
        por(ws, "loadedEntityList", new ArrayList<Object>());
        por(ws, "isRemote", false);
        por(ws, "worldInfo", cru(WorldInfo.class));
        Object holder = cru(campo(WorldServer.class, "worldChangeHolder").getType());
        por(holder, "world", ws);
        por(ws, "worldChangeHolder", holder);
        Class<?> lista = Class.forName("net.minecraft.world.WorldServer$ServerBlockEventList");
        Constructor<?> k = lista.getDeclaredConstructor(Object.class);
        k.setAccessible(true);
        Object arr = Array.newInstance(lista, 2);
        Array.set(arr, 0, k.newInstance((Object) null));
        Array.set(arr, 1, k.newInstance((Object) null));
        por(ws, "field_147490_S", arr);
        por(ws, "blockEventCacheIndex", 0);
        por(ws, "pendingTickListEntriesHashSet", Collections.synchronizedSet(new LinkedHashSet<Object>()));
        por(ws, "pendingTickListEntriesTreeSet", new TreeSet<Object>());
        por(ws, "rand", new thermos.thermite.ThermiteRandom(42L));
        por(cps, "loadedChunkHashMap_KC", new thermos.wrapper.VanillaChunkHashMap(mapa));
        por(cps, "chunksToUnload", new org.bukkit.craftbukkit.v1_7_R4.util.LongHashSet());
        por(cps, "worldObj", ws);
        por(ws, "chunkProvider", cps);
        por(ws, "theChunkProviderServer", cps);
        // o Bukkit: um servidor falso cujo gerenciador de plugins e um SimplePluginManager de verdade
        spm = cru(SimplePluginManager.class);
        Object srv = Proxy.newProxyInstance(TesteParaleloJogo.class.getClassLoader(), new Class<?>[] {org.bukkit.Server.class}, new InvocationHandler() {
            @Override
            public Object invoke(Object p, Method m, Object[] a) {
                if (m.getName().equals("isPrimaryThread")) {
                    return Thread.currentThread() == servidor;
                }
                if (m.getName().equals("getPluginManager")) {
                    return spm;
                }
                if (m.getName().equals("getLogger")) {
                    return java.util.logging.Logger.getAnonymousLogger();
                }
                if (m.getReturnType() == String.class) {
                    return "teste";
                }
                return TesteAdiadosJogo.padrao(m.getReturnType());
            }
        });
        por(spm, "server", srv);
        org.bukkit.Bukkit.setServer((org.bukkit.Server) srv);
        TesteAdiadosJogo.EventoComOuvinte.HANDLERS.register(new RegisteredListener(new Listener() {
        }, new EventExecutor() {
            @Override
            public void execute(Listener l, Event e) {
                OUVINTE.set(Thread.currentThread());
                OUVINTE_SEGURA_MONITOR.set(Thread.holdsLock(spm) ? 1 : 0);
            }
        }, EventPriority.NORMAL, TesteAdiadosJogo.plugin(), false));
        fMundoDaFase = campo(ParaleloJogo.class, "mundoDaFase");
        fMundo = campo(GanchosParalelo.class, "mundo");
    }

    static final AtomicReference<Thread> OUVINTE = new AtomicReference<Thread>();
    static final AtomicInteger OUVINTE_SEGURA_MONITOR = new AtomicInteger(-1);

    /** O comeco do tick, como o {@code GanchosParalelo.abrir} deixa: fase MONTANDO, fase paralela aberta, lotes vazios. */
    static boolean abrir(boolean paralela) throws Exception {
        REG.clear();
        servidor = Thread.currentThread();
        Guardas.servidor = servidor;
        Guardas.fase = Guardas.MONTANDO;
        Guardas.regiaoAberta = -1;
        Guardas.randDoMundo = campo(WorldServer.class, "rand").get(ws);
        Registro.novoTick(8);
        OrdenadaJogo.paralela = false;
        boolean abriu = true;
        if (paralela) {
            fMundoDaFase.set(null, ws);
            abriu = ParaleloJogo.fase().abrir(ws, REGIOES, 0, true);
            OrdenadaJogo.paralela = abriu;
        }
        OrdenadaJogo.novoTick(8, 0);
        return abriu;
    }

    static RuntimeException tick(Tile... tiles) throws Exception {
        abrir(true);
        for (Tile t : tiles) {
            OrdenadaJogo.despachar(ws, t, t.regiao);
        }
        return OrdenadaJogo.fimDoLaco(ws);
    }

    static List<Pedido> pedidos() {
        Fase f = FaseParalela.atual.barreira().faseAtual();
        return f == null ? new ArrayList<Pedido>() : f.pedidos();
    }

    static FaseParalela.Delegada<?> delegada(int i) {
        return (FaseParalela.Delegada<?>) pedidos().get(i).op;
    }

    static boolean temNaCausa(Throwable t, String texto) {
        for (Throwable x = t; x != null; x = x.getCause()) {
            String m;
            try {
                m = String.valueOf(x.getMessage());
            } catch (Throwable q) {
                m = "";
            }
            if (m.contains(texto)) {
                return true;
            }
            if (x.getCause() == x) {
                break;
            }
        }
        return false;
    }

    public static void main(String[] args) throws Exception {
        ApoioJogo.carregarConfig();
        v = new Verifica("TesteParaleloJogo (Paralelo.LIGADO=" + Paralelo.LIGADO + ", teste=" + Congelar.TESTE + ")");
        v.sim(Paralelo.LIGADO, "o hoshiestar.yml da pasta de trabalho liga o paralelo (senao os patches nem chamam os ganchos)");
        v.sim(Congelar.TESTE, "rodando com -Dhoshiestar.paralelo.teste=true (os injetar e a conferencia de todas as leituras)");
        montar();
        Painel P = GanchosParalelo.PAINEL;
        try {
            basico(P);
            delegados(P);
            eventos();
            cargaDeChunk();
            escritaDeForaNaFase(P);
            pararNuncaSome(P);
            injetar();
            parada();
            diagnosticoComAFaseFechada();
            horaDeForaComAFaseFechada(P);
            abortadaComFotoQueFalha(P);
            reinicioPeloVigia();
            paradaComOperacaoDelegadaPresa();
        } catch (Throwable t) {
            v.erro("excecao no teste", t);
        }
        v.fim();
        System.exit(0); // as threads de regiao sao daemon; o proxy do Bukkit nao segura a JVM
    }

    /** 1. Lotes limpos: as threads de regiao ticam; os adiados vao para o lote da propria thread e a juncao os aplica. */
    static void basico(Painel P) throws Exception {
        Tile a1 = tile("a1", 1, 0), a2 = tile("a2", 1, 1), a3 = tile("a3", 1, 2), b1 = tile("b1", 2, 0), b2 = tile("b2", 2, 1);
        a1.acao = new Acao() {
            @Override
            public void rodar(Tile t) {
                t.getWorldObj().playRecord("som de " + t.nome, t.xCoord, t.yCoord, t.zCoord);
            }
        };
        b2.acao = new Acao() {
            @Override
            public void rodar(Tile t) {
                t.getWorldObj().addBlockEvent(t.xCoord, t.yCoord, t.zCoord, bloco, 1, 2);
                t.getWorldObj().playRecord("som de " + t.nome, t.xCoord, t.yCoord, t.zCoord);
            }
        };
        long em = P.errosNossos, fases = P.fasesParalelas;
        FaseParalela antes = FaseParalela.atual;
        long adiadosAntes = antes == null ? 0L : antes.adiadosNaFase();
        RuntimeException r = tick(a1, a2, a3, b1, b2);
        v.igual(adiadosAntes + 3L, FaseParalela.atual.adiadosNaFase(), "adiados: as tres operacoes (dois avisos e um evento de bloco) foram anotadas por threads de regiao, no lote delas");
        v.sim(r == null, "lotes limpos: sem crash (" + r + ")");
        boolean regiao = true, contexto = true;
        for (Tile t : new Tile[] {a1, a2, a3, b1, b2}) {
            regiao &= t.ticks.get() == 1 && t.ticouEm instanceof ThreadRegiao;
            contexto &= t.faseNoTick == Guardas.RODANDO && t.regiaoDoLoteDaThread == t.regiao && t.regiaoAbertaDoServidor == -1 && t.loteDoServidorNulo
                    && t.tileDoServidorNulo;
        }
        v.sim(regiao, "lotes limpos: cada tile ticou uma vez, numa thread de regiao");
        v.sim(contexto, "dentro do tile: fase RODANDO, o lote da thread e o da regiao do tile, e o contexto da thread do servidor esta vazio (nada compartilhado)");
        v.sim(a1.ticouEm.getName().startsWith("Hoshiestar Regiao #"), "o nome da thread de regiao (" + a1.ticouEm.getName() + ")");
        v.igual("[playRecord som de a1 " + a1.xCoord + ",4,8, playRecord som de b2 " + b2.xCoord + ",4,8]", REG.toString(),
                "adiados: os avisos ao cliente anotados nas threads de regiao sao aplicados na juncao, por chave de lote");
        Object[] ev = (Object[]) ApoioJogo.ler(ws, "field_147490_S");
        v.igual(1, ((List<?>) ev[0]).size(), "adiados: o evento de bloco anotado na thread de regiao entrou na fila do mundo na juncao");
        ((List<?>) ev[0]).clear();
        v.sim(Guardas.fase == Guardas.FECHADA && GanchosParalelo.loteDaVez == null && !Guardas.loteAberto, "depois da fase: FECHADA, nenhum lote aberto");
        v.igual(Fase.Estado.FECHADA, FaseParalela.atual.barreira().estado(), "depois da fase: a barreira voltou a FECHADA (a fase seguinte abre)");
        v.sim(P.errosNossos == em && P.fasesParalelas == fases + 1, "nenhum erro nosso; uma fase paralela contada");
        v.sim(FaseParalela.atual.monitor() == spm, "o monitor declarado nos pedidos e no portao e o SimplePluginManager do servidor (o do synchronized do callEvent)");
        // fase vazia: nenhum tile despachado
        long vazias = FaseParalela.atual.barreira().fasesVazias(), acordados = FaseParalela.atual.barreira().acordados();
        r = tick();
        v.sim(r == null && FaseParalela.atual.barreira().fasesVazias() == vazias + 1 && FaseParalela.atual.barreira().acordados() == acordados,
                "fase vazia: passa pela barreira sem acordar nenhuma thread de regiao");
        // guardas fora da fase: sempre falso (o metodo original roda ali)
        Guardas.fase = Guardas.FECHADA;
        v.sim(!GanchosParalelo.escreverBloco(ws, x(2, 0), 8) && !GanchosParalelo.lerBloco(ws, x(2, 0), 8) && !GanchosParalelo.salvarTudo()
                && !GanchosEventos.eventoForge() && !GanchosEventos.pacote(), "fora da fase toda guarda devolve falso");
    }

    /** 2. Operacao fora do dono, pelos metodos do jogo: roda na thread do servidor; o resultado volta para a thread de regiao. */
    static void delegados(Painel P) throws Exception {
        // 2a. markTileEntityChunkModified numa posicao de OUTRA regiao (guarda de dono)
        final Tile a1 = tile("c1", 1, 10), b1 = tile("d1", 2, 10), b2 = tile("d2", 2, 11);
        final Chunk doB = chunk(b1.xCoord >> 4, 0), doA = chunk(a1.xCoord >> 4, 0);
        a1.acao = new Acao() {
            @Override
            public void rodar(Tile t) {
                ws.markTileEntityChunkModified(t.xCoord, 4, 8, t); // no dono: roda aqui mesmo
                ws.markTileEntityChunkModified(b1.xCoord, 4, 8, t); // fora do dono: pedido delegado
            }
        };
        doA.isModified = false;
        doB.isModified = false;
        long viol = Guardas.contagem(Guardas.Op.CHUNK_MODIFICADO, Guardas.Res.VIOLACAO);
        RuntimeException r = tick(a1, b1, b2);
        v.sim(doA.isModified && doB.isModified, "markTileEntityChunkModified: os dois chunks foram marcados (o do dono e o de fora)");
        v.igual(1, pedidos().size(), "fora do dono: um pedido delegado (no dono, nenhum)");
        FaseParalela.Delegada<?> d = delegada(0);
        v.sim(d.op == Guardas.Op.CHUNK_MODIFICADO && d.regiaoDoLote == 1 && d.regiaoAlvo == 2 && d.x == b1.xCoord,
                "o registro da violacao tem a operacao, a posicao e as DUAS regioes (lote " + d.regiaoDoLote + ", alvo " + d.regiaoAlvo + ")");
        v.sim(servidor.getName().equals(d.rodouEm) && d.primaria, "a operacao rodou na thread do servidor (" + d.rodouEm + "), com isPrimaryThread() verdadeiro");
        v.sim(pedidos().get(0).pilha.length > 3 && pedidos().get(0).thread.startsWith("Hoshiestar Regiao #")
                && pedidos().get(0).descricao.contains("TesteParaleloJogo$Tile"), "o pedido guarda a pilha, a thread de regiao e o tile da vez");
        v.igual(viol + 1, Guardas.contagem(Guardas.Op.CHUNK_MODIFICADO, Guardas.Res.VIOLACAO), "uma violacao contada");
        v.sim(b1.ticks.get() == 1 && b2.ticks.get() == 1, "o lote da regiao alvo ficou sujo e cada tile dele ticou uma vez (o resto, em serie na juncao)");
        v.sim(r != null && temNaCausa(r, "ao_violar: parar") && temNaCausa(r, "1 violacao"), "violacao com ao_violar: parar (padrao): a excecao volta para o jogo (" + r + ")");
        // 2b. getTileEntity (leitura; em teste todas sao conferidas)
        final Tile e1 = tile("e1", 1, 20), e2 = tile("e2", 1, 21), f1 = tile("f1", 2, 20);
        final AtomicReference<Object> noDono = new AtomicReference<Object>(), fora = new AtomicReference<Object>();
        e1.acao = new Acao() {
            @Override
            public void rodar(Tile t) {
                noDono.set(ws.getTileEntity(e2.xCoord, 4, 8));
                fora.set(ws.getTileEntity(f1.xCoord, 4, 8));
            }
        };
        r = tick(e1, e2, f1);
        v.sim(noDono.get() == e2 && fora.get() == f1, "getTileEntity: no dono e fora do dono devolvem o tile certo");
        v.sim(pedidos().size() == 1 && delegada(0).op == Guardas.Op.LER_TILE && delegada(0).regiaoAlvo == 2 && delegada(0).primaria,
                "getTileEntity fora do dono: um pedido delegado, rodado na thread do servidor");
        v.sim(r != null, "leitura fora do dono e violacao: parar");
        // 2c. sorteio no world.rand
        final Tile g1 = tile("g1", 1, 30);
        final AtomicInteger sorteado = new AtomicInteger(-1);
        g1.acao = new Acao() {
            @Override
            public void rodar(Tile t) {
                sorteado.set(ws.rand.nextInt(100));
            }
        };
        r = tick(g1);
        v.sim(sorteado.get() >= 0 && sorteado.get() < 100 && pedidos().size() >= 1 && delegada(0).op == Guardas.Op.SORTEIO && delegada(0).primaria,
                "sorteio no world.rand dentro do lote: roda na thread do servidor (pedidos " + pedidos().size() + ", valor " + sorteado.get() + ")");
        // 2d. EventBus.post
        final Tile h1 = tile("h1", 1, 40);
        final cpw.mods.fml.common.eventhandler.EventBus bus = new cpw.mods.fml.common.eventhandler.EventBus();
        final AtomicInteger cancelado = new AtomicInteger(-1);
        h1.acao = new Acao() {
            @Override
            public void rodar(Tile t) {
                cancelado.set(bus.post(new cpw.mods.fml.common.eventhandler.Event()) ? 1 : 0);
            }
        };
        r = tick(h1);
        v.sim(cancelado.get() == 0 && pedidos().size() == 1 && delegada(0).op == Guardas.Op.EVENTO_FORGE && delegada(0).primaria,
                "EventBus.post dentro do lote: o post roda na thread do servidor e o resultado volta");
        // 2e. escrita de bloco e de tile: a guarda manda delegar ate no proprio dono (operacao proibida na fase)
        final Tile i1 = tile("i1", 1, 50);
        final boolean[] g = new boolean[6];
        i1.acao = new Acao() {
            @Override
            public void rodar(Tile t) {
                g[0] = GanchosParalelo.escreverBloco(ws, t.xCoord, 8);
                g[1] = GanchosParalelo.escreverBloco(ws, x(2, 0), 8);
                g[2] = GanchosParalelo.porTile(ws, t.xCoord, 8);
                g[3] = GanchosParalelo.salvarTudo();
                g[4] = GanchosParalelo.lerBloco(ws, t.xCoord, 8);
                g[5] = GanchosParalelo.chunkModificado(ws, t.xCoord, 8);
            }
        };
        r = tick(i1);
        v.sim(g[0] && g[1] && g[2] && g[3], "na thread de regiao as guardas de escrita, de tile e de salvamento mandam delegar (dentro e fora do dono)");
        v.sim(!g[4] && !g[5], "leitura e guarda de dono DENTRO do dono: seguem na propria thread");
        v.sim(r == null && pedidos().isEmpty(), "(so as guardas foram perguntadas: nenhum pedido feito)");
    }

    /** 3. callEvent: nenhum ouvinte de plugin roda em thread de regiao (decisao 38f). */
    static void eventos() throws Exception {
        final Tile a1 = tile("j1", 1, 60);
        final AtomicReference<Throwable> erro = new AtomicReference<Throwable>();
        a1.acao = new Acao() {
            @Override
            public void rodar(Tile t) {
                spm.callEvent(new TesteAdiadosJogo.EventoSemOuvinte());
                spm.callEvent(new TesteAdiadosJogo.EventoComOuvinte());
            }
        };
        OUVINTE.set(null);
        RuntimeException r = tick(a1);
        v.sim(OUVINTE.get() == servidor, "callEvent com ouvinte dentro do lote: o ouvinte rodou na thread do servidor, nao na de regiao (" + OUVINTE.get() + ")");
        v.igual(1, OUVINTE_SEGURA_MONITOR.get(), "o ouvinte rodou dentro do monitor do gerenciador de plugins, como no original");
        v.sim(pedidos().size() == 1 && delegada(0).op == Guardas.Op.EVENTO_BUKKIT && delegada(0).primaria,
                "callEvent: um pedido so (o evento sem ouvinte nao vira pedido: volta sem o monitor)");
        v.sim(r != null, "evento com ouvinte dentro do lote e violacao: parar");
        a1.acao = new Acao() {
            @Override
            public void rodar(Tile t) {
                try {
                    spm.callEvent(new TesteAdiadosJogo.EventoAssincrono());
                } catch (Throwable x) {
                    erro.set(x);
                }
            }
        };
        tick(a1);
        // Em serie o original recusa com "from primary server thread". Delegado, o callEvent roda DENTRO do monitor do
        // gerenciador de plugins (todo pedido o declara: decisao 39f), e o original recusa um passo antes, com "from inside
        // synchronized code". O tipo e o mesmo (IllegalStateException); nenhum ouvinte roda em thread de regiao
        v.sim(erro.get() instanceof IllegalStateException && String.valueOf(erro.get().getMessage()).contains("cannot be triggered asynchronously"),
                "evento assincrono dentro do lote: o original recusa, como em serie (IllegalStateException), na thread do servidor (" + erro.get() + ")");
        v.sim(pedidos().size() == 1 && delegada(0).op == Guardas.Op.EVENTO_BUKKIT, "evento assincrono dentro do lote: foi delegado (nao rodou na thread de regiao)");
    }

    /** 4. loadChunk: chunk presente = adiado (sai da fila de descarga na juncao); chunk ausente = carga na thread do servidor. */
    static void cargaDeChunk() throws Exception {
        final Tile a1 = tile("k1", 1, 70);
        final Chunk presente = chunk(a1.xCoord >> 4, 0), novo = cru(Chunk.class);
        final AtomicReference<Object> r1 = new AtomicReference<Object>(), r2 = new AtomicReference<Object>();
        cps.cargas.clear();
        cps.devolver = novo;
        a1.acao = new Acao() {
            @Override
            public void rodar(Tile t) {
                int cx = t.xCoord >> 4;
                // as duas chamadas do patch do loadChunk (o corpo do metodo e substituido no teste)
                r1.set(GanchosAdiados.naoDescarregar(cps, cx, 0, null) ? GanchosAdiados.chunkDaGuarda(cps, cx, 0, null) : "corpo original");
                r2.set(GanchosAdiados.naoDescarregar(cps, 500, 0, null) ? GanchosAdiados.chunkDaGuarda(cps, 500, 0, null) : "corpo original");
            }
        };
        RuntimeException r = tick(a1);
        v.sim(r1.get() == presente, "loadChunk de chunk presente dentro do lote: devolve o chunk presente (a saida da fila de descarga fica adiada)");
        v.sim(r2.get() == novo, "loadChunk de chunk ausente dentro do lote: devolve o que a carga da thread do servidor devolveu");
        v.sim(cps.cargas.size() == 2 && cps.cargas.get(0).equals("500,0 por " + servidor.getName())
                && cps.cargas.get(1).equals((a1.xCoord >> 4) + ",0 por " + servidor.getName()),
                "as duas cargas rodaram na thread do servidor: a do chunk ausente na fase (pedido) e a do presente na juncao (adiado) " + cps.cargas);
        v.sim(pedidos().size() == 1 && delegada(0).op == Guardas.Op.CARGA_CHUNK && delegada(0).x == 500 << 4, "carga de chunk ausente: um pedido delegado, com a posicao");
        v.sim(r != null, "carga de chunk dentro do lote e violacao: parar");
    }

    /**
     * Revisao final do passo 9, I1: escrita guardada de verdade ({@code WorldServer.func_147446_b}, tick agendado) vinda de
     * uma thread de fora, com a ordem forcada pelo {@link BlocoQueSegura}. (a) A thread passou pela guarda com a fase
     * FECHADA e escreve no meio da fase seguinte (a escrita em curso quando a fase abre). (b) A thread esperou no portao, foi
     * solta no fim de uma fase e escreve no meio da fase seguinte. Nenhuma das duas pode virar "invariante da fase quebrado"
     * (o plano da a espera no portao como legal). Antes, o controle: a escrita guardada da PROPRIA thread do servidor antes da
     * fase nao desliga a conferencia, e um tile que mexe numa lista sem guarda continua sendo violacao.
     */
    static void escritaDeForaNaFase(Painel P) throws Exception {
        final WorldServer w = ws;
        TreeSet<?> fila = (TreeSet<?>) ApoioJogo.ler(ws, "pendingTickListEntriesTreeSet");
        // controle: longe de qualquer escrita de fora (a margem da FaseParalela e de 1 s)
        Thread.sleep(1300);
        Guardas.fase = Guardas.FECHADA;
        ws.func_147446_b(x(3, 0), 4, 8, bloco, 5, 0); // escrita guardada da thread do servidor, antes da fase
        Tile c1 = tile("q1", 1, 100);
        final List<Object> ents = ws.loadedEntityList;
        final Object intruso = new Object();
        c1.acao = new Acao() {
            @Override
            public void rodar(Tile t) {
                ents.add(intruso); // lista de entidades mexida sem guarda, numa thread de regiao
            }
        };
        long inv0 = P.invariantesFase;
        RuntimeException r = tick(c1);
        ents.remove(intruso);
        v.sim(r != null && temNaCausa(r, "invariante") && P.invariantesFase == inv0 + 1,
                "controle: tile que mexe na lista sem guarda continua sendo 'invariante quebrado', mesmo com escrita guardada da thread do servidor logo antes (" + r + ")");

        final BlocoQueSegura segura = cru(BlocoQueSegura.class);
        // (a) a escrita ja em curso quando a fase abre
        final CountDownLatch fez = new CountDownLatch(1);
        BlocoQueSegura.entrou = new CountDownLatch(1);
        BlocoQueSegura.soltar = new CountDownLatch(1);
        Thread fora = new Thread(new Runnable() {
            @Override
            public void run() {
                w.func_147446_b(x(3, 1), 4, 8, segura, 5, 0); // guarda com a fase FECHADA; segura no getMaterial
                fez.countDown();
            }
        }, "Plugin assincrono (teste, escrita em curso)");
        BlocoQueSegura.segurarEm = fora;
        fora.setDaemon(true);
        Guardas.fase = Guardas.FECHADA;
        fora.start();
        v.sim(BlocoQueSegura.entrou.await(10, TimeUnit.SECONDS), "(a) a thread de fora passou pela guarda e esta no meio do func_147446_b");
        Tile a1 = tile("q2", 1, 101);
        a1.acao = new Acao() {
            @Override
            public void rodar(Tile t) throws Throwable {
                BlocoQueSegura.soltar.countDown();
                fez.await(10, TimeUnit.SECONDS); // a escrita de fora cai entre as duas fotos
            }
        };
        int tam0 = fila.size();
        inv0 = P.invariantesFase;
        long viol0 = P.violacoesFase;
        r = tick(a1);
        fora.join(5000);
        v.sim(fila.size() == tam0 + 1, "(a) a escrita de fora foi feita durante a fase (fila de ticks agendados: " + tam0 + " -> " + fila.size() + ")");
        v.sim(r == null && P.invariantesFase == inv0 && P.violacoesFase == viol0,
                "(a) escrita guardada de thread de fora em curso quando a fase abre: sem 'invariante quebrado' e sem crash (" + r + ")");

        // (b) solta pelo portao no fim de uma fase, escreve no meio da seguinte
        final CountDownLatch vai2 = new CountDownLatch(1), fez2 = new CountDownLatch(1);
        BlocoQueSegura.entrou = new CountDownLatch(1);
        BlocoQueSegura.soltar = new CountDownLatch(1);
        final FaseParalela fp = FaseParalela.atual;
        final long esperas0 = fp.esperasNoPortao();
        Thread fora2 = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    vai2.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    return;
                }
                w.func_147446_b(x(3, 2), 4, 8, segura, 5, 0); // fase RODANDO: espera no portao; solta, segura no getMaterial
                fez2.countDown();
            }
        }, "Plugin assincrono (teste, solta pelo portao)");
        BlocoQueSegura.segurarEm = fora2;
        fora2.setDaemon(true);
        fora2.start();
        Tile b1 = tile("q3", 1, 102);
        b1.acao = new Acao() {
            @Override
            public void rodar(Tile t) {
                vai2.countDown();
                long fim = System.nanoTime() + 5000000000L;
                while (fp.barreira().esperandoNoPortao() == 0 && System.nanoTime() < fim) {
                    Thread.yield();
                }
            }
        };
        inv0 = P.invariantesFase;
        r = tick(b1);
        v.sim(BlocoQueSegura.entrou.await(10, TimeUnit.SECONDS) && fp.esperasNoPortao() == esperas0 + 1,
                "(b) a thread de fora esperou no portao, foi solta no fim da fase e esta no meio do func_147446_b");
        v.sim(r == null && P.invariantesFase == inv0, "(b) a fase em que ela esperou: sem crash (" + r + ")");
        Tile b2 = tile("q4", 1, 103);
        b2.acao = new Acao() {
            @Override
            public void rodar(Tile t) throws Throwable {
                BlocoQueSegura.soltar.countDown();
                fez2.await(10, TimeUnit.SECONDS);
            }
        };
        tam0 = fila.size();
        r = tick(b2);
        fora2.join(5000);
        v.sim(fila.size() == tam0 + 1, "(b) a escrita de fora foi feita durante a fase seguinte (" + tam0 + " -> " + fila.size() + ")");
        v.sim(r == null && P.invariantesFase == inv0,
                "(b) escrita guardada de thread de fora solta pelo portao e feita na fase seguinte: sem 'invariante quebrado' e sem crash (" + r + ")");
        BlocoQueSegura.segurarEm = null;
    }

    /** 5. Revisao 2 do passo 4, n1: uma excecao de terceiros com toString quebrado nao faz o 'parar' sumir, nos dois modos. */
    static void pararNuncaSome(Painel P) throws Exception {
        for (final boolean paralela : new boolean[] {true, false}) {
            String modo = paralela ? "paralelo" : "sombra_ordenada";
            Tile a1 = tile("l" + (paralela ? 1 : 2), 1, paralela ? 80 : 82), a2 = tile("m" + (paralela ? 1 : 2), 1, paralela ? 81 : 83);
            a1.acao = new Acao() {
                @Override
                public void rodar(Tile t) {
                    throw new ExcecaoQuebrada();
                }
            };
            abrir(paralela);
            OrdenadaJogo.despachar(ws, a1, 1);
            OrdenadaJogo.despachar(ws, a2, 1);
            fMundo.set(null, ws);
            GanchosParalelo.ordenada = true;
            Throwable saiu = null;
            try {
                GanchosParalelo.fimLaco(ws);
            } catch (Throwable t) {
                saiu = t;
            }
            v.sim(saiu != null, modo + ": excecao de tile com toString quebrado e ao_falhar: parar: a excecao SAI para o jogo (nao e engolida)");
            boolean causa = false;
            for (Throwable x = saiu; x != null && !causa; x = x.getCause() == x ? null : x.getCause()) {
                causa = x instanceof ExcecaoQuebrada;
            }
            v.sim(causa, modo + ": a excecao do tile vai na causa");
            v.sim(a1.ticks.get() == 1 && a2.ticks.get() == 0, modo + ": o resto do lote nao rodou (secao 9)");
            v.sim(Guardas.fase == Guardas.FECHADA && (!paralela || FaseParalela.atual.barreira().estado() == Fase.Estado.FECHADA),
                    modo + ": a fase foi fechada mesmo assim");
            GanchosParalelo.ordenada = false;
        }
        // rebaixar com a excecao quebrada: a dimensao fica marcada (o texto ilegivel nao impede)
        Parametros antes = Paralelo.parametros();
        List<String> motivosAntes = Paralelo.motivos();
        Paralelo.configurar(Parametros.ler(Parametros.MODO_PARALELO, 0, 3, "", Parametros.REBAIXAR, Parametros.REBAIXAR, 64, 5, 1200, 600), new ArrayList<String>());
        Tile n1 = tile("n1", 1, 84);
        n1.acao = new Acao() {
            @Override
            public void rodar(Tile t) {
                throw new ExcecaoQuebrada();
            }
        };
        RuntimeException r = tick(n1);
        v.sim(r == null && OrdenadaJogo.rebaixado != null && OrdenadaJogo.rebaixado.contains("rebaixar"),
                "paralelo com ao_falhar: rebaixar e excecao com toString quebrado: sem crash, dimensao marcada (" + OrdenadaJogo.rebaixado + ")");
        OrdenadaJogo.rebaixado = null;
        Paralelo.configurar(antes, new ArrayList<String>(motivosAntes));
    }

    /** 6. Os injetar de teste que rodam dentro de um tile de lote, e o erro_serie. */
    static void injetar() throws Exception {
        Tile a1 = tile("o1", 1, 90), a2 = tile("o2", 1, 91);
        Injecao.pedir(Injecao.DORMIR, 200L);
        Injecao.pedir(Injecao.ERRO, 1L);
        long t0 = System.nanoTime();
        RuntimeException r = tick(a1, a2);
        long ms = (System.nanoTime() - t0) / 1000000L;
        v.sim(ms >= 200, "injetar dormir 200: o tile dormiu na thread de regiao e a barreira esperou (" + ms + " ms)");
        v.sim(r != null && temNaCausa(r, "hoshie paralelo injetar erro"), "injetar erro: a excecao do tile volta para o jogo (ao_falhar: parar) (" + r + ")");
        v.sim(a1.ticks.get() == 0 && a2.ticks.get() == 0, "injetar erro: lancado antes do tick do tile; o resto do lote nao roda");
        v.sim(!Injecao.algumNoLote(), "injetar: os pedidos foram tirados");
        // prender (revisao do passo 6, I2): o tile faz um pedido delegado cuja operacao fica presa na thread do servidor
        Tile c1 = tile("o3", 1, 93), c2 = tile("o4", 1, 94);
        Injecao.pedir(Injecao.PRENDER, 250L);
        t0 = System.nanoTime();
        r = tick(c1, c2);
        ms = (System.nanoTime() - t0) / 1000000L;
        List<Pedido> pp = pedidos();
        v.sim(ms >= 250 && pp.size() == 1 && delegada(0).op == Guardas.Op.CARGA_CHUNK && Thread.currentThread().getName().equals(delegada(0).rodouEm),
                "injetar prender 250: um pedido delegado cuja operacao ficou presa na thread do servidor (" + ms + " ms, " + pp.size() + " pedido(s))");
        v.sim(r != null && c1.ticks.get() == 1 && !Injecao.algumNoLote(), "injetar prender: e violacao (ao_violar: parar), o tile tica depois do pedido e o pedido foi tirado (" + r + ")");
        // erro_serie: com lotes ja montados, o fim do laco lanca ANTES da fase; a fase fica em MONTANDO e nao segura a parada
        Tile b1 = tile("p1", 1, 92);
        abrir(true);
        OrdenadaJogo.despachar(ws, b1, 1);
        fMundo.set(null, ws);
        GanchosParalelo.ordenada = true;
        Injecao.pedir(Injecao.ERRO_SERIE, 1L);
        Throwable saiu = null;
        try {
            GanchosParalelo.fimLaco(ws);
        } catch (Throwable t) {
            saiu = t;
        }
        v.sim(saiu != null && temNaCausa(saiu, "injetar erro_serie"), "injetar erro_serie: a excecao sai do laco em serie (" + saiu + ")");
        v.sim(b1.ticks.get() == 0 && FaseParalela.atual.barreira().estado() == Fase.Estado.MONTANDO, "erro_serie: a fase nao rodou e ficou em MONTANDO, com o lote montado");
        long p0 = System.nanoTime();
        GanchosParalelo.antesDeParar(); // o stopServer do crash, na propria thread do servidor
        long pms = (System.nanoTime() - p0) / 1000000L;
        v.sim(pms < 3000 && FaseParalela.atual.barreira().encerrada(), "erro_serie: a fase em MONTANDO nao segura a parada (" + pms + " ms) e as threads de regiao acabam");
        v.sim(b1.ticks.get() == 0, "erro_serie: o tile do lote descartado nao ticou (como os tiles depois do erro no original)");
        GanchosParalelo.ordenada = false;
        Guardas.fase = Guardas.FECHADA;
        fMundo.set(null, null);
        FaseParalela.atual = null; // "proximo boot": uma fase nova para os casos seguintes
        OrdenadaJogo.LOTES.clear();
    }

    /** 7. A regra de parada (secao 7 do plano) com as classes do jogo: stopServer de outra thread com um trabalhador preso. */
    static void parada() throws Exception {
        final CountDownLatch dentro = new CountDownLatch(1), soltar = new CountDownLatch(1);
        final Tile a1 = tile("q1", 1, 100), a2 = tile("q2", 1, 101), b1 = tile("r1", 2, 100);
        a1.acao = new Acao() {
            @Override
            public void rodar(Tile t) throws InterruptedException {
                dentro.countDown();
                soltar.await(60, TimeUnit.SECONDS);
            }
        };
        final AtomicLong durou = new AtomicLong();
        final AtomicInteger salvarDepois = new AtomicInteger(-1);
        Thread gancho = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    dentro.await(30, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    return;
                }
                long t0 = System.nanoTime();
                GanchosParalelo.antesDeParar(); // o que o patch do stopServer chama, antes de desligar plugins e de salvar
                durou.set((System.nanoTime() - t0) / 1000000L);
                salvarDepois.set(GanchosParalelo.salvarTudo() ? 1 : 0); // o saveAllWorlds do stopServer: nao pode ficar no portao
                soltar.countDown(); // (no servidor a JVM sairia aqui; o teste solta o tile para poder seguir)
            }
        }, "gancho de desligamento do teste");
        gancho.setDaemon(true);
        gancho.start();
        RuntimeException r = tick(a1, a2, b1);
        gancho.join(30000);
        long prazo = FaseParalela.PRAZO_DA_PARADA_NS / 1000000L;
        v.sim(durou.get() >= prazo - 500 && durou.get() < prazo + 5000, "parada com trabalhador preso: o stopServer espera o prazo fixo e segue (" + durou.get()
                + " ms; prazo " + prazo + ")");
        v.igual(0, salvarDepois.get(), "parada: o salvamento que vem depois passa pela guarda sem esperar e sem delegar");
        String u = String.valueOf(FaseParalela.ultimaParada);
        v.sim(u.contains("com a fase rodando") && u.contains("1 regiao(oes) suspeita(s)") && u.contains("regiao 1") && u.contains("TesteParaleloJogo$Tile")
                && !u.contains("regiao 2"), "parada: so a regiao do trabalhador preso e suspeita, com o tile (" + u + ")");
        v.sim(a1.ticks.get() == 1 && a2.ticks.get() == 0, "parada: depois de solto, o trabalhador nao pega o tile seguinte");
        v.sim(b1.ticks.get() <= 1, "parada: nenhum tile ticou duas vezes");
        v.sim(r == null, "fase abortada pela parada nao e falha nem violacao (" + r + ")");
        v.sim(!abrir(true) && String.valueOf(ParaleloJogo.motivo()).length() > 4, "depois da parada nenhuma fase abre (" + ParaleloJogo.motivo() + ")");
        Guardas.fase = Guardas.FECHADA;
        OrdenadaJogo.paralela = false;
    }

    /** "Proximo boot": uma fase paralela nova para o caso seguinte (a anterior ficou encerrada pela parada). */
    static void faseNova() throws Exception {
        Guardas.fase = Guardas.FECHADA;
        OrdenadaJogo.paralela = false;
        OrdenadaJogo.LOTES.clear();
        FaseParalela.atual = null;
        // o campo estatico da parada vinda de fora (linhas direto no console) e de um boot so: volta ao comeco
        Field f = campo(ParaleloJogo.class, "paradaDeFora");
        f.setBoolean(null, false);
    }

    static String estadoDe(Thread t) {
        java.lang.management.ThreadInfo i = java.lang.management.ManagementFactory.getThreadMXBean().getThreadInfo(t.getId(), 10);
        if (i == null) {
            return "(thread acabou)";
        }
        StringBuilder b = new StringBuilder(i.getThreadState() + (i.getLockOwnerName() != null ? ", dono da trava: '" + i.getLockOwnerName() + "'" : ""));
        for (StackTraceElement e : i.getStackTrace()) {
            b.append(" <- ").append(e.getClassName().substring(e.getClassName().lastIndexOf('.') + 1)).append('.').append(e.getMethodName());
        }
        return b.toString();
    }

    /**
     * 8. Revisao do passo 6, m1: o diagnostico de teste das threads de fora tambem conta as tres guardas que voltam cedo com a
     * fase FECHADA ({@code addEntity}, {@code removeEntity}, {@code addTileEntity}): e fora da fase que a carga de chunk roda.
     */
    static void diagnosticoComAFaseFechada() throws Exception {
        faseNova();
        Guardas.servidor = Thread.currentThread();
        Diagnostico.zerar();
        final net.minecraft.entity.Entity e = cru(net.minecraft.entity.item.EntityItem.class);
        final Tile t = tile("d1", 1, 120);
        final boolean[] r = new boolean[3];
        Thread es = new Thread(new Runnable() {
            @Override
            public void run() {
                r[0] = GanchosParalelo.adicionarEntidade(ws, e);
                r[1] = GanchosParalelo.removerEntidade(ws, e);
                r[2] = GanchosParalelo.adicionarTile(ws, t);
            }
        }, FaseParalela.PREFIXO_ES_DE_CHUNKS + "-7");
        es.start();
        es.join(5000);
        String d = Diagnostico.texto();
        v.sim(!r[0] && !r[1] && !r[2], "fase fechada: as tres guardas devolvem falso (o metodo original roda ali mesmo)");
        v.sim(d.contains("Chunk I/O Executor Thread-# -> add_entidade: 1") && d.contains("Chunk I/O Executor Thread-# -> tirar_entidade: 1")
                && d.contains("Chunk I/O Executor Thread-# -> add_tile: 1"),
                "fase fechada: o diagnostico de teste conta a thread de fora nas guardas de addEntity, removeEntity e addTileEntity (" + d + ")");
        Diagnostico.zerar();
    }

    /**
     * 8b. Revisao da correcao do I1, m-C e m-E. (m-C) A fase do servidor nasce no primeiro tick ({@code ParaleloJogo.fase}) e a
     * criacao conta como escrita de fora: um tile que mexe na lista sem guarda logo depois nao vira "invariante quebrado" (a
     * fase nao compara e diz por que). (m-E) As guardas que voltam cedo com a fase FECHADA ({@code addEntity},
     * {@code removeEntity}, {@code addTileEntity}) e o {@code loadChunk} de chunk presente ({@code naoDescarregar}) anotam a
     * hora quando a thread e de fora; na thread do servidor, nao.
     */
    static void horaDeForaComAFaseFechada(Painel P) throws Exception {
        faseNova();
        Tile c1 = tile("h1", 1, 125);
        final List<Object> ents = ws.loadedEntityList;
        final Object intruso = new Object();
        c1.acao = new Acao() {
            @Override
            public void rodar(Tile t) {
                ents.add(intruso); // a escrita de fora que comecou antes de a fase existir (sem hora: nao havia fase)
            }
        };
        long inv0 = P.invariantesFase;
        RuntimeException r = tick(c1); // o abrir cria a fase (ParaleloJogo.fase) neste tick
        ents.remove(intruso);
        FaseParalela fp = FaseParalela.atual;
        v.sim(r == null && P.invariantesFase == inv0 && fp.fasesSemConferencia() == 1L && fp.diferencasDescontadas() == 1L && fp.escritasDeFora() == 0L,
                "(m-C) primeira fase logo depois de a fase do servidor nascer: nao compara as fotos, sem crash (" + r + "; sem conferencia "
                        + fp.fasesSemConferencia() + ", descontadas " + fp.diferencasDescontadas() + ")");

        Guardas.fase = Guardas.FECHADA;
        Guardas.servidor = Thread.currentThread();
        final net.minecraft.entity.Entity e = cru(net.minecraft.entity.item.EntityItem.class);
        final Tile t = tile("h2", 1, 126);
        final String[] nomes = {"addEntity", "removeEntity", "addTileEntity", "loadChunk (naoDescarregar)"};
        final Runnable[] ganchos = {
            new Runnable() {
                @Override
                public void run() {
                    GanchosParalelo.adicionarEntidade(ws, e);
                }
            },
            new Runnable() {
                @Override
                public void run() {
                    GanchosParalelo.removerEntidade(ws, e);
                }
            },
            new Runnable() {
                @Override
                public void run() {
                    GanchosParalelo.adicionarTile(ws, t);
                }
            },
            new Runnable() {
                @Override
                public void run() {
                    GanchosAdiados.naoDescarregar(null, 0, 0, null); // fase FECHADA: volta antes de olhar o provedor
                }
            }};
        for (int i = 0; i < ganchos.length; i++) {
            long n0 = fp.escritasDeFora();
            ganchos[i].run(); // thread do servidor
            v.igual(n0, fp.escritasDeFora(), "(m-E) " + nomes[i] + " com a fase FECHADA na thread do servidor: nao anota a hora");
            Thread fora = new Thread(ganchos[i], "Plugin assincrono (teste, hora de fora)");
            fora.setDaemon(true);
            fora.start();
            fora.join(5000);
            v.igual(n0 + 1, fp.escritasDeFora(), "(m-E) " + nomes[i] + " com a fase FECHADA numa thread de fora: anota a hora (uma vez)");
        }
    }

    /**
     * 8c. Revisao da correcao do I1, m-E ({@code OrdenadaJogo}: {@code c.invariante = ... && !fr.abortada}): fase abortada
     * pela parada cuja foto "depois" falha (o unico caminho em que uma fase abortada volta com invariante: o erro na foto conta
     * como quebrado) nao e violacao nem crash.
     */
    static void abortadaComFotoQueFalha(Painel P) throws Exception {
        faseNova();
        final CountDownLatch dentro = new CountDownLatch(1), soltar = new CountDownLatch(1);
        final Tile a1 = tile("w1", 1, 127);
        a1.acao = new Acao() {
            @Override
            public void rodar(Tile t) throws InterruptedException {
                dentro.countDown();
                soltar.await(30, TimeUnit.SECONDS);
            }
        };
        final AtomicInteger parou = new AtomicInteger(-1);
        Thread gancho = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    dentro.await(30, TimeUnit.SECONDS);
                    FaseParalela.atual.parar(300L * 1000000L); // a regra de parada, com prazo curto: aborta a fase
                    fMundoDaFase.set(null, null); // a foto "depois" vai lancar (mundo da fase sumiu)
                    parou.set(1);
                } catch (Throwable x) {
                    parou.set(0);
                } finally {
                    soltar.countDown();
                }
            }
        }, "gancho de desligamento do teste (foto que falha)");
        gancho.setDaemon(true);
        gancho.start();
        long inv0 = P.invariantesFase;
        RuntimeException r = tick(a1);
        gancho.join(10000);
        fMundoDaFase.set(null, ws);
        v.igual(1, parou.get(), "a parada abortou a fase e o mundo da fase sumiu antes da foto 'depois'");
        v.sim(r == null && P.invariantesFase == inv0, "fase abortada com a foto 'depois' falhando: nao e 'invariante quebrado' nem crash (" + r + ")");
        Guardas.fase = Guardas.FECHADA;
        OrdenadaJogo.paralela = false;
    }

    /**
     * 9. Revisao do passo 6, I1: o vigia do Spigot, com o script de reinicio existindo, chama {@code RestartCommand.restart()}
     * na propria thread, e ele expulsa os jogadores ANTES de pedir a saida. A expulsao chega ao {@code World.removeEntity} de
     * verdade (guardado). Com um trabalhador preso e a thread do servidor na barreira, a chamada do patch do
     * {@code RestartCommand} ({@code antesDeReiniciar}) aplica a regra de parada: espera o prazo fixo, o portao abre, a
     * expulsao passa; o {@code stopServer} do gancho, depois, nao espera o prazo de novo.
     */
    static void reinicioPeloVigia() throws Exception {
        faseNova();
        // na thread do servidor (comando /restart): nada e feito aqui; a fase seguinte abre
        Guardas.servidor = Thread.currentThread();
        GanchosParalelo.antesDeReiniciar();
        boolean abriu = abrir(true);
        v.sim(abriu, "reinicio pedido na thread do servidor: a chamada do patch nao faz nada (a fase seguinte abre; o stopServer cuida da parada)");
        ParaleloJogo.fechar();
        Guardas.fase = Guardas.FECHADA;
        OrdenadaJogo.paralela = false;
        final CountDownLatch dentro = new CountDownLatch(1), soltar = new CountDownLatch(1);
        final Tile a1 = tile("v1", 1, 130), a2 = tile("v2", 1, 131);
        a1.acao = new Acao() {
            @Override
            public void rodar(Tile t) throws InterruptedException {
                dentro.countDown();
                soltar.await(90, TimeUnit.SECONDS);
            }
        };
        final AtomicLong msRegra = new AtomicLong(-1), msExpulsao = new AtomicLong(-1), msStop = new AtomicLong(-1);
        final String[] depoisDaRegra = new String[1];
        final Thread vigia = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    dentro.await(30, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    return;
                }
                long t0 = System.nanoTime();
                GanchosParalelo.antesDeReiniciar(); // o que o patch do RestartCommand.restart chama, antes de expulsar os jogadores
                msRegra.set((System.nanoTime() - t0) / 1000000L);
                depoisDaRegra[0] = FaseParalela.ultimaParada;
                long t1 = System.nanoTime();
                try {
                    // a expulsao de um jogador acaba no removeEntity de verdade, com o patch (qualquer entidade serve: a guarda so olha a posicao)
                    ws.removeEntity(cru(net.minecraft.entity.item.EntityItem.class));
                } catch (Throwable t) {
                    // o corpo do metodo num mundo de teste pode lancar: o que importa e quando a chamada passou da guarda
                }
                msExpulsao.set((System.nanoTime() - t1) / 1000000L);
                long t2 = System.nanoTime();
                GanchosParalelo.antesDeParar(); // depois o vigia pede a saida e o gancho de desligamento chama o stopServer
                msStop.set((System.nanoTime() - t2) / 1000000L);
            }
        }, "Spigot Watchdog Thread");
        vigia.setDaemon(true);
        vigia.start();
        final long prazo = FaseParalela.PRAZO_DA_PARADA_NS / 1000000L;
        final String[] ondeParou = new String[1];
        Thread obs = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    dentro.await(30, TimeUnit.SECONDS);
                    vigia.join(prazo + 8000L);
                    ondeParou[0] = vigia.isAlive() ? estadoDe(vigia) : null;
                } catch (InterruptedException e) {
                    // nada
                }
                soltar.countDown(); // (no servidor a JVM sairia; o teste solta o tile para poder seguir)
            }
        }, "observador do teste");
        obs.setDaemon(true);
        obs.start();
        RuntimeException r = tick(a1, a2);
        obs.join(60000);
        vigia.join(5000);
        v.sim(ondeParou[0] == null, "reinicio pelo vigia: a thread do vigia chega ao pedido de saida com o trabalhador ainda preso"
                + (ondeParou[0] == null ? "" : " (PRESA em: " + ondeParou[0] + ")"));
        v.sim(msRegra.get() >= prazo - 500 && msRegra.get() < prazo + 5000, "reinicio pelo vigia: a regra de parada comeca antes de os jogadores serem expulsos e espera o prazo fixo ("
                + msRegra.get() + " ms; prazo " + prazo + ")");
        v.sim(msExpulsao.get() >= 0 && msExpulsao.get() < 2000, "reinicio pelo vigia: a expulsao (World.removeEntity de verdade, na thread do vigia) passa pela guarda sem esperar ("
                + msExpulsao.get() + " ms)");
        v.sim(msStop.get() >= 0 && msStop.get() < 2000, "reinicio pelo vigia: o stopServer que vem depois NAO espera o prazo de novo (" + msStop.get() + " ms)");
        String u1 = String.valueOf(depoisDaRegra[0]), u2 = String.valueOf(FaseParalela.ultimaParada);
        v.sim(u1.contains("com a fase rodando") && u1.contains("1 regiao(oes) suspeita(s)") && u1.contains("regiao 1"),
                "reinicio pelo vigia: a regiao do trabalhador preso e listada (" + u1 + ")");
        v.sim(u2.contains("regiao 1") && u2.contains("ja tinha sido chamada"), "reinicio pelo vigia: e listada de novo logo antes do salvamento (" + u2 + ")");
        v.sim(a1.ticks.get() == 1 && a2.ticks.get() == 0 && r == null, "reinicio pelo vigia: depois de solto, o trabalhador nao pega o tile seguinte (fase abortada)");
        Guardas.fase = Guardas.FECHADA;
        OrdenadaJogo.paralela = false;
    }

    /** Provedor de chunks cuja carga nao volta (o "stall" do D-21: geracao de chunk presa). */
    public static class CpsPreso extends CpsP {
        public volatile CountDownLatch dentroDaCarga, soltarACarga;
        public volatile boolean comMonitor;
        public volatile Thread rodouEm;

        @Override
        public Chunk loadChunk(int x, int z, Runnable r) {
            rodouEm = Thread.currentThread();
            comMonitor = Thread.holdsLock(spm);
            dentroDaCarga.countDown();
            try {
                soltarACarga.await(90, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                // segue
            }
            return null;
        }
    }

    /**
     * 10. Revisao do passo 6, I2: um tile de lote pede a carga de um chunk ausente, a guarda delega e a thread do servidor
     * fica presa nela. O gancho de desligamento chama o que o {@code stopServer} chama, na ordem: a regra de parada (patch)
     * e, logo depois, {@code this.server.disablePlugins()}, que e o {@code SimplePluginManager.disablePlugins()} de verdade
     * (sincronizado no gerenciador de plugins). Ele tem de voltar: a thread do servidor nao segura esse monitor enquanto a
     * operacao delegada roda.
     */
    static void paradaComOperacaoDelegadaPresa() throws Exception {
        faseNova();
        final CpsPreso c = cru(CpsPreso.class);
        por(c, "cargas", Collections.synchronizedList(new ArrayList<String>()));
        por(c, "loadedChunkHashMap_KC", new thermos.wrapper.VanillaChunkHashMap(mapa));
        por(c, "chunksToUnload", new org.bukkit.craftbukkit.v1_7_R4.util.LongHashSet());
        por(c, "worldObj", ws);
        c.dentroDaCarga = new CountDownLatch(1);
        c.soltarACarga = new CountDownLatch(1);
        por(ws, "chunkProvider", c);
        por(ws, "theChunkProviderServer", c);
        // o gerenciador de plugins de verdade, com a lista de plugins vazia (o teste o cria sem construtor)
        por(spm, "plugins", new ArrayList<Object>());
        por(spm, "lookupNames", new HashMap<Object, Object>());
        final Tile a1 = tile("o1", 1, 140), a2 = tile("o2", 1, 141);
        a1.acao = new Acao() {
            @Override
            public void rodar(Tile t) {
                // as duas chamadas do patch do loadChunk
                if (GanchosAdiados.naoDescarregar(c, 500, 0, null)) {
                    GanchosAdiados.chunkDaGuarda(c, 500, 0, null);
                } else {
                    c.loadChunk(500, 0, null);
                }
            }
        };
        final long prazo = FaseParalela.PRAZO_DA_PARADA_NS / 1000000L;
        final AtomicLong msRegra = new AtomicLong(-1), msDisable = new AtomicLong(-1);
        final AtomicInteger salvarDepois = new AtomicInteger(-1);
        final Thread gancho = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    c.dentroDaCarga.await(30, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    return;
                }
                long t0 = System.nanoTime();
                GanchosParalelo.antesDeParar(); // o patch no comeco do stopServer
                msRegra.set((System.nanoTime() - t0) / 1000000L);
                long t1 = System.nanoTime();
                spm.disablePlugins(); // CraftServer.disablePlugins() chama exatamente isto
                msDisable.set((System.nanoTime() - t1) / 1000000L);
                salvarDepois.set(GanchosParalelo.salvarTudo() ? 1 : 0); // e depois o saveAllWorlds
            }
        }, "gancho de desligamento do teste");
        gancho.setDaemon(true);
        gancho.start();
        final String[] ondeParou = new String[1];
        Thread obs = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    c.dentroDaCarga.await(30, TimeUnit.SECONDS);
                    gancho.join(prazo + 8000L);
                    ondeParou[0] = gancho.isAlive() ? estadoDe(gancho) : null;
                } catch (InterruptedException e) {
                    // nada
                }
                c.soltarACarga.countDown(); // (num servidor de verdade ninguem solta: a carga esta presa)
            }
        }, "observador do teste");
        obs.setDaemon(true);
        obs.start();
        tick(a1, a2);
        obs.join(60000);
        gancho.join(5000);
        v.sim(c.rodouEm == servidor && !c.comMonitor, "operacao delegada presa: a carga roda na thread do servidor, SEM o monitor do gerenciador de plugins na mao");
        v.sim(msRegra.get() >= prazo - 500 && msRegra.get() < prazo + 5000, "operacao delegada presa: a regra de parada espera o prazo fixo e volta (" + msRegra.get() + " ms)");
        v.sim(ondeParou[0] == null && msDisable.get() >= 0 && msDisable.get() < 2000,
                "operacao delegada presa: o disablePlugins() do stopServer (SimplePluginManager de verdade) volta sem esperar a operacao presa ("
                        + (ondeParou[0] == null ? msDisable.get() + " ms" : "PRESO em: " + ondeParou[0]) + ")");
        v.igual(0, salvarDepois.get(), "operacao delegada presa: e o salvamento passa pela guarda sem esperar e sem delegar");
        String u = String.valueOf(FaseParalela.ultimaParada);
        v.sim(u.contains("regiao 1") && u.contains("pedindo") && u.contains("operacao delegada que nao voltou") && u.contains(Guardas.Op.CARGA_CHUNK.texto),
                "operacao delegada presa: a lista de suspeitas cita quem pediu e a operacao em atendimento na thread do servidor (" + u + ")");
        Guardas.fase = Guardas.FECHADA;
        OrdenadaJogo.paralela = false;
        por(ws, "chunkProvider", cps);
        por(ws, "theChunkProviderServer", cps);
    }
}
