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
package hoshiestar.teste.porta21;

import hoshiestar.j21.porta.Bilhete;
import hoshiestar.j21.porta.GuardaB;
import hoshiestar.j21.porta.PortaMundo;

import java.lang.management.LockInfo;
import java.lang.management.ManagementFactory;
import java.lang.management.MonitorInfo;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongConsumer;

/**
 * Mundo falso com os 4 caminhos de carga na forma do fork (modelo HOrfa2 do docs/13 §23), ligado ao nucleo da porta
 * pelos mesmos pontos que os ganchos do passo 5 usarao: involucro de forma livre ({@code CPS.loadChunk},
 * {@code CW.loadChunk(x,z,false)}) com entrada/saida em try/finally; {@code callStage2} com comecoCorpo(ETAPA2) e
 * finally proprio; {@code originalLoadChunk} SEM finally (R14); "vai publicar" e "pronto" antes/depois de publicar.
 * Bilhete com {@link Bilhete#releiaMapa()} (as voltas): os dois involucros leem o mapa de novo antes de carregar.
 */
final class JogoFalso {

    /** O chunk falso. */
    static final class Chunk {
        final int x;
        final int z;
        final Set<String> blocos = ConcurrentHashMap.newKeySet();

        Chunk(int x, int z) {
            this.x = x;
            this.z = z;
        }
    }

    /** A guarda falsa do B: fase aberta = a thread de fora espera no portao. */
    static class GuardaFalsa implements GuardaB {
        private final Object mon = new Object();
        volatile boolean fase;
        final AtomicInteger passagens = new AtomicInteger();

        @Override
        public void passar() {
            passagens.incrementAndGet();
            synchronized (mon) {
                while (fase) {
                    try {
                        mon.wait();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
            }
        }

        void abrir(boolean aberta) {
            synchronized (mon) {
                fase = aberta;
                mon.notifyAll();
            }
        }
    }

    /** Travas vistas ao chamar o jogo, somadas em todos os mundos falsos. */
    static final AtomicInteger TRAVAS_TOTAL = new AtomicInteger();

    private static final ThreadMXBean MX = ManagementFactory.getThreadMXBean();

    volatile PortaMundo porta;
    final GuardaFalsa guarda;
    volatile Thread principal;
    final ConcurrentHashMap<Long, Chunk> mapa = new ConcurrentHashMap<>();
    final Set<Long> disco = ConcurrentHashMap.newKeySet();
    final ConcurrentHashMap<Long, AtomicInteger> publicacoes = new ConcurrentHashMap<>();
    final ConcurrentHashMap<Long, String> quemPublicou = new ConcurrentHashMap<>();
    final ConcurrentLinkedQueue<Long> assincronos = new ConcurrentLinkedQueue<>();
    final AtomicInteger cargasDeForaNaFase = new AtomicInteger();
    final AtomicInteger travasNossasVistas = new AtomicInteger();
    volatile boolean conferirTravas = true;
    /** Confere as travas em 1 de cada N publicacoes (1 = todas; a bateria grande usa mais para nao pesar). */
    volatile int conferirACada = 1;
    private final AtomicInteger amostraTravas = new AtomicInteger();
    /**
     * Das conferencias, em 1 de cada N confere tambem os sincronizadores ({@code Lock} etc.). Os monitores saem baratos (so a
     * pilha da thread, ~0,1 ms); os sincronizadores custam um passeio pelo heap inteiro a cada chamada (1 a 100 ms, cresce
     * com o heap: foi o que estourou o vigia da dose cheia). 1 = todas (o padrao; a bateria grande usa mais). O nucleo nao
     * usa {@code java.util.concurrent.locks} nem {@code synchronized}: o teste-nucleo-porta.bash confere isso no bytecode.
     */
    volatile int sincronizadoresACada = 1;
    private final AtomicInteger amostraSinc = new AtomicInteger();
    /** Roda dentro da etapa 2 (loadEntities/ChunkDataEvent.Load), com a chave. */
    volatile LongConsumer dentroDaEtapa2 = k -> { };
    /** Roda dentro da geracao (originalLoadChunk, antes de publicar), com a chave. */
    volatile LongConsumer dentroDaGeracao = k -> { };
    /** Ouvinte que roda em toda carga, na thread que carrega (ChunkLoadEvent/ChunkDataEvent.Load). */
    volatile LongConsumer ouvinte = k -> { };

    JogoFalso(GuardaFalsa guarda) {
        this.guarda = guarda;
    }

    static long k(int x, int z) {
        return PortaMundo.chave(x, z);
    }

    /** CPS.loadChunk(x, z, runnable): involucro de forma livre. */
    Chunk loadChunk(int x, int z, Runnable r) {
        long k = k(x, z);
        Chunk c = mapa.get(k);
        if (c != null) {
            return c;
        }
        boolean noDisco = disco.contains(k);
        Bilhete b = porta.entrada(x, z, !(noDisco && r != null));
        try {
            switch (b.acao()) {
                case ENTREGUE:
                case DEVOLVER:
                    return (Chunk) b.objeto();
                case CANCELADO:
                    return null;
                default:
                    break;
            }
            if (b.releiaMapa()) {
                Chunk ja = mapa.get(k);       // a thread esperou (fila, portao do B): o "nao esta no mapa" ficou velho
                if (ja != null) {
                    return ja;                // ramo "ja no mapa" de hoje (com runnable, o CPS real o roda aqui)
                }
            }
            if (noDisco && r != null) {
                assincronos.add(k);           // fila assincrona: nada registrado
                return null;
            }
            c = noDisco ? syncChunkLoad(x, z) : originalLoadChunk(x, z);
            Chunk pub = mapa.get(k);         // ponto de troca depois de CPS:199
            if (pub != null && pub != c) {
                c = pub;
            }
            return c;
        } finally {
            porta.saida(b);
        }
    }

    Chunk syncChunkLoad(int x, int z) {
        Chunk c = new Chunk(x, z);
        callStage2(x, z, c);
        return c;
    }

    /** O tick assincrono (principal): etapa 2 dos pedidos assincronos que ainda nao estao no mapa. */
    void tickAssincrono() {
        Long k;
        while ((k = assincronos.poll()) != null) {
            int x = (int) (k >> 32);
            int z = (int) (long) k;
            if (!mapa.containsKey(k)) {
                callStage2(x, z, new Chunk(x, z));
            }
        }
    }

    /** CIP.callStage2 (forma livre): ramo null nao marca nada; senao comecoCorpo(ETAPA2) com finally proprio. */
    void callStage2(int x, int z, Chunk c) {
        if (c == null) {
            originalLoadChunk(x, z);
            return;
        }
        Bilhete b = porta.comecoCorpo(x, z, c, PortaMundo.Lugar.ETAPA2);
        try {
            if (b.acao() == Bilhete.Acao.DEVOLVER) {
                return;
            }
            long k = k(x, z);
            dentroDaEtapa2.accept(k);
            ouvinte.accept(k);
            Chunk atual = mapa.get(k);
            porta.vaiPublicar(x, z, atual != null && atual != c);
            publicar(k, c);
            porta.pronto(x, z);
        } finally {
            porta.saida(b);
        }
    }

    /** CPS.originalLoadChunk: forma presa, SEM try/finally (R14). */
    Chunk originalLoadChunk(int x, int z) {
        long k = k(x, z);
        Chunk c = mapa.get(k);
        if (c != null) {
            return c;
        }
        Bilhete b = porta.comecoCorpo(x, z, null, PortaMundo.Lugar.ORIGINAL);
        if (b.acao() == Bilhete.Acao.DEVOLVER) {
            return (Chunk) b.objeto();
        }
        c = new Chunk(x, z);
        dentroDaGeracao.accept(k);
        ouvinte.accept(k);
        porta.vaiPublicar(x, z, mapa.containsKey(k));
        publicar(k, c);
        porta.pronto(x, z);
        return c;
    }

    /** CW.loadChunk(x, z, false): involucro de forma livre; o comeco do corpo e o proprio involucro (sem callStage2). */
    Chunk cwLoadChunk(int x, int z) {
        long k = k(x, z);
        Chunk c = mapa.get(k);
        if (c != null) {
            return c;
        }
        Bilhete b = porta.entrada(x, z, true);
        try {
            switch (b.acao()) {
                case ENTREGUE:
                case DEVOLVER:
                    return (Chunk) b.objeto();
                case CANCELADO:
                    return null;
                default:
                    break;
            }
            if (b.releiaMapa()) {
                Chunk ja = mapa.get(k);       // a thread esperou: reler o mapa antes de carregar (contrato do bilhete)
                if (ja != null) {
                    return ja;
                }
            }
            Bilhete corpo = porta.comecoCorpo(x, z, null, PortaMundo.Lugar.CW);
            try {
                if (corpo.acao() == Bilhete.Acao.DEVOLVER) {
                    return (Chunk) corpo.objeto();
                }
                Chunk n = new Chunk(x, z);    // safeLoadChunk -> ACL.loadChunk
                porta.objetoMontado(x, z, n);
                dentroDaEtapa2.accept(k);
                ouvinte.accept(k);
                porta.vaiPublicar(x, z, mapa.containsKey(k));
                publicar(k, n);
                porta.pronto(x, z);
                return n;
            } finally {
                porta.saida(corpo);
            }
        } finally {
            porta.saida(b);
        }
    }

    private void publicar(long k, Chunk c) {
        if (conferirTravas && (conferirACada <= 1 || amostraTravas.incrementAndGet() % conferirACada == 0)) {
            conferirSemTravaNossa();
        }
        if (guarda.fase && Thread.currentThread() != principal) {
            cargasDeForaNaFase.incrementAndGet();
        }
        mapa.put(k, c);
        publicacoes.computeIfAbsent(k, q -> new AtomicInteger()).incrementAndGet();
        quemPublicou.put(k, Thread.currentThread().getName());
    }

    /**
     * O "jogo" foi chamado: a thread nao pode segurar NENHUM monitor nem sincronizador alem dos que o proprio teste
     * segura de proposito ({@link #permitidas}, por identidade) e do {@code Worker} do ThreadPoolExecutor (toda thread de
     * pool o segura enquanto roda uma tarefa). Assim pega trava da porta mesmo que seja um {@code Object} qualquer.
     */
    void conferirSemTravaNossa() {
        boolean sinc = sincronizadoresACada <= 1 || amostraSinc.incrementAndGet() % sincronizadoresACada == 0;
        ThreadInfo[] ti = MX.getThreadInfo(new long[] {Thread.currentThread().threadId()}, true, sinc);
        if (ti.length == 0 || ti[0] == null) {
            return;
        }
        for (MonitorInfo m : ti[0].getLockedMonitors()) {
            if (!permitidas.contains(m.getIdentityHashCode())) {
                travasNossasVistas.incrementAndGet();
                TRAVAS_TOTAL.incrementAndGet();
                System.out.println("[nucleo] trava segurada ao chamar o jogo: " + m + " em " + m.getLockedStackFrame());
            }
        }
        for (LockInfo s : ti[0].getLockedSynchronizers()) {
            if (!s.getClassName().contains("ThreadPoolExecutor$Worker") && !permitidas.contains(s.getIdentityHashCode())) {
                travasNossasVistas.incrementAndGet();
                TRAVAS_TOTAL.incrementAndGet();
                System.out.println("[nucleo] sincronizador segurado ao chamar o jogo: " + s);
            }
        }
    }

    /** Monitores/sincronizadores que o teste segura de proposito (identityHashCode). */
    final Set<Integer> permitidas = ConcurrentHashMap.newKeySet();

    void permitir(Object trava) {
        permitidas.add(System.identityHashCode(trava));
    }

    int publicacoes(int x, int z) {
        AtomicInteger a = publicacoes.get(k(x, z));
        return a == null ? 0 : a.get();
    }
}
