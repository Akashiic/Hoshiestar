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

import hoshiestar.j21.porta.Contador;
import hoshiestar.j21.porta.Diario;
import hoshiestar.j21.porta.Entrada;
import hoshiestar.j21.porta.Estado;
import hoshiestar.j21.porta.ErroAninhado;
import hoshiestar.j21.porta.Executa;
import hoshiestar.j21.porta.GanchoTeste;
import hoshiestar.j21.porta.Modo;
import hoshiestar.j21.porta.Parametros;
import hoshiestar.j21.porta.PortaMundo;
import hoshiestar.j21.porta.Portas;
import hoshiestar.j21.porta.QuemEPadrao;
import hoshiestar.j21.porta.Relogio;
import hoshiestar.j21.porta.SeguraTrava;
import hoshiestar.j21.porta.TravaPorMX;

import java.lang.management.LockInfo;
import java.lang.management.ManagementFactory;
import java.lang.management.MonitorInfo;
import java.lang.management.ThreadInfo;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Testes unitarios e de cenario do nucleo da porta (Degrau C, passo 4), com o mundo falso ({@link JogoFalso}).
 * Os cenarios HOrfa2 e HPrazo2 do docs/13 §23 viram testes; mais os 4 caminhos normais (e o de CW) nunca vistos como
 * aninhados, A10, recuo, parada, rebaixamento, cancelamento, excecoes, boot, cruzado, erros do nosso codigo, uma carga
 * curta com varias threads e "nenhuma trava nossa segurada ao chamar o jogo". Saida 0 = passou.
 * (A bateria grande de 10^6 pedidos e as mutacoes sao de outro agente: veja servidor/src/docs/porta-nucleo.md.)
 */
public final class TesteNucleoPorta {

    private static int falhas;
    private static int oks;

    private TesteNucleoPorta() {
    }

    // ------------------------------------------------------------------------------------------------ montagem

    /** Relogio do recuo que segue o da JVM mais um deslocamento controlado pelo teste. */
    static final class RelogioFalso implements Relogio {
        final AtomicLong deslocamento = new AtomicLong();

        @Override
        public long nanos() {
            return System.nanoTime() + deslocamento.get();
        }
    }

    /** Travas da porta seguradas ao chamar o Diario (todas as instancias de {@link DiarioFalso}). */
    static final AtomicInteger TRAVAS_NO_DIARIO = new AtomicInteger();

    /**
     * Guarda as linhas do log. O Diario e uma chamada ao jogo: confere (ThreadMXBean) que a thread nao segura monitor
     * tomado em codigo da porta ({@code hoshiestar.j21.porta.*}) nem sincronizador nenhum (alem do Worker de pool).
     */
    static final class DiarioFalso implements Diario {
        final List<String> linhas = new CopyOnWriteArrayList<>();

        @Override
        public void aviso(String texto, Throwable erro) {
            ThreadInfo[] ti = ManagementFactory.getThreadMXBean().getThreadInfo(new long[] {Thread.currentThread().threadId()}, true, true);
            if (ti.length > 0 && ti[0] != null) {
                for (MonitorInfo m : ti[0].getLockedMonitors()) {
                    StackTraceElement f = m.getLockedStackFrame();
                    if (f != null && f.getClassName().startsWith("hoshiestar.j21.porta.")) {
                        TRAVAS_NO_DIARIO.incrementAndGet();
                        System.out.println("[nucleo] monitor da porta segurado ao chamar o Diario: " + m + " em " + f);
                    }
                }
                for (LockInfo l : ti[0].getLockedSynchronizers()) {
                    if (!l.getClassName().contains("ThreadPoolExecutor$Worker")) {
                        TRAVAS_NO_DIARIO.incrementAndGet();
                        System.out.println("[nucleo] sincronizador segurado ao chamar o Diario: " + l);
                    }
                }
            }
            linhas.add(texto + (erro != null ? " | " + erro : ""));
        }
    }

    /** Uma principal falsa: roda tarefas postadas e drena a cada 2 ms. */
    static final class PrincipalFalsa {
        final LinkedBlockingQueue<Runnable> tarefas = new LinkedBlockingQueue<>();
        final Thread t;
        volatile boolean parar;

        PrincipalFalsa(Ctx c) {
            t = new Thread(() -> {
                while (!parar) {
                    try {
                        Runnable r = tarefas.poll(2, TimeUnit.MILLISECONDS);
                        if (r != null) {
                            r.run();
                        }
                    } catch (InterruptedException e) {
                        return;
                    }
                    c.porta.drenar();
                    c.jogo.tickAssincrono();
                }
            }, "principal-falsa");
            t.setDaemon(true);
            c.quem.definirPrincipal(t);
            c.jogo.principal = t;
        }

        PrincipalFalsa iniciar() {
            t.start();
            return this;
        }

        void fim() throws InterruptedException {
            parar = true;
            t.join(5000);
        }
    }

    static final class Ctx {
        final QuemEPadrao quem = new QuemEPadrao();
        final RelogioFalso relogio = new RelogioFalso();
        final DiarioFalso diario = new DiarioFalso();
        final Portas portas;
        final JogoFalso.GuardaFalsa guarda = new JogoFalso.GuardaFalsa();
        final JogoFalso jogo = new JogoFalso(guarda);
        final PortaMundo porta;

        Ctx(Modo modo, Parametros p) {
            this(modo, p, null);
        }

        /** {@code trava} null = a real ({@link TravaPorMX}). */
        Ctx(Modo modo, Parametros p, SeguraTrava trava) {
            portas = new Portas(quem, trava != null ? trava : new TravaPorMX(quem), relogio, diario);
            porta = portas.novoMundo("teste", modo, p, guarda, (x, z) -> jogo.loadChunk(x, z, null));
            jogo.porta = porta;
        }

        /** A thread atual faz o papel da principal. */
        Ctx euSouPrincipal() {
            quem.definirPrincipal(Thread.currentThread());
            jogo.principal = Thread.currentThread();
            return this;
        }

        long c(Contador k) {
            return porta.contadores().valor(k);
        }

        long e(Executa k) {
            return porta.contadores().executa(k);
        }
    }

    static Parametros params(long avisoMs, long prazoMs, long recuoMs, boolean a10) {
        return new Parametros(avisoMs, prazoMs, recuoMs, a10, true, true);
    }

    static void checar(String nome, boolean ok, String detalhe) {
        if (ok) {
            oks++;
            System.out.println("[nucleo] ok     " + nome + (detalhe.isEmpty() ? "" : " (" + detalhe + ")"));
        } else {
            falhas++;
            System.out.println("[nucleo] FALHOU " + nome + " (" + detalhe + ")");
        }
    }

    static void dormir(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    static Thread fora(String nome, Runnable r) {
        Thread t = new Thread(r, nome);
        t.setDaemon(true);
        t.start();
        return t;
    }

    static boolean esperarAte(java.util.function.BooleanSupplier cond, long ms) {
        long fim = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(ms);
        while (System.nanoTime() < fim) {
            if (cond.getAsBoolean()) {
                return true;
            }
            dormir(2);
        }
        return cond.getAsBoolean();
    }

    // ------------------------------------------------------------------------------------------------ HOrfa2

    /** HOrfa2 cenario 1: orfa de excecao engolida some no finally, antes do proximo pedido. */
    static void orfaDeExcecao() {
        for (Modo m : Modo.values()) {
            Ctx c = new Ctx(m, Parametros.padrao()).euSouPrincipal();
            c.jogo.disco.add(JogoFalso.k(1, 1));
            c.jogo.dentroDaEtapa2 = k -> {
                throw new RuntimeException("ouvinte falhou");
            };
            try {
                c.jogo.loadChunk(1, 1, null);
            } catch (RuntimeException engolido) {
                // o plugin engole
            }
            boolean vazio1 = c.porta.tamanhoRegistro() == 0 && c.porta.pilhaDaThreadAtual() == 0;
            c.jogo.dentroDaEtapa2 = k -> { };
            JogoFalso.Chunk a = c.jogo.loadChunk(1, 1, null);
            a.blocos.add("bau");
            JogoFalso.Chunk b = c.jogo.loadChunk(1, 1, null);
            boolean ok = vazio1 && c.c(Contador.ANINHADO) == 0 && a == b && b.blocos.contains("bau")
                    && c.porta.tamanhoRegistro() == 0 && c.jogo.publicacoes(1, 1) == 1;
            checar("HOrfa2-1 orfa de excecao engolida (" + m + ")", ok, "registro vazio logo apos a excecao=" + vazio1
                    + " aninhados=" + c.c(Contador.ANINHADO) + " mesmo objeto=" + (a == b) + " publicacoes=" + c.jogo.publicacoes(1, 1));
        }
    }

    /** HOrfa2 cenario 2: os 4 caminhos normais (mais o de CW) nunca vistos como aninhados, em todo modo. */
    static void caminhosNormais() {
        for (Modo m : Modo.values()) {
            Ctx c = new Ctx(m, Parametros.padrao()).euSouPrincipal();
            JogoFalso j = c.jogo;
            j.loadChunk(0, 0, null);                       // CPS.loadChunk -> originalLoadChunk (geracao)
            j.disco.add(JogoFalso.k(0, 1));
            j.loadChunk(0, 1, null);                       // CPS.loadChunk -> syncChunkLoad -> callStage2
            j.callStage2(0, 2, null);                      // ramo null da CIP -> originalLoadChunk (vindo do tick)
            j.disco.add(JogoFalso.k(0, 3));
            j.loadChunk(0, 3, () -> { });                  // pedido assincrono...
            j.loadChunk(0, 3, null);                       // ...e logo um sincrono no mesmo tick
            j.tickAssincrono();
            j.disco.add(JogoFalso.k(0, 4));
            j.loadChunk(0, 4, () -> { });                  // assincrono que a etapa 2 do tick completa
            j.tickAssincrono();
            j.cwLoadChunk(0, 5);                           // CW.loadChunk(x, z, false)
            boolean umaVez = true;
            for (int z = 0; z <= 5; z++) {
                umaVez &= j.publicacoes(0, z) == 1;
            }
            boolean ok = c.c(Contador.ANINHADO) == 0 && c.c(Contador.ANINHADO_SEM_FINALLY) == 0
                    && c.c(Contador.ERRO_ANINHADO_LANCADO) == 0 && c.c(Contador.CRUZADO) == 0
                    && c.porta.tamanhoRegistro() == 0 && c.porta.pilhaDaThreadAtual() == 0 && umaVez
                    && c.c(Contador.SEM_ENTRADA) == 0 && c.c(Contador.ANOMALIA_PILHA) == 0 && c.c(Contador.ANOMALIA_ORDEM) == 0;
            checar("HOrfa2-2 caminhos normais nunca aninhados (" + m + ")", ok, c.porta.contadores().foto().toString());
        }
    }

    /** HOrfa2 cenario 3: aninhado verdadeiro na etapa 2 devolve o objeto em construcao, que e o publicado (corrigir). */
    static void aninhadoEtapa2() {
        Ctx c = new Ctx(Modo.CORRIGIR, Parametros.padrao()).euSouPrincipal();
        c.jogo.disco.add(JogoFalso.k(2, 2));
        AtomicReference<JogoFalso.Chunk> visto = new AtomicReference<>();
        c.jogo.dentroDaEtapa2 = k -> visto.set(c.jogo.loadChunk(2, 2, null));
        JogoFalso.Chunk e = c.jogo.loadChunk(2, 2, null);
        boolean ok = c.c(Contador.ANINHADO) == 1 && visto.get() == e && c.jogo.mapa.get(JogoFalso.k(2, 2)) == e
                && c.jogo.publicacoes(2, 2) == 1 && c.c(Contador.DEVOLVIDO_EM_CONSTRUCAO) == 1 && c.porta.tamanhoRegistro() == 0;
        checar("HOrfa2-3 aninhado na etapa 2 devolve o objeto publicado (corrigir)", ok, c.porta.contadores().foto().toString());

        // no CW (safeLoadChunk): objeto montado pelo ACL -> devolver, mesmo com aninhado_etapa2: erro ((b) proibida ali)
        Ctx w = new Ctx(Modo.CORRIGIR, new Parametros(1000, 5000, 60_000, false, true, false)).euSouPrincipal();
        AtomicReference<JogoFalso.Chunk> vistoW = new AtomicReference<>();
        w.jogo.dentroDaEtapa2 = k -> vistoW.set(w.jogo.cwLoadChunk(3, 3));
        JogoFalso.Chunk cw = w.jogo.cwLoadChunk(3, 3);
        checar("aninhado no CW/safeLoadChunk devolve o objeto montado mesmo com aninhado_etapa2: erro", vistoW.get() == cw
                && w.jogo.publicacoes(3, 3) == 1 && w.c(Contador.ERRO_ANINHADO_LANCADO) == 0, w.porta.contadores().foto().toString());

        // contar: o aninhado so conta e a etapa 2 roda de novo (o furo que se quer medir); nunca espera
        Ctx n = new Ctx(Modo.CONTAR, Parametros.padrao()).euSouPrincipal();
        n.jogo.disco.add(JogoFalso.k(2, 2));
        AtomicBoolean uma = new AtomicBoolean();
        n.jogo.dentroDaEtapa2 = k -> {
            if (uma.compareAndSet(false, true)) {
                n.jogo.loadChunk(2, 2, null);
            }
        };
        n.jogo.loadChunk(2, 2, null);
        checar("aninhado na etapa 2 no contar: so conta, nao lanca, nao espera", n.c(Contador.ANINHADO) == 1
                && n.c(Contador.ERRO_ANINHADO_LANCADO) == 0 && n.porta.tamanhoRegistro() == 0, "publicacoes=" + n.jogo.publicacoes(2, 2));

        // corrigir com aninhado_etapa2: erro -> Error, nada publicado
        Ctx r = new Ctx(Modo.CORRIGIR, new Parametros(1000, 5000, 60_000, false, true, false)).euSouPrincipal();
        r.jogo.disco.add(JogoFalso.k(4, 4));
        r.jogo.dentroDaEtapa2 = k -> r.jogo.loadChunk(4, 4, null);
        boolean lancou = false;
        try {
            r.jogo.loadChunk(4, 4, null);
        } catch (ErroAninhado er) {
            lancou = true;
        }
        checar("aninhado na etapa 2 com aninhado_etapa2: erro lanca Error e nada publica", lancou
                && r.jogo.publicacoes(4, 4) == 0 && r.porta.tamanhoRegistro() == 0, "lancou=" + lancou);
    }

    /** HOrfa2 cenario 4: aninhado verdadeiro na geracao: Error, nada publicado, registro limpo (corrigir). */
    static void aninhadoGeracao() {
        Ctx c = new Ctx(Modo.CORRIGIR, Parametros.padrao()).euSouPrincipal();
        c.jogo.dentroDaGeracao = k -> c.jogo.loadChunk(5, 5, null);
        boolean lancou = false;
        try {
            c.jogo.loadChunk(5, 5, null);
        } catch (ErroAninhado er) {
            lancou = true;
        }
        boolean ok = lancou && !c.jogo.mapa.containsKey(JogoFalso.k(5, 5)) && c.porta.tamanhoRegistro() == 0
                && c.porta.pilhaDaThreadAtual() == 0 && c.c(Contador.ERRO_ANINHADO_LANCADO) == 1;
        checar("HOrfa2-4 aninhado na geracao: Error, nada publicado, registro vazio (corrigir)", ok,
                "lancou=" + lancou + " " + c.porta.contadores().foto());

        // erro engolido por um gerador de mod: o "vai publicar" lanca de novo antes de publicar
        Ctx g = new Ctx(Modo.CORRIGIR, Parametros.padrao()).euSouPrincipal();
        g.jogo.dentroDaGeracao = k -> {
            try {
                g.jogo.loadChunk(6, 6, null);
            } catch (Throwable engolido) {
                // catch (Throwable) de mod
            }
        };
        boolean lancou2 = false;
        try {
            g.jogo.loadChunk(6, 6, null);
        } catch (ErroAninhado er) {
            lancou2 = true;
        }
        checar("erro aninhado engolido: \"vai publicar\" lanca de novo, nada publicado", lancou2
                && g.jogo.publicacoes(6, 6) == 0 && g.c(Contador.ERRO_ANINHADO_ENGOLIDO) == 1 && g.porta.tamanhoRegistro() == 0,
                g.porta.contadores().foto().toString());

        // contar e principal: aninhado na geracao so conta (segue como hoje)
        for (Modo m : new Modo[] {Modo.CONTAR, Modo.PRINCIPAL}) {
            Ctx n = new Ctx(m, Parametros.padrao()).euSouPrincipal();
            AtomicBoolean uma = new AtomicBoolean();
            n.jogo.dentroDaGeracao = k -> {
                if (uma.compareAndSet(false, true)) {
                    n.jogo.loadChunk(7, 7, null);
                }
            };
            boolean lancou3 = false;
            try {
                n.jogo.loadChunk(7, 7, null);
            } catch (ErroAninhado er) {
                lancou3 = true;
            }
            checar("aninhado na geracao no " + m + ": so conta", !lancou3 && n.c(Contador.ANINHADO) == 1
                    && n.porta.tamanhoRegistro() == 0, n.porta.contadores().foto().toString());
        }
    }

    /** Entrada "sem finally" (mod chamando originalLoadChunk direto): so conta, em todo modo; orfa trocada; fim do tick conta. */
    static void semFinally() {
        for (Modo m : Modo.values()) {
            Ctx c = new Ctx(m, Parametros.padrao()).euSouPrincipal();
            c.jogo.dentroDaGeracao = k -> {
                throw new RuntimeException("gerador falhou");
            };
            try {
                c.jogo.originalLoadChunk(8, 8);              // direto, sem involucro: entrada "sem finally" fica orfa
            } catch (RuntimeException engolido) {
                // o mod engole
            }
            boolean orfa = c.porta.tamanhoRegistro() == 1 && c.porta.fimDoTick() == 1;
            c.jogo.dentroDaGeracao = k -> { };
            JogoFalso.Chunk a = c.jogo.loadChunk(8, 8, null); // pedido novo da mesma thread, fora de qualquer corpo
            boolean ok = orfa && a != null && c.c(Contador.ORFA_PROVAVEL) == 1 && c.porta.tamanhoRegistro() == 0
                    && c.c(Contador.ERRO_ANINHADO_LANCADO) == 0 && c.jogo.publicacoes(8, 8) == 1;
            checar("orfa \"sem finally\" trocada pelo pedido novo (" + m + ")", ok, "orfa vista=" + orfa + " " + c.porta.contadores().foto());

            // aninhado contra "sem finally" (Galacticraft chamando originalLoadChunk direto, a geracao pede X): so conta
            Ctx g = new Ctx(m, Parametros.padrao()).euSouPrincipal();
            AtomicBoolean uma = new AtomicBoolean();
            g.jogo.dentroDaGeracao = k -> {
                if (uma.compareAndSet(false, true)) {
                    g.jogo.loadChunk(9, 9, null);
                }
            };
            boolean lancou = false;
            try {
                g.jogo.originalLoadChunk(9, 9);
            } catch (ErroAninhado er) {
                lancou = true;
            }
            checar("pedido contra entrada \"sem finally\" nunca lanca (" + m + ")", !lancou && g.porta.tamanhoRegistro() == 0
                    && g.c(Contador.ERRO_ANINHADO_LANCADO) == 0, g.porta.contadores().foto().toString());
        }
    }

    // ------------------------------------------------------------------------------------------------ HPrazo2

    /** HPrazo2 cenario 1: thread de fora com monitor L que o ouvinte na principal quer: com A10, nao entrega, nao trava. */
    static void a10Monitor() throws InterruptedException {
        Ctx c = new Ctx(Modo.PRINCIPAL, params(100, 400, 60_000, true));
        c.portas.fimDoPrimeiroTick();
        Object l = new Object();
        c.jogo.permitir(l);
        c.jogo.ouvinte = k -> {
            synchronized (l) {
                l.hashCode();
            }
        };
        PrincipalFalsa p = new PrincipalFalsa(c).iniciar();
        Thread t = fora("plugin-com-trava", () -> {
            synchronized (l) {
                c.jogo.loadChunk(10, 10, null);
            }
        });
        t.join(400 * 8);
        boolean ok = !t.isAlive() && c.jogo.publicacoes(10, 10) == 1 && c.e(Executa.TRAVA) == 1
                && c.c(Contador.ENTREGUES) == 0 && c.c(Contador.VOLTAS_PELA_GUARDA) == 1 && c.guarda.passagens.get() == 1;
        checar("HPrazo2-1 thread com monitor nao entrega (A10 ligada): nao trava, 1 carga, volta pela guarda", ok,
                "viva=" + t.isAlive() + " " + c.porta.contadores().foto());
        p.fim();
    }

    /** Sem a A10: a mesma montagem trava (residuo, risco 15); a fatia vencida registra "trava provavel" com as pilhas. */
    static void semA10TravaProvavel() {
        Ctx c = new Ctx(Modo.PRINCIPAL, params(100, 400, 60_000, false));
        c.portas.fimDoPrimeiroTick();
        Object l = new Object();
        c.jogo.permitir(l);
        c.jogo.ouvinte = k -> {
            synchronized (l) {
                l.hashCode();
            }
        };
        PrincipalFalsa p = new PrincipalFalsa(c).iniciar();
        fora("plugin-com-trava-sem-a10", () -> {
            synchronized (l) {
                c.jogo.loadChunk(11, 11, null);
            }
        });
        boolean viu = esperarAte(() -> c.c(Contador.TRAVA_PROVAVEL) > 0, 3000);
        // o contador sobe antes de o aviso ser escrito no diario: espera a linha (corrida do proprio teste, vista uma vez sob carga)
        esperarAte(() -> c.diario.linhas.stream().anyMatch(s -> s.contains("TRAVA PROVAVEL") && s.contains("pilha de principal-falsa")), 3000);
        boolean temPilhas = c.diario.linhas.stream().anyMatch(s -> s.contains("TRAVA PROVAVEL") && s.contains("pilha de principal-falsa"));
        checar("sem A10: fatia vencida acusa trava provavel com as duas pilhas (residuo esperado; threads ficam presas)",
                viu && temPilhas && c.c(Contador.PRAZO_VENCIDO) == 0, c.porta.contadores().foto().toString());
        // as duas threads ficam presas (daemon): e o residuo do risco 15, nao ha como soltar sem a saida (v)
        p.parar = true;
    }

    /** HPrazo2 cenario 2: tick longo; a principal comeca perto do prazo e a carga dura 300 ms: 1 carga so. */
    static void tickLongo() throws InterruptedException {
        Ctx c = new Ctx(Modo.PRINCIPAL, params(100, 600, 60_000, false));
        c.portas.fimDoPrimeiroTick();
        c.jogo.ouvinte = k -> dormir(300);
        Thread m = new Thread(() -> {
            dormir(300);
            c.porta.drenar();
        }, "principal-tick-longo");
        c.quem.definirPrincipal(m);
        c.jogo.principal = m;
        AtomicReference<JogoFalso.Chunk> rec = new AtomicReference<>();
        Thread t = fora("fora-tick-longo", () -> rec.set(c.jogo.loadChunk(12, 12, null)));
        dormir(5);
        m.start();
        t.join(5000);
        m.join(5000);
        boolean ok = c.jogo.publicacoes(12, 12) == 1 && rec.get() == c.jogo.mapa.get(JogoFalso.k(12, 12))
                && "principal-tick-longo".equals(c.jogo.quemPublicou.get(JogoFalso.k(12, 12)))
                && c.e(Executa.ENTREGUE) == 1 && c.c(Contador.PRAZO_VENCIDO) == 0;
        checar("HPrazo2-2 tick longo: prazo so antes do comeco, 1 carga, na principal, mesmo objeto", ok,
                c.porta.contadores().foto().toString());
    }

    /** HPrazo2 cenario 3: prazo vence com a fase do B aberta: a carga de fora espera a fase acabar (0 cargas na fase). */
    static void prazoComFase() throws InterruptedException {
        Ctx c = new Ctx(Modo.PRINCIPAL, params(100, 400, 60_000, false));
        c.portas.fimDoPrimeiroTick();
        Thread m = new Thread(() -> {
            dormir(300);
            c.guarda.abrir(true);
            dormir(400);
            c.guarda.abrir(false);
            dormir(50);
            c.porta.drenar();
        }, "principal-fase");
        c.quem.definirPrincipal(m);
        c.jogo.principal = m;
        Thread t = fora("fora-fase", () -> c.jogo.loadChunk(13, 13, null));
        m.start();
        t.join(5000);
        m.join(5000);
        boolean ok = c.jogo.cargasDeForaNaFase.get() == 0 && c.jogo.publicacoes(13, 13) == 1 && c.e(Executa.VOLTA_PRAZO) == 1
                && c.guarda.passagens.get() == 1 && c.c(Contador.DRENADOS) == 0;
        checar("HPrazo2-3 prazo com a fase do B aberta: volta pela guarda, 0 cargas de fora na fase, 1 carga", ok,
                "na fase=" + c.jogo.cargasDeForaNaFase.get() + " " + c.porta.contadores().foto());
    }

    /**
     * Posse atomica (§3.3): a thread desiste (prazo) e, antes de tirar o pedido da fila, a principal drena: a principal
     * perde a troca e nao carrega; e, no outro sentido, a principal pega na hora em que a thread vai desistir: a thread
     * perde a troca e espera o fim. Nos dois casos, 1 carga.
     */
    static void posseAtomica() throws Exception {
        for (int i = 0; i < 2; i++) {
            final int lado = i;
            Ctx c = new Ctx(Modo.PRINCIPAL, params(100, 200, 60_000, false));
            c.portas.fimDoPrimeiroTick();
            // a principal so roda o que o gancho mandar
            LinkedBlockingQueue<Runnable> naPrincipal = new LinkedBlockingQueue<>();
            Thread m = new Thread(() -> {
                try {
                    for (;;) {
                        Runnable r = naPrincipal.poll(10, TimeUnit.SECONDS);
                        if (r == null) {
                            return;
                        }
                        r.run();
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }, "principal-posse");
            m.setDaemon(true);
            c.quem.definirPrincipal(m);
            c.jogo.principal = m;
            m.start();
            GanchoTeste.Ponto ponto = lado == 0 ? GanchoTeste.Ponto.DESISTIU : GanchoTeste.Ponto.VAI_DESISTIR;
            c.portas.definirGancho((pt, mundo, x, z) -> {
                if (pt == ponto) {
                    CountDownLatch feito = new CountDownLatch(1);
                    naPrincipal.add(() -> {
                        mundo.drenar();
                        feito.countDown();
                    });
                    if (lado == 0) {
                        try {
                            feito.await(5, TimeUnit.SECONDS);   // a principal drena antes de a thread tirar o pedido da fila
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    } else {
                        esperarAte(() -> mundo.contadores().valor(Contador.DRENADOS) > 0
                                || mundo.tamanhoFila() == 0, 5000); // a principal pegou (em execucao) antes da troca da thread
                        dormir(20);
                    }
                }
            });
            Thread t = fora("fora-posse", () -> c.jogo.loadChunk(90, 90, null));
            t.join(5000);
            esperarAte(() -> naPrincipal.isEmpty(), 2000);
            dormir(50);
            boolean ok = !t.isAlive() && c.jogo.publicacoes(90, 90) == 1 && (lado == 0
                    ? c.c(Contador.DRENADOS) == 0 && c.e(Executa.VOLTA_PRAZO) == 1
                    : c.c(Contador.DRENADOS) == 1 && c.e(Executa.ENTREGUE) == 1 && c.c(Contador.PRAZO_VENCIDO) == 0);
            checar("posse atomica: " + (lado == 0 ? "a thread desistiu antes, a principal perde a troca"
                    : "a principal pegou antes, a thread perde a troca e espera o fim") + "; 1 carga", ok,
                    "publicacoes=" + c.jogo.publicacoes(90, 90) + " " + c.porta.contadores().foto());
        }
    }

    /** HPrazo2 cenario 4 + recuo: principal em Future.get esperando a tarefa da thread de fora; o prazo solta. */
    static void futureGetERecuo() throws Exception {
        Ctx c = new Ctx(Modo.PRINCIPAL, params(100, 400, 60_000, false));
        c.portas.fimDoPrimeiroTick();
        ExecutorService ex = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "pool-plugin");
            t.setDaemon(true);
            return t;
        });
        AtomicLong recuoMs = new AtomicLong(-1);
        Thread m = new Thread(() -> {
            try {
                ex.submit(() -> c.jogo.loadChunk(14, 14, null)).get();           // paga o prazo
                long t0 = System.nanoTime();
                ex.submit(() -> c.jogo.loadChunk(15, 15, null)).get();           // em recuo: nao espera
                recuoMs.set(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0));
            } catch (Exception e) {
                e.printStackTrace();
            }
        }, "principal-future");
        c.quem.definirPrincipal(m);
        c.jogo.principal = m;
        long t0 = System.nanoTime();
        m.start();
        m.join(400 * 8);
        long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
        boolean ok = !m.isAlive() && c.jogo.publicacoes(14, 14) == 1 && c.jogo.publicacoes(15, 15) == 1
                && c.e(Executa.VOLTA_PRAZO) == 1 && c.e(Executa.RECUO) == 1 && ms >= 400 && recuoMs.get() >= 0 && recuoMs.get() < 300;
        checar("HPrazo2-4 principal em Future.get: o prazo solta; so o 1o pedido paga o prazo (recuo)", ok,
                "terminou em " + ms + " ms, 2o pedido em " + recuoMs.get() + " ms, " + c.porta.contadores().foto());

        // depois do recuo (relogio adiantado), a mesma thread volta a entregar ao dreno
        c.relogio.deslocamento.addAndGet(TimeUnit.SECONDS.toNanos(61));
        PrincipalFalsa p = new PrincipalFalsa(c).iniciar();
        ex.submit(() -> c.jogo.loadChunk(16, 16, null)).get(5, TimeUnit.SECONDS);
        checar("recuo vencido: a thread volta a entregar e a principal carrega", c.e(Executa.ENTREGUE) == 1
                && "principal-falsa".equals(c.jogo.quemPublicou.get(JogoFalso.k(16, 16))), c.porta.contadores().foto().toString());
        p.fim();
        ex.shutdownNow();
    }

    // ------------------------------------------------------------------------------------------------ parada, rebaixamento, cancelamento

    /** Monta: principal presa na carga de E (pedido EM_EXECUCAO de uma thread de fora); devolve a trava que a solta. */
    static CountDownLatch prenderPrincipalEm(Ctx c, int ex, int ez, AtomicReference<Object> resultadoDeE) {
        return prenderPrincipalEm(c, ex, ez, resultadoDeE, false);
    }

    /** {@code assincrono}: o pedido de E e assincrono (chunk no disco, com runnable), o unico tipo que cancelar() larga. */
    static CountDownLatch prenderPrincipalEm(Ctx c, int ex, int ez, AtomicReference<Object> resultadoDeE, boolean assincrono) {
        CountDownLatch solta = new CountDownLatch(1);
        long ke = JogoFalso.k(ex, ez);
        if (assincrono) {
            c.jogo.disco.add(ke);
        }
        c.jogo.ouvinte = k -> {
            if (k == ke) {
                try {
                    solta.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        fora("fora-E", () -> resultadoDeE.set(c.jogo.loadChunk(ex, ez, assincrono ? () -> { } : null)));
        return solta;
    }

    static void parada() throws InterruptedException {
        Ctx c = new Ctx(Modo.PRINCIPAL, params(200, 60_000, 60_000, false));
        c.portas.fimDoPrimeiroTick();
        PrincipalFalsa p = new PrincipalFalsa(c).iniciar();
        AtomicReference<Object> rE = new AtomicReference<>();
        CountDownLatch solta = prenderPrincipalEm(c, 20, 20, rE);
        boolean presa = esperarAte(() -> c.c(Contador.DRENADOS) == 0 && c.porta.tamanhoFila() == 0 && c.c(Contador.ENTREGUES) == 1, 2000);
        dormir(50);
        List<Thread> ts = new ArrayList<>();
        for (int i = 1; i <= 3; i++) {
            int z = i;
            ts.add(fora("fora-" + i, () -> c.jogo.loadChunk(21, z, null)));
        }
        boolean naFila = esperarAte(() -> c.porta.tamanhoFila() == 3, 2000);
        c.portas.levantarParada();
        for (Thread t : ts) {
            t.join(3000);
        }
        boolean acordaram = ts.stream().noneMatch(Thread::isAlive);
        long t0 = System.nanoTime();
        Thread nova = fora("fora-depois-da-parada", () -> c.jogo.loadChunk(22, 22, null));
        nova.join(3000);
        long msNova = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
        boolean eAindaEspera = rE.get() == null;
        solta.countDown();
        esperarAte(() -> rE.get() != null, 3000);
        boolean ok = presa && naFila && acordaram && eAindaEspera && rE.get() != null
                && c.c(Contador.ACORDADOS_PARADA) == 3 && c.e(Executa.VOLTA_PARADA) == 3 && c.e(Executa.PARADA) == 1
                && c.e(Executa.ENTREGUE) == 1 && msNova < 1000 && c.jogo.publicacoes(20, 20) == 1
                && c.jogo.publicacoes(21, 1) == 1 && c.jogo.publicacoes(21, 2) == 1 && c.jogo.publicacoes(21, 3) == 1
                && c.guarda.passagens.get() == 3;
        checar("parada: acorda so os da fila (voltam pela guarda); o em execucao termina na principal; pedido novo nao espera",
                ok, "presa=" + presa + " naFila=" + naFila + " acordaram=" + acordaram + " E esperou=" + eAindaEspera + " "
                + c.porta.contadores().foto());
        p.fim();
    }

    /**
     * Janela entre a decisao e o enfileirar: a bandeira de parada (ou o rebaixamento para contar) chega DEPOIS de a
     * thread decidir entregar e ANTES de ela por o pedido na fila (quem varre a fila nao o ve). A thread tem de reler
     * depois do offer e voltar pela guarda na hora, sem esperar o prazo (60 s) nem o dreno (nao ha). A janela e aberta
     * por uma SeguraTrava falsa: quemExecuta le a bandeira e o modo antes da A10.
     */
    static void janelaDecisaoFila() throws InterruptedException {
        for (int lado = 0; lado < 2; lado++) {
            AtomicReference<Ctx> ref = new AtomicReference<>();
            AtomicBoolean uma = new AtomicBoolean();
            boolean parada = lado == 0;
            SeguraTrava falsa = new SeguraTrava() {
                @Override
                public boolean seguraMonitor() {
                    if (uma.compareAndSet(false, true)) {
                        if (parada) {
                            ref.get().portas.levantarParada();
                        } else {
                            ref.get().porta.rebaixar(Modo.CONTAR, "teste da janela");
                        }
                    }
                    return false;
                }

                @Override
                public boolean principalPresaPor(Thread t) {
                    return false;
                }
            };
            Ctx c = new Ctx(Modo.PRINCIPAL, params(200, 60_000, 60_000, true), falsa);
            ref.set(c);
            c.portas.fimDoPrimeiroTick();
            PrincipalFalsa p = new PrincipalFalsa(c);     // nao iniciada: sem dreno
            long t0 = System.nanoTime();
            Thread t = fora("fora-janela", () -> c.jogo.loadChunk(95, 95, null));
            t.join(5000);
            long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
            Executa esperado = parada ? Executa.VOLTA_PARADA : Executa.VOLTA_REBAIXOU;
            boolean ok = !t.isAlive() && ms < 2000 && c.e(esperado) == 1 && c.guarda.passagens.get() == 1
                    && c.jogo.publicacoes(95, 95) == 1 && c.porta.tamanhoFila() == 0 && c.c(Contador.ENTREGUES) == 1;
            checar("janela decisao/fila: " + (parada ? "parada" : "rebaixamento") + " entre a decisao e o offer acorda a thread na hora",
                    ok, ms + " ms, " + c.porta.contadores().foto());
            p.parar = true;
        }
    }

    static void rebaixamento() throws InterruptedException {
        Ctx c = new Ctx(Modo.CORRIGIR, params(200, 60_000, 60_000, false));
        c.portas.fimDoPrimeiroTick();
        PrincipalFalsa p = new PrincipalFalsa(c).iniciar();
        AtomicReference<Object> rE = new AtomicReference<>();
        CountDownLatch solta = prenderPrincipalEm(c, 30, 30, rE);
        esperarAte(() -> c.c(Contador.ENTREGUES) == 1 && c.porta.tamanhoFila() == 0, 2000);
        dormir(50);
        Thread a = fora("fora-r1", () -> c.jogo.loadChunk(31, 1, null));
        Thread b = fora("fora-r2", () -> c.jogo.loadChunk(31, 2, null));
        boolean naFila = esperarAte(() -> c.porta.tamanhoFila() == 2, 2000);
        boolean r1 = c.porta.rebaixar(Modo.PRINCIPAL, "teste");
        dormir(100);
        boolean seguemNaFila = c.porta.tamanhoFila() == 2 && a.isAlive() && b.isAlive();
        boolean r2 = c.porta.rebaixar(Modo.CONTAR, "teste");
        a.join(3000);
        b.join(3000);
        boolean subir = c.porta.rebaixar(Modo.PRINCIPAL, "subir");
        boolean eAindaEspera = rE.get() == null;
        solta.countDown();
        esperarAte(() -> rE.get() != null, 3000);
        boolean ok = naFila && r1 && seguemNaFila && r2 && !a.isAlive() && !b.isAlive() && !subir && eAindaEspera
                && rE.get() != null && c.porta.modo() == Modo.CONTAR && c.c(Contador.ACORDADOS_REBAIXAMENTO) == 2
                && c.e(Executa.VOLTA_REBAIXOU) == 2 && c.e(Executa.ENTREGUE) == 1 && c.jogo.publicacoes(31, 1) == 1
                && c.jogo.publicacoes(31, 2) == 1 && c.jogo.publicacoes(30, 30) == 1;
        checar("rebaixamento: corrigir->principal nao acorda; ->contar acorda so os da fila; subir recusado", ok,
                "naFila=" + naFila + " seguem=" + seguemNaFila + " subir=" + subir + " " + c.porta.contadores().foto());
        p.fim();
    }

    static void cancelamento() throws InterruptedException {
        Ctx c = new Ctx(Modo.PRINCIPAL, params(200, 60_000, 60_000, false));
        c.portas.fimDoPrimeiroTick();
        PrincipalFalsa p = new PrincipalFalsa(c).iniciar();
        AtomicReference<Object> rE = new AtomicReference<>();
        // pedidos ASSINCRONOS (chunk no disco, com runnable): so eles podem ser cancelados (o sincrono: TesteRevisao)
        CountDownLatch solta = prenderPrincipalEm(c, 40, 40, rE, true);
        esperarAte(() -> c.c(Contador.ENTREGUES) == 1 && c.porta.tamanhoFila() == 0, 2000);
        dormir(50);
        AtomicReference<String> fim = new AtomicReference<>();
        c.jogo.disco.add(JogoFalso.k(41, 41));
        Thread t = fora("fora-cancela", () -> fim.set(String.valueOf(c.jogo.loadChunk(41, 41, () -> { }))));
        boolean naFila = esperarAte(() -> c.porta.tamanhoFila() == 1, 2000);
        int antes = c.porta.cancelar(41, 41);
        t.join(3000);
        int durante = c.porta.cancelar(40, 40);          // E esta em execucao: nao cancela
        solta.countDown();
        esperarAte(() -> rE.get() != null, 3000);
        boolean ok = naFila && antes == 1 && !t.isAlive() && "null".equals(fim.get()) && c.jogo.publicacoes(41, 41) == 0
                && durante == 0 && rE.get() != null && c.jogo.publicacoes(40, 40) == 1 && c.e(Executa.CANCELADO) == 1;
        checar("cancelamento (pedido assincrono): antes do comeco cancela (nao carrega); durante nao cancela (1 carga)", ok,
                "antes=" + antes + " durante=" + durante + " " + c.porta.contadores().foto());
        p.fim();
    }

    // ------------------------------------------------------------------------------------------------ excecoes, boot, cruzado

    static void excecoesEBoot() throws InterruptedException {
        Ctx c = new Ctx(Modo.PRINCIPAL, params(200, 60_000, 60_000, false));
        PrincipalFalsa p = new PrincipalFalsa(c);       // nao drena (nao iniciada): quem entregasse esperaria 60 s
        Thread boot = fora("fora-boot", () -> c.jogo.loadChunk(50, 0, null));
        boot.join(2000);
        checar("antes do primeiro tick: thread de fora carrega ela mesma (sem dreno)", !boot.isAlive() && c.e(Executa.BOOT) == 1
                && c.jogo.publicacoes(50, 0) == 1, c.porta.contadores().foto().toString());
        c.portas.fimDoPrimeiroTick();
        Thread es = fora(QuemEPadrao.PREFIXO_ES + "-1", () -> c.jogo.loadChunk(50, 1, null));
        es.join(2000);
        Object gerente = new Object();
        c.quem.definirGerenciador(gerente);
        c.jogo.permitir(gerente);
        Thread ger = fora("fora-gerenciador", () -> {
            synchronized (gerente) {
                c.jogo.loadChunk(50, 2, null);
            }
        });
        ger.join(2000);
        boolean ok = !es.isAlive() && !ger.isAlive() && c.e(Executa.ES) == 1 && c.e(Executa.GERENCIADOR) == 1
                && c.c(Contador.ENTREGUES) == 0 && c.jogo.publicacoes(50, 1) == 1 && c.jogo.publicacoes(50, 2) == 1;
        checar("excecoes (a) E/S e (b) monitor do gerenciador carregam na propria thread, sem esperar", ok,
                c.porta.contadores().foto().toString());
        p.parar = true;
    }

    static void cruzado() throws InterruptedException {
        Ctx c = new Ctx(Modo.PRINCIPAL, Parametros.padrao()).euSouPrincipal();
        c.portas.fimDoPrimeiroTick();
        CountDownLatch dentro = new CountDownLatch(1);
        CountDownLatch solta = new CountDownLatch(1);
        long kx = JogoFalso.k(60, 60);
        c.jogo.dentroDaGeracao = k -> {
            if (k == kx && Thread.currentThread().getName().startsWith(QuemEPadrao.PREFIXO_ES)) {
                dentro.countDown();
                try {
                    solta.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        Thread es = fora(QuemEPadrao.PREFIXO_ES + "-2", () -> c.jogo.loadChunk(60, 60, null));
        dentro.await(2, TimeUnit.SECONDS);
        long t0 = System.nanoTime();
        c.jogo.loadChunk(60, 60, null);                 // a principal pede o mesmo chunk: nao espera a outra
        long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
        solta.countDown();
        es.join(2000);
        boolean ok = ms < 500 && c.c(Contador.CRUZADO) == 1 && !es.isAlive() && c.porta.tamanhoRegistro() == 0
                && c.c(Contador.PUBLICACAO_POR_CIMA) == 1;
        checar("cruzado: a principal nao espera a carga da thread de E/S; conta cruzado e publicacao por cima", ok,
                ms + " ms, " + c.porta.contadores().foto());
    }

    // ------------------------------------------------------------------------------------------------ erros nossos, carga, travas

    static void errosNossos() {
        Ctx c = new Ctx(Modo.PRINCIPAL, Parametros.padrao()).euSouPrincipal();
        c.portas.definirGancho((ponto, m, x, z) -> {
            if (ponto == GanchoTeste.Ponto.DECIDIR && x == 70) {
                throw new IllegalStateException("erro simulado do nosso codigo");
            }
        });
        for (int i = 0; i < 3; i++) {
            c.jogo.loadChunk(70, i, null);
        }
        boolean ok = c.c(Contador.ERRO_NOSSO) == 3 && c.e(Executa.ERRO_NOSSO) == 3 && c.porta.modo() == Modo.CONTAR
                && c.jogo.publicacoes(70, 0) == 1 && c.jogo.publicacoes(70, 2) == 1 && c.porta.tamanhoRegistro() == 0
                && c.c(Contador.REBAIXAMENTOS) == 1;
        checar("3 erros do nosso codigo em 1 min: cada pedido segue o caminho de hoje e o mundo vai para contar", ok,
                c.porta.contadores().foto().toString());
    }

    static void cargaCurta() throws InterruptedException {
        Ctx c = new Ctx(Modo.PRINCIPAL, params(1000, 30_000, 60_000, true));
        c.portas.fimDoPrimeiroTick();
        PrincipalFalsa p = new PrincipalFalsa(c).iniciar();
        int threads = 4;
        int porThread = 400;
        List<Thread> ts = new ArrayList<>();
        AtomicInteger errados = new AtomicInteger();
        for (int i = 0; i < threads; i++) {
            long semente = 1000 + i;
            ts.add(fora("fora-carga-" + i, () -> {
                Random r = new Random(semente);
                for (int n = 0; n < porThread; n++) {
                    int x = r.nextInt(16);
                    int z = r.nextInt(16);
                    JogoFalso.Chunk ch = c.jogo.loadChunk(x, z, null);
                    if (ch == null || ch != c.jogo.mapa.get(JogoFalso.k(x, z))) {
                        errados.incrementAndGet();
                    }
                }
            }));
        }
        for (Thread t : ts) {
            t.join(60_000);
        }
        boolean umaVez = true;
        boolean naPrincipal = true;
        for (Long k : c.jogo.publicacoes.keySet()) {
            umaVez &= c.jogo.publicacoes.get(k).get() == 1;
            naPrincipal &= "principal-falsa".equals(c.jogo.quemPublicou.get(k));
        }
        boolean ok = ts.stream().noneMatch(Thread::isAlive) && umaVez && naPrincipal && errados.get() == 0
                && c.porta.tamanhoRegistro() == 0 && c.porta.tamanhoFila() == 0 && c.c(Contador.ANINHADO) == 0
                && c.c(Contador.PRAZO_VENCIDO) == 0 && c.jogo.travasNossasVistas.get() == 0;
        checar("carga curta (4 threads x 400 pedidos, 256 chunks): cada carga 1 vez, na principal, objeto do mapa", ok,
                "chunks=" + c.jogo.publicacoes.size() + " errados=" + errados.get() + " " + c.porta.contadores().foto());
        p.fim();
    }

    static void semTravaAoChamarJogo(int travasAntes) {
        checar("nenhuma trava nossa segurada ao chamar o jogo (ThreadMXBean em cada publicacao, todos os testes)",
                travasAntes == 0, "vistas=" + travasAntes);
    }

    static void travaPorMX() throws InterruptedException {
        QuemEPadrao q = new QuemEPadrao();
        TravaPorMX t = new TravaPorMX(q);
        Object o = new Object();
        boolean semNada = t.seguraMonitor();
        boolean dentro;
        synchronized (o) {
            dentro = t.seguraMonitor();
        }
        Object m = new Object();
        Thread pr = new Thread(() -> {
            synchronized (m) {
                m.hashCode();
            }
        }, "principal-mx");
        pr.setDaemon(true);
        q.definirPrincipal(pr);
        boolean presa;
        synchronized (m) {
            pr.start();
            esperarAte(() -> pr.getState() == Thread.State.BLOCKED, 2000);
            presa = t.principalPresaPor(Thread.currentThread());
        }
        pr.join(2000);
        boolean solta = t.principalPresaPor(Thread.currentThread());
        checar("TravaPorMX: ve monitor da propria thread e a principal presa numa trava desta", !semNada && dentro && presa && !solta,
                "fora=" + semNada + " dentro=" + dentro + " presa=" + presa + " solta=" + solta);
    }

    static void unitarios() {
        boolean modos = Modo.CORRIGIR.podeIrPara(Modo.PRINCIPAL) && Modo.PRINCIPAL.podeIrPara(Modo.CONTAR)
                && !Modo.CONTAR.podeIrPara(Modo.PRINCIPAL) && Modo.de("corrigir") == Modo.CORRIGIR && Modo.de("x") == null;
        boolean chave = PortaMundo.chave(-1, 0) != PortaMundo.chave(0, -1) && PortaMundo.chave(1, 2) == ((1L << 32) | 2L);
        boolean invalido = false;
        try {
            new Parametros(0, 1, 1, false, true, true);
        } catch (IllegalArgumentException e) {
            invalido = true;
        }
        Ctx c = new Ctx(Modo.PRINCIPAL, Parametros.padrao()).euSouPrincipal();
        c.porta.descarregando(80, 80);
        Entrada d = c.porta.entradaDe(80, 80);
        c.porta.fora(80, 80);
        boolean desc = d != null && d.estado() == Estado.DESCARREGANDO && c.porta.tamanhoRegistro() == 0;
        AtomicInteger drenouFora = new AtomicInteger(-1);
        Thread t = fora("fora-drena", () -> drenouFora.set(c.porta.drenar()));
        try {
            t.join(2000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        boolean drenoRecusado = c.c(Contador.DRENO_FORA_DA_PRINCIPAL) == 1 && drenouFora.get() == 0;
        checar("unitarios: modos, chave, parametros, descarregando/fora, dreno so na principal",
                modos && chave && invalido && desc && drenoRecusado, "modos=" + modos + " chave=" + chave + " invalido=" + invalido
                + " desc=" + desc + " dreno=" + drenoRecusado);
    }

    public static void main(String[] args) throws Exception {
        System.out.println("[nucleo] java " + Runtime.version());
        unitarios();
        orfaDeExcecao();
        caminhosNormais();
        aninhadoEtapa2();
        aninhadoGeracao();
        semFinally();
        a10Monitor();
        tickLongo();
        prazoComFase();
        posseAtomica();
        futureGetERecuo();
        parada();
        janelaDecisaoFila();
        rebaixamento();
        cancelamento();
        excecoesEBoot();
        cruzado();
        errosNossos();
        cargaCurta();
        travaPorMX();
        TesteRevisao.todos();        // rodada 2 (achados da revisao de concorrencia)
        semA10TravaProvavel();       // por ultimo: deixa duas threads daemon presas (residuo do risco 15)
        semTravaAoChamarJogo(JogoFalso.TRAVAS_TOTAL.get());
        checar("nenhuma trava da porta segurada ao chamar o Diario (ThreadMXBean em cada aviso, todos os testes)",
                TRAVAS_NO_DIARIO.get() == 0, "vistas=" + TRAVAS_NO_DIARIO.get());
        System.out.println("[nucleo] " + oks + " ok, " + falhas + " falha(s)");
        System.out.println(falhas == 0 ? "[nucleo] RESULTADO: passou" : "[nucleo] RESULTADO: FALHOU");
        System.exit(falhas == 0 ? 0 : 1);
    }
}
